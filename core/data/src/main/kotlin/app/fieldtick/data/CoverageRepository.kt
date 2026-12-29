package app.fieldtick.data

import androidx.room.withTransaction
import app.fieldtick.data.coverage.GroupSweepPlan
import app.fieldtick.data.db.CoverageCellRow
import app.fieldtick.data.db.CoverageRemoteRow
import app.fieldtick.data.db.CoverageSampleRow
import app.fieldtick.data.db.CoverageState
import app.fieldtick.data.db.EventKinds
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.db.AreaKind
import app.fieldtick.data.db.SurveyArea
import app.fieldtick.group.CoverageSink
import app.fieldtick.model.coverage.AreaCoverage
import app.fieldtick.model.coverage.AreaCoverageResult
import app.fieldtick.model.coverage.CoverageGrid
import app.fieldtick.model.coverage.CoverageLookup
import app.fieldtick.model.coverage.CoverageMarker
import app.fieldtick.model.coverage.CoverageParams
import app.fieldtick.model.coverage.GeoPolygon
import app.fieldtick.model.coverage.PolygonCodec
import app.fieldtick.model.coverage.PolygonSimplifier
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.emitAll
import app.fieldtick.model.coverage.SetCoverage
import app.fieldtick.model.coverage.SweepPlan
import app.fieldtick.model.coverage.SweepPlanCodec
import app.fieldtick.model.coverage.SweepPlanner
import app.fieldtick.model.coverage.SweepResult
import app.fieldtick.model.coverage.UnionCoverage
import app.fieldtick.model.coverage.GeoPoint
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.floor

private const val REPAIR_CHUNK_CHARS = 400_000

/** A saved area whose outline was thinned from [before] to [after] vertices. */
data class AreaSimplification(val before: Int, val after: Int)

/** Viewport / bounding box in degrees. `west > east` means the box crosses the antimeridian. */
data class CoverageBox(val south: Double, val west: Double, val north: Double, val east: Double)

/** Covered cells of a query ([CoverageGrid] encoding); [truncated] when more matched than the limit. */
class CoveredCells(val cells: LongArray, val truncated: Boolean) {
    companion object { val EMPTY = CoveredCells(LongArray(0), false) }
}

/** A sweep that is running: the area and the plan generated from its stored parameters. */
data class ActiveSweep(val area: SurveyArea, val polygon: GeoPolygon, val plan: SweepPlan)

/**
 * Coverage of the ground by the detector's footprint, and the areas of interest / sweep helper.
 *
 * - The cells (`coverage_cells`) are derived from `samples` exactly like the heat map's cache: [catchUp] streams the
 *   samples above a persisted watermark, runs one [CoverageMarker] per session (so speed and the previous position
 *   come from the same recording) and writes the new cells together with the watermark in one transaction per page.
 *   Imported and restored sessions are covered the same way as live ones. Deleting a session removes its cells
 *   (cascade). The footprint radius in [CoverageParams] applies to samples marked from now on; cells already
 *   written are not recomputed.
 * - [catchUp] can hand the newly covered cells of the running session to a [CoverageSink] (the group-mode contract).
 */
