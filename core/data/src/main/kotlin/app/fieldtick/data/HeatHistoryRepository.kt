package app.fieldtick.data

import androidx.room.withTransaction
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.db.HeatCellAgg
import app.fieldtick.data.db.HeatDetector
import app.fieldtick.data.db.HeatState
import app.fieldtick.data.heat.HeatTiles
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.max

/** Which recorded sessions feed the heat map. All fields combine with AND; `null` = no restriction. */
data class HeatFilter(
    /** Sessions overlapping `[fromMs, toMs]` (epoch ms; judged by session start/end, not by each sample). */
    val fromMs: Long? = null,
    val toMs: Long? = null,
    /** `sessions.deviceKey` of one detector. */
    val deviceKey: String? = null,
    /** Explicit session ids; an empty set matches nothing. */
    val sessionIds: Set<Long>? = null,
) {
    val isUnrestricted: Boolean get() = fromMs == null && toMs == null && deviceKey == null && sessionIds == null
}

/** Viewport in degrees. */
data class HeatBox(val south: Double, val west: Double, val north: Double, val east: Double)

/** One cell of the answer: [x]/[y]/[z] address a Web-Mercator tile ([HeatTiles]). */
data class HeatHistoryCell(
    val z: Int,
    val x: Int,
    val y: Int,
    val n: Int,
    val sumDose: Double,
    val maxDose: Double,
) {
    val meanDose: Double get() = if (n > 0) sumDose / n else 0.0
    val south: Double get() = HeatTiles.latNorth(y + 1, z)
    val north: Double get() = HeatTiles.latNorth(y, z)
    val west: Double get() = HeatTiles.lonWest(x, z)
    val east: Double get() = HeatTiles.lonWest(x + 1, z)
}

/** The cells of one viewport query. [truncated]: more cells matched than [HeatHistoryRepository.MAX_CELLS]. */
data class HeatHistory(val z: Int, val cells: List<HeatHistoryCell>, val truncated: Boolean) {
    companion object { val EMPTY = HeatHistory(HeatTiles.LEVELS.last(), emptyList(), false) }
}

/**
 * The all-surveys heat map, from a derived cache (`heat_cells`) instead of the samples table.
 *
 * - [catchUp] streams samples with `rowId` above a persisted watermark (so only samples recorded, imported or
 *   restored since the last call are read), bins each into the five stored Web-Mercator levels in memory and
 *   merges the sums into `heat_cells` together with the new watermark in **one transaction per page**
 *   (a crash in between loses nothing and double counts nothing).
 * - [query] reads one level for a viewport; cost is proportional to the cells returned, not to the samples.
 * - The cache is disposable: a different [ALGO_VERSION] (or a missing state row, e.g. after a restore from an
 *   older backup) rebuilds it from scratch. Deleting a session removes its cells (foreign key cascade).
 */
class HeatHistoryRepository(
    private val db: FieldTickDatabase,
    private val io: CoroutineDispatcher,
) {
    private val dao = db.heatDao()
    private val mutex = Mutex()

    /**
     * Brings the cache up to date. Returns the number of samples counted by this call.
     * Safe to call often (one `MAX(rowId)` lookup when nothing is new) and from several coroutines.
     */
    suspend fun catchUp(pageSize: Int = PAGE): Int = withContext(io) {
        mutex.withLock {
            var state = dao.state()
            if (state == null || state.algo != ALGO_VERSION) {
                db.withTransaction {
                    dao.clearCells()
                    dao.setState(HeatState(1, 0, ALGO_VERSION))
                }
                state = HeatState(1, 0, ALGO_VERSION)
            }
            val upTo = dao.maxSampleRowId() ?: 0L
            var after = state.lastRowId
            if (upTo < after) {
                // The samples table was replaced by an older one (restore): start over.
                db.withTransaction { dao.clearCells(); dao.setState(HeatState(1, 0, ALGO_VERSION)) }
                after = 0
            }
            var counted = 0
            while (after < upTo) {
                val rows = dao.samples(after, upTo, MAX_ACCURACY_M, pageSize)
                val next = if (rows.size < pageSize) upTo else rows.last().rowId
                if (rows.isNotEmpty()) counted += merge(rows, next) else dao.setState(HeatState(1, next, ALGO_VERSION))
                after = next
            }
            counted
        }
    }

    private class Acc(var n: Int, var sum: Double, var max: Double)

    private suspend fun merge(rows: List<app.fieldtick.data.db.HeatSampleRow>, watermark: Long): Int {
        // sessionId -> packed(level, x, y) -> acc. Rows come in rowId order, so a session is mostly contiguous.
        val bySession = HashMap<Long, HashMap<Long, Acc>>()
        var used = 0
        var lastSession = Long.MIN_VALUE
        var cur: HashMap<Long, Acc>? = null
        val levels = HeatTiles.LEVELS
        for (r in rows) {
            val lat = r.lat
            val lon = r.lon
            val dose = r.dose
            if (!lat.isFinite() || !lon.isFinite() || !dose.isFinite() || dose < 0.0) continue
            if (lat !in -HeatTiles.MAX_LAT..HeatTiles.MAX_LAT || lon !in -180.0..180.0) continue
            if (r.sessionId != lastSession) {
                lastSession = r.sessionId
                cur = bySession.getOrPut(r.sessionId) { HashMap() }
            }
            val m = cur!!
            for (i in levels.indices) {
                val z = levels[i]
                val key = HeatTiles.pack(i, HeatTiles.x(lon, z), HeatTiles.y(lat, z))
                val a = m[key]
                if (a == null) m[key] = Acc(1, dose, dose) else {
                    a.n++
                    a.sum += dose
                    if (dose > a.max) a.max = dose
                }
            }
            used++
        }
        db.withTransaction {
            val sql = db.openHelper.writableDatabase
            val stmt = sql.compileStatement(UPSERT)
            try {
                for ((sessionId, cells) in bySession) {
                    for ((key, a) in cells) {
                        stmt.clearBindings()
                        stmt.bindLong(1, sessionId)
                        stmt.bindLong(2, HeatTiles.LEVELS[HeatTiles.packedLevelIndex(key)].toLong())
                        stmt.bindLong(3, HeatTiles.packedX(key).toLong())
                        stmt.bindLong(4, HeatTiles.packedY(key).toLong())
                        stmt.bindLong(5, a.n.toLong())
                        stmt.bindDouble(6, a.sum)
                        stmt.bindDouble(7, a.max)
                        stmt.execute()
                    }
                }
            } finally {
                stmt.close()
            }
            dao.setState(HeatState(1, watermark, ALGO_VERSION))
        }
        return used
    }

    /**
     * Merged cells of [box] at the level that suits [mapZoom] (see [HeatTiles.levelFor]), restricted to
     * [filter]. Call [catchUp] first if the data may have changed.
     */
    suspend fun query(box: HeatBox, mapZoom: Double, filter: HeatFilter = HeatFilter()): HeatHistory = withContext(io) {
        val z = HeatTiles.levelFor(mapZoom)
        queryLevel(box, z, filter)
    }

    /** Like [query] at an explicit stored level [z] (one of [HeatTiles.LEVELS]). */
    suspend fun queryLevel(box: HeatBox, z: Int, filter: HeatFilter = HeatFilter()): HeatHistory = withContext(io) {
        require(z in HeatTiles.LEVELS) { "z must be one of ${HeatTiles.LEVELS.toList()}" }
        if (box.north < box.south) return@withContext HeatHistory(z, emptyList(), false)
        val x0 = HeatTiles.x(box.west, z)
        val x1 = HeatTiles.x(box.east, z)
        val y0 = HeatTiles.y(box.north, z)
        val y1 = HeatTiles.y(box.south, z)
        val limit = MAX_CELLS + 1
        val explicit = filter.sessionIds?.let { ids ->
            // An explicit selection may also be narrowed by date / detector.
            if (filter.fromMs == null && filter.toMs == null && filter.deviceKey == null) ids
            else ids.intersect(dao.sessionIdsMatching(filter.fromMs ?: Long.MIN_VALUE, filter.toMs ?: Long.MAX_VALUE, filter.deviceKey).toSet())
        }
        val rows: List<HeatCellAgg> = when {
            explicit != null -> when {
                explicit.isEmpty() -> emptyList()
                explicit.size <= SESSION_CHUNK -> dao.cellsForSessions(z, x0, x1, y0, y1, explicit.toList(), limit)
                else -> mergeAgg(explicit.chunked(SESSION_CHUNK).flatMap { dao.cellsForSessions(z, x0, x1, y0, y1, it, limit) })
            }
            filter.isUnrestricted -> dao.cellsAll(z, x0, x1, y0, y1, limit)
            else -> dao.cellsFiltered(z, x0, x1, y0, y1, filter.fromMs ?: Long.MIN_VALUE, filter.toMs ?: Long.MAX_VALUE, filter.deviceKey, limit)
        }
        val truncated = rows.size > MAX_CELLS
        HeatHistory(z, rows.take(MAX_CELLS).map { HeatHistoryCell(z, it.x, it.y, it.n, it.sumDose, it.maxDose) }, truncated)
    }

    private fun mergeAgg(rows: List<HeatCellAgg>): List<HeatCellAgg> {
        val m = HashMap<Long, HeatCellAgg>()
        for (r in rows) {
            val k = r.x.toLong() shl 32 or r.y.toLong()
            val o = m[k]
            m[k] = if (o == null) r else HeatCellAgg(r.x, r.y, o.n + r.n, o.sumDose + r.sumDose, max(o.maxDose, r.maxDose))
        }
        return m.values.toList()
    }

    /** Detectors that recorded sessions, newest first (filter choices). */
    suspend fun detectors(): List<HeatDetector> = withContext(io) { dao.detectors() }

    /** Rows in the cache (diagnostics, tests). */
    suspend fun cacheRows(): Int = withContext(io) { dao.cellRowCount() }

    companion object {
        /** Bump when the binning rules change; the cache is rebuilt on the next [catchUp]. */
        const val ALGO_VERSION = 1

        /** Samples less accurate than this are not counted (same limit as the per-session grid). */
        const val MAX_ACCURACY_M = app.fieldtick.geo.FixQuality.TRACK_RECORDING_AND_HEAT_M

        const val PAGE = 20_000
        const val MAX_CELLS = 30_000
        private const val SESSION_CHUNK = 900

        private const val UPSERT =
            "INSERT INTO heat_cells (sessionId, z, x, y, n, sumDose, maxDose) VALUES (?, ?, ?, ?, ?, ?, ?) " +
                "ON CONFLICT(sessionId, z, x, y) DO UPDATE SET n = n + excluded.n, " +
                "sumDose = sumDose + excluded.sumDose, maxDose = MAX(maxDose, excluded.maxDose)"
    }
}