class CoverageRepository(
    private val db: FieldTickDatabase,
    private val io: CoroutineDispatcher,
    private val nowWallMs: () -> Long = System::currentTimeMillis,
) {
    private val dao = db.coverageDao()
    private val mutex = Mutex()

    /**
     * Marks samples recorded, imported or restored since the last call. Returns the number of samples used.
     * Safe to call often (one `MAX(rowId)` lookup when nothing is new) and from several coroutines.
     */
    suspend fun catchUp(
        params: CoverageParams = CoverageParams(),
        sink: CoverageSink? = null,
        publishSessionId: Long? = null,
        pageSize: Int = PAGE,
        /** Parameters of sessions marked as drives (`drive` event): the road corridor instead of the walking footprint. */
        driveParams: CoverageParams = CoverageParams.DRIVE,
    ): Int = withContext(io) {
        mutex.withLock {
            val driveSessions = db.eventDao().sessionIdsWithKind(EventKinds.DRIVE).toHashSet()
            var state = dao.state()
            if (state == null || state.algo != ALGO_VERSION) {
                db.withTransaction { dao.clearCells(); dao.setState(CoverageState(1, 0, ALGO_VERSION)) }
                state = CoverageState(1, 0, ALGO_VERSION)
            }
            val upTo = dao.maxSampleRowId() ?: 0L
            var after = state.lastRowId
            if (upTo < after) {
                // The samples table was replaced by an older one (restore): start over.
                db.withTransaction { dao.clearCells(); dao.setState(CoverageState(1, 0, ALGO_VERSION)) }
                after = 0
            }
            val markers = HashMap<Long, CoverageMarker>()
            var used = 0
            while (after < upTo) {
                val rows = dao.samples(after, upTo, pageSize)
                val next = if (rows.size < pageSize) upTo else rows.last().rowId
                val fresh = HashMap<Long, MutableList<Long>>()
                for (r in rows) {
                    val m = markers.getOrPut(r.sessionId) { primed(r.sessionId, after, if (r.sessionId in driveSessions) driveParams else params) }
                    val cells = m.onFix(r.wallMs, r.lat, r.lon, r.accuracyM)
                    if (cells.isNotEmpty()) fresh.getOrPut(r.sessionId) { ArrayList() }.addAll(cells.toList())
                    used++
                }
                db.withTransaction {
                    for ((sessionId, cells) in fresh) {
                        dao.insertCells(cells.map { CoverageCellRow(sessionId, CoverageGrid.cellX(it), CoverageGrid.cellY(it)) })
                    }
                    dao.setState(CoverageState(1, next, ALGO_VERSION))
                }
                if (sink != null && publishSessionId != null) {
                    fresh[publishSessionId]?.takeIf { it.isNotEmpty() }?.let { sink.publish(CoverageGrid.GRID_ID, it.toLongArray()) }
                }
                after = next
            }
            used
        }
    }

    /** A marker that already knows the recent fixes of [sessionId] before [after] (speed and previous position). */
    private suspend fun primed(sessionId: Long, after: Long, params: CoverageParams): CoverageMarker {
        val m = CoverageMarker(params)
        if (after > 0) {
            for (r: CoverageSampleRow in dao.recentSamples(sessionId, after, HISTORY).asReversed()) {
                m.observe(r.wallMs, r.lat, r.lon, r.accuracyM)
            }
        }
        return m
    }

    /**
     * Stores cells other group members covered (idempotent: known cells are ignored, so a re-delivery, a seed from the group
     * store and a late sync after a partition all merge to the same set). They count in [measure] and in [cells] with
     * `includeRemote`, and are listed by [remoteCells].
     */
    suspend fun addRemoteCells(memberHex: String, cells: LongArray) = withContext(io) {
        for (chunk in cells.asList().chunked(5_000)) {
            dao.insertRemote(chunk.map { CoverageRemoteRow(memberHex, CoverageGrid.cellX(it), CoverageGrid.cellY(it)) })
        }
    }

    suspend fun remoteCellCount(): Int = withContext(io) { dao.remoteCount() }

    /** Members' cells inside [box], grouped by member (hex id). */
    suspend fun remoteCells(box: CoverageBox, limit: Int = MAX_CELLS): Map<String, LongArray> = withContext(io) {
        val out = HashMap<String, MutableList<Long>>()
        for ((x0, x1, y0, y1) in tileRanges(box)) {
            for (r in dao.remoteIn(x0, x1, y0, y1, limit)) out.getOrPut(r.memberHex) { ArrayList() } += CoverageGrid.pack(r.x, r.y)
        }
        out.mapValues { it.value.toLongArray() }
    }

    private fun tileRanges(box: CoverageBox): List<List<Int>> {
        val y0 = floor(CoverageGrid.tileY(box.north.coerceIn(-85.0, 85.0))).toInt()
        val y1 = floor(CoverageGrid.tileY(box.south.coerceIn(-85.0, 85.0))).toInt()
        val n = (1 shl CoverageGrid.Z) - 1
        return if (box.west <= box.east) {
            listOf(listOf(floor(CoverageGrid.tileX(box.west)).toInt(), floor(CoverageGrid.tileX(box.east)).toInt(), y0, y1))
        } else {
            listOf(listOf(floor(CoverageGrid.tileX(box.west)).toInt(), n, y0, y1), listOf(0, floor(CoverageGrid.tileX(box.east)).toInt(), y0, y1))
        }
    }

    /**
     * Covered cells inside [box], of [sessionIds] (null = every session). [includeRemote] adds the group members' cells (only
     * with `sessionIds == null`: "this survey only" is mine). Call [catchUp] first if data may be new.
     */
    suspend fun cells(box: CoverageBox, sessionIds: Set<Long>? = null, limit: Int = MAX_CELLS, includeRemote: Boolean = false): CoveredCells = withContext(io) {
        if (box.north < box.south || (sessionIds != null && sessionIds.isEmpty())) return@withContext CoveredCells.EMPTY
        val lat0 = box.south.coerceIn(-85.0, 85.0)
        val lat1 = box.north.coerceIn(-85.0, 85.0)
        val y0 = floor(CoverageGrid.tileY(lat1)).toInt()
        val y1 = floor(CoverageGrid.tileY(lat0)).toInt()
        val xRanges = if (box.west <= box.east) {
            listOf(floor(CoverageGrid.tileX(box.west)).toInt() to floor(CoverageGrid.tileX(box.east)).toInt())
        } else {
            listOf(floor(CoverageGrid.tileX(box.west)).toInt() to (1 shl CoverageGrid.Z) - 1, 0 to floor(CoverageGrid.tileX(box.east)).toInt())
        }
        val out = ArrayList<Long>()
        var truncated = false
        for ((x0, x1) in xRanges) {
            val rows = if (sessionIds == null) {
                dao.cellsAll(x0, x1, y0, y1, limit + 1)
            } else {
                sessionIds.chunked(SESSION_CHUNK).flatMap { dao.cellsForSessions(x0, x1, y0, y1, it, limit + 1) }
            }
            for (r in rows) out += CoverageGrid.pack(r.x, r.y)
        }
        if (includeRemote && sessionIds == null) {
            for ((x0, x1, y0, y1) in tileRanges(box)) for (r in dao.remoteIn(x0, x1, y0, y1, limit + 1)) out += CoverageGrid.pack(r.x, r.y)
        }
        val distinct = out.distinct()
        if (distinct.size > limit) truncated = true
        CoveredCells(distinct.take(limit).toLongArray(), truncated)
    }

    /** The covered cells around [polygon] as a lookup (loads them once; the polygon is small, a prospecting area). */
    suspend fun lookupFor(polygon: GeoPolygon, sessionIds: Set<Long>? = null): CoverageLookup {
        if (polygon.outer.isEmpty()) return SetCoverage(emptySet())
        val box = boxOf(polygon)
        val c = cells(box, sessionIds, limit = LOOKUP_CELLS, includeRemote = true)
        return SetCoverage(c.cells.toHashSet())
    }

    /** Percent of [polygon] covered by the recorded surveys (and by [extra], e.g. the other members of a group). */
    suspend fun measure(polygon: GeoPolygon, sessionIds: Set<Long>? = null, extra: CoverageLookup? = null): AreaCoverageResult {
        val own = lookupFor(polygon, sessionIds)
        val lookup = if (extra == null) own else UnionCoverage(listOf(own, extra))
        return withContext(io) { AreaCoverage.measure(polygon, lookup) }
    }

    suspend fun cellRows(): Int = withContext(io) { dao.cellRowCount() }

    suspend fun cellCount(sessionId: Long): Int = withContext(io) { dao.cellCount(sessionId) }

    /** Every covered cell of one session (to hand a running session's earlier cells to a group that started after them). */
    suspend fun sessionCells(sessionId: Long): LongArray = withContext(io) {
        dao.cellsOfSession(sessionId).let { rows -> LongArray(rows.size) { CoverageGrid.pack(rows[it].x, rows[it].y) } }
    }

    // ---- Areas of interest and the sweep helper

    /** Areas saved by older versions can be too big to read back; they are re-simplified once before the list is read. */
    fun observeAreas(): Flow<List<SurveyArea>> = kotlinx.coroutines.flow.flow {
        withContext(io) { repairOversizedAreas() }
        emitAll(dao.observeAreas())
    }

    suspend fun areas(): List<SurveyArea> = withContext(io) { repairOversizedAreas(); dao.areas() }

    private val repairMutex = Mutex()

    /**
     * Rows whose polygon text exceeds [AREA_MAX_READ_CHARS] cannot be read through the 2 MB cursor window (the list
     * queries skip them). Each is read in pieces with `substr`, simplified and written back; one that cannot be decoded
     * stays hidden. Returns how many were repaired.
     */
    /** Oversized rows that could not be read or decoded in this process; skipped instead of re-read on every load. */
    private val unrepairable = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

    suspend fun repairOversizedAreas(): Int = withContext(io) {
        repairMutex.withLock {
            var fixed = 0
            for (id in dao.oversizedAreaIds()) {
                if (id in unrepairable) continue
                // One row that vanished or changed mid-repair, or cannot be decoded, must not break the area list.
                try {
                    val length = dao.polygonLength(id)
                    val text = StringBuilder(length)
                    var from = 1
                    while (from <= length) {
                        text.append(dao.polygonChunk(id, from, REPAIR_CHUNK_CHARS))
                        from += REPAIR_CHUNK_CHARS
                    }
                    val polygon = PolygonCodec.decode(text.toString())
                    if (polygon == null) {
                        unrepairable += id // stays hidden; don't re-read megabytes on every list load
                        continue
                    }
                    dao.setPolygonText(id, PolygonCodec.encode(PolygonSimplifier.simplify(polygon).polygon))
                    fixed++
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    unrepairable += id
                }
            }
            fixed
        }
    }

    private val _simplified = MutableSharedFlow<AreaSimplification>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * One event for every saved area (a new one, an imported one, a changed shape) whose polygon was thinned to fit
     * [PolygonSimplifier.MAX_VERTICES]; nothing for an area stored as it was or for the one-time repair of old rows.
     */
    val simplifications: SharedFlow<AreaSimplification> = _simplified.asSharedFlow()

    private fun bounded(polygon: GeoPolygon): Pair<String, PolygonSimplifier.Result> =
        PolygonSimplifier.simplify(polygon).let { PolygonCodec.encode(it.polygon) to it }

    private fun announce(r: PolygonSimplifier.Result) {
        if (r.simplified) _simplified.tryEmit(AreaSimplification(r.verticesBefore, r.verticesAfter))
    }

    /** Saves an area; returns its id, or null when the polygon is unusable. */
    suspend fun saveArea(name: String, polygon: GeoPolygon, sourceLabel: String = ""): Long? = withContext(io) {
        if (!polygon.isUsable) return@withContext null
        val (text, result) = bounded(polygon)
        dao.insertArea(SurveyArea(name = name.trim().ifEmpty { "Area" }, polygon = text, createdWallMs = nowWallMs(), sourceLabel = sourceLabel))
            .also { announce(result) }
    }

    /**
     * Saves an area made by one of the area tools. [elevationSamples] are the altitudes of a boundary walk; a circle also
     * keeps its centre and radius. Returns the id, or null when the polygon is unusable.
     */
    suspend fun saveAreaOf(
        name: String,
        polygon: GeoPolygon,
        kind: AreaKind,
        sourceLabel: String = "",
        circle: Triple<Double, Double, Double>? = null,
        elevationSamples: String? = null,
    ): Long? = withContext(io) {
        if (!polygon.isUsable) return@withContext null
        // Checked against the database now, not the list the dialog was opened with: two quick saves never share "Area 3".
        val unique = AreaNameRules.unique(name.trim().ifEmpty { "Area" }, dao.areas().map { it.name })
        val (text, result) = bounded(polygon)
        dao.insertArea(
            SurveyArea(
                name = unique, polygon = text, createdWallMs = nowWallMs(), sourceLabel = sourceLabel,
                kind = kind.name, circleLat = circle?.first, circleLon = circle?.second, circleRadiusM = circle?.third,
                elevationSamples = elevationSamples?.takeIf { it.isNotEmpty() },
            ),
        ).also { announce(result) }
    }

    /**
     * Adds the areas of a shared trip ([label] = where they came from). An area whose polygon is already saved is skipped, so
     * importing the same trip twice adds nothing. Returns how many were added.
     */
    suspend fun importSharedAreas(areas: List<Pair<String, GeoPolygon>>, label: String): Int = withContext(io) {
        val results = mutableListOf<PolygonSimplifier.Result>()
        val added = db.withTransaction {
            val have = dao.areas().map { it.polygon }.toHashSet()
            var added = 0
            for ((name, polygon) in areas) {
                if (!polygon.isUsable) continue
                val (encoded, result) = bounded(polygon)
                if (!have.add(encoded)) continue
                results += result
                dao.insertArea(SurveyArea(name = name.trim().ifEmpty { "Area" }, polygon = encoded, createdWallMs = nowWallMs(), sourceLabel = label, kind = AreaKind.DRAWN.name))
                added++
            }
            added
        }
        results.forEach(::announce)
        added
    }

    /**
     * Replaces the shape of an area (the editor's result). Name, creation time and the coverage already measured stay (coverage
     * belongs to the ground). A running sweep of this area is stopped: its lines were made for the old shape. Returns false when the
     * area is gone or the polygon is unusable.
     */
    suspend fun updateAreaShape(id: Long, polygon: GeoPolygon, kind: AreaKind? = null, circle: Triple<Double, Double, Double>? = null): Boolean = withContext(io) {
        if (!polygon.isUsable) return@withContext false
        val area = dao.area(id) ?: return@withContext false
        val (text, result) = bounded(polygon)
        db.withTransaction {
            if (area.sweepActive) dao.stopAllSweeps()
            dao.updateShape(id, text, (kind ?: AreaKind.of(area.kind).let { if (it == AreaKind.CIRCLE) AreaKind.DRAWN else it }).name, circle?.first, circle?.second, circle?.third)
        }
        announce(result)
        true
    }

    /** A copy of the area named [name] (no sweep, no group link). Returns the new id or null. */
    suspend fun duplicateArea(id: Long, name: String): Long? = withContext(io) {
        val a = dao.area(id) ?: return@withContext null
        dao.insertArea(
            a.copy(
                id = 0, name = name.trim().ifEmpty { a.name }, createdWallMs = nowWallMs(), sweepActive = false, sweepSpacingM = null, sweepBearingDeg = null,
                sweepStartLat = null, sweepStartLon = null, sweepStartedWallMs = null, groupPlanId = null, groupProposerHex = null, sweepPlan = null, lastSweptWallMs = null,
            ),
        )
    }

    suspend fun renameArea(id: Long, name: String) = withContext(io) { dao.renameArea(id, name.trim()) }

    /**
     * "Delete friends' data" of a group: saved areas adopted from a plan that one of [memberHexes] proposed lose the proposer's
     * member id and the plan link (a running one stops, as after a restore); the area and its shape stay. Pass only members who are
     * in no other group of this phone. Returns the number of areas unlinked.
     */
    suspend fun unlinkGroupProposers(memberHexes: Collection<String>): Int = withContext(io) {
        if (memberHexes.isEmpty()) 0 else memberHexes.distinct().chunked(500).sumOf { dao.unlinkGroupProposers(it) }
    }

    suspend fun deleteArea(id: Long) = withContext(io) { dao.deleteArea(id) }

    /**
     * Starts the sweep helper on area [id] (stopping any other). The line direction is resolved now (automatic = the
     * long axis) and stored with the spacing and the start hint, so the same lines are regenerated on every launch and on
     * every group member's phone. Returns null when the area is gone or no lines fit (bad spacing, too many lines).
     */
    suspend fun startSweep(
        id: Long,
        spacingM: Double,
        bearingDeg: Double? = null,
        startNear: GeoPoint? = null,
        /** The group plan this sweep belongs to (set when the plan is shared with an outing), else null. */
        groupPlanId: String? = null,
        /** Member id (hex) of whoever proposed the group plan; null for a sweep of my own. */
        proposerHex: String? = null,
        /** True: the surveys recorded before the start count too (progress shows already covered lines as done). */
        countEarlier: Boolean = false,
    ): ActiveSweep? = withContext(io) {
        val area = dao.area(id) ?: return@withContext null
        val polygon = PolygonCodec.decode(area.polygon) ?: return@withContext null
        val bearing = bearingDeg ?: SweepPlanner.autoBearing(polygon) ?: return@withContext null
        val plan = (SweepPlanner.plan(polygon, spacingM, bearing, startNear) as? SweepResult.Ok)?.plan ?: return@withContext null
        db.withTransaction {
            dao.stopAllSweeps()
            val now = nowWallMs()
            // sweepStartedWallMs = 0 makes every earlier survey count towards the lines (the plan itself is unchanged).
            dao.startSweep(id, spacingM, plan.bearingDeg, startNear?.lat, startNear?.lon, if (countEarlier) 0L else now, groupPlanId, proposerHex, now)
        }
        ActiveSweep(dao.area(id)!!, polygon, plan)
    }

    /**
     * Starts a sweep with lines that cannot be regenerated from spacing and direction (contours): the generated plan is stored
     * with the area ([SweepPlanCodec]), so a restart keeps exactly the lines that were started. Alone only (a group's plan is
     * regenerated from whole numbers). Returns null when the area is gone or the plan does not fit the codec.
     */
    suspend fun startSweepPlan(id: Long, plan: SweepPlan, startNear: GeoPoint? = null, countEarlier: Boolean = false): ActiveSweep? = withContext(io) {
        val area = dao.area(id) ?: return@withContext null
        val polygon = PolygonCodec.decode(area.polygon) ?: return@withContext null
        // A sweep of my own is never decimated and has no size budget: the stored text is only for this phone.
        val encoded = app.fieldtick.model.coverage.SweepPlanCodec.encode(plan, polygon.outer.first(), maxChars = 4_000_000, maxToleranceM = 0.0) ?: return@withContext null
        db.withTransaction {
            dao.stopAllSweeps()
            val now = nowWallMs()
            dao.startSweep(id, plan.spacingM, plan.bearingDeg, startNear?.lat, startNear?.lon, if (countEarlier) 0L else now, null, null, now)
            dao.setSweepPlan(id, encoded.text)
        }
        ActiveSweep(dao.area(id)!!, polygon, encoded.plan)
    }

    /**
     * Makes the outing's shared plan this phone's running sweep: reuses the saved area that already carries the plan's id,
     * else saves the polygon as a new area named [name]. The lines come from the plan's integer spacing and bearing and no
     * start hint, so they are identical on every phone. Returns null when the plan cannot be turned into lines.
     */
    suspend fun adoptGroupPlan(plan: GroupSweepPlan, name: String, countEarlier: Boolean = false): ActiveSweep? = withContext(io) {
        val existing = dao.areas().firstOrNull { it.groupPlanId == plan.planId }
        if (existing?.sweepActive == true) return@withContext planOf(existing)
        // The plan carries its lines (`p`): adopt exactly those, so every phone walks identical lines whatever it has cached.
        val carriedText = plan.meta.extra["p"]
        val carried = carriedText?.let { SweepPlanCodec.decode(it, plan.polygon.outer.first()) }
        // Lines were shared but cannot be read here (a newer format, a truncated text): do not walk different lines than the
        // others, whose indices the split and the claims refer to.
        if (carriedText != null && (carried == null || carried.lines.size != plan.lineCount)) return@withContext null
        val id = existing?.id ?: dao.insertArea(
            SurveyArea(name = name, polygon = PolygonCodec.encode(plan.polygon), createdWallMs = nowWallMs(), sourceLabel = "", groupPlanId = plan.planId),
        )
        if (carried != null) {
            val polygon = PolygonCodec.decode(dao.area(id)?.polygon ?: return@withContext null) ?: return@withContext null
            db.withTransaction {
                dao.stopAllSweeps()
                val now = nowWallMs()
                dao.startSweep(id, plan.spacingM.toDouble(), plan.bearingDeg.toDouble(), null, null, if (countEarlier) 0L else now, plan.planId, plan.proposerHex, now)
                dao.setSweepPlan(id, plan.meta.extra.getValue("p"))
            }
            return@withContext ActiveSweep(dao.area(id)!!, polygon, carried)
        }
        startSweep(id, plan.spacingM.toDouble(), plan.bearingDeg.toDouble(), null, plan.planId, plan.proposerHex, countEarlier)
    }

    suspend fun stopSweep() = withContext(io) { dao.stopAllSweeps() }

    /** What happened since [sinceMs]: finds made and the highest GPS-tagged dose rate (the end-of-sweep summary). */
    suspend fun sweepHighlights(sinceMs: Long): SweepHighlights = withContext(io) {
        SweepHighlights(dao.findCountSince(sinceMs), dao.peakDoseSince(sinceMs))
    }

    /** Ids of the sessions that count for a sweep started at [sinceMs] (recorded since, including the running one). */
    suspend fun sessionsSince(sinceMs: Long): Set<Long> = withContext(io) { dao.sessionIdsSince(sinceMs).toHashSet() }

    /** The running sweep with its regenerated plan, or null. */
    fun activeSweep(areas: List<SurveyArea>): ActiveSweep? = areas.firstOrNull { it.sweepActive }?.let { planOf(it) }

    companion object {
        /** Bump when the marking rules change; the cache is rebuilt on the next [catchUp]. */
        const val ALGO_VERSION = 2
        const val PAGE = 20_000
        const val MAX_CELLS = 60_000
        const val LOOKUP_CELLS = 1_500_000
        private const val SESSION_CHUNK = 900

        /** Fixes remembered before the watermark to continue a recording's speed estimate. */
        private const val HISTORY = 8

        fun boxOf(polygon: GeoPolygon): CoverageBox {
            val lats = polygon.outer.map { it.lat }
            val lon0 = polygon.outer.first().lon
            val deltas = polygon.outer.map { app.fieldtick.model.coverage.LocalProjection.wrapLonDelta(it.lon - lon0) }
            val west = app.fieldtick.model.coverage.LocalProjection.wrapLon(lon0 + deltas.min())
            val east = app.fieldtick.model.coverage.LocalProjection.wrapLon(lon0 + deltas.max())
            return CoverageBox(lats.min(), west, lats.max(), east)
        }

        /** Regenerates the plan of a running sweep from its stored parameters (null when it cannot be). */
        fun planOf(area: SurveyArea): ActiveSweep? {
            if (!area.sweepActive) return null
            val polygon = PolygonCodec.decode(area.polygon) ?: return null
            area.sweepPlan?.let { text ->
                val stored = app.fieldtick.model.coverage.SweepPlanCodec.decode(text, polygon.outer.first())
                if (stored != null) return ActiveSweep(area, polygon, stored)
            }
            val spacing = area.sweepSpacingM ?: return null
            val bearing = area.sweepBearingDeg ?: return null
            val near = if (area.sweepStartLat != null && area.sweepStartLon != null) GeoPoint(area.sweepStartLat, area.sweepStartLon) else null
            val plan = (SweepPlanner.plan(polygon, spacing, bearing, near) as? SweepResult.Ok)?.plan ?: return null
            return ActiveSweep(area, polygon, plan)
        }
    }
}

/** Finds made and the highest dose rate (µSv/h) recorded with a position during a sweep. */
data class SweepHighlights(val finds: Int, val peakMicroSvH: Double?)

/** Keeps a numbered default name ("Area 3") unique when it was taken in the meantime; other names are left as typed. */
object AreaNameRules {
    private fun key(s: String) = s.trim().replace(Regex("\\s+"), " ").lowercase()

    fun unique(name: String, existing: Collection<String>): String {
        val taken = existing.mapTo(HashSet()) { key(it) }
        if (key(name) !in taken) return name
        val m = Regex("^(.*\\D)(\\d+)$").matchEntire(name.trim()) ?: return name
        var n = m.groupValues[2].toInt()
        var candidate: String
        do { n++; candidate = m.groupValues[1] + n } while (key(candidate) in taken)
        return candidate
    }
}
