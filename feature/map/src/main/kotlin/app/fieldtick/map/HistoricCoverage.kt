package app.fieldtick.map

import app.fieldtick.geo.WebMercator
import app.fieldtick.model.Clock
import app.fieldtick.model.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.math.floor

/**
 * A view snapped to a coarse grid of Web Mercator tiles at zoom [z]: the blocks [x0]..[x1] by [y0]..[y1] (inclusive). Panning
 * inside one cell asks nothing new, and the cell is the cache key of the coverage probes ([HistoricCoverageRepository]).
 */
data class CoverageCell(val z: Int, val x0: Int, val y0: Int, val x1: Int, val y1: Int) {
    val bounds: GeoBounds
        get() = WebMercator.tileBounds(z, x0, y0).union(WebMercator.tileBounds(z, x1, y1))
}

/**
 * Whether a partial-coverage archive year has imagery in the view. The static footprints ([HistoricEpoch.coverage]) drop the
 * years that miss the view for free; for the rest one tiny GetMap of the snapped view tells whether any pixel is real imagery.
 * Pure rules; the requests and the cache are in [HistoricCoverageRepository].
 */
object HistoricCoverage {
    /** Edge of a probe image in pixels: 4 KB of pixels, a few hundred bytes on the wire for most answers. */
    const val PROBE_PX = 32

    /** The grid never goes finer than zoom 7, and is [GRID_ZOOM_OFFSET] levels coarser than the view otherwise. */
    const val MIN_GRID_ZOOM = 7
    const val GRID_ZOOM_OFFSET = 2

    /** The camera must rest this long before the probes start, so a fling across the map asks nothing. */
    const val DEBOUNCE_MS = 1_000L

    /** A view over more than this many cells on an axis (a huge screen at low zoom) is not probed: its years stay listed. */
    const val MAX_SPAN = 3

    /** Where the archive years start to draw (their source minZoom): nothing is probed further out. */
    private val minArchiveZoom: Int by lazy { HistoricImagery.EPOCHS.filter { isProbed(it) }.minOfOrNull { it.source.minZoom } ?: MIN_GRID_ZOOM }

    /** The cell of a view at map [zoom], or null when it is invalid, too far out for the archive years to draw, or spans too many cells to probe. */
    fun cellOf(bounds: GeoBounds?, zoom: Double?): CoverageCell? {
        if (bounds == null || !bounds.isValid || zoom == null || !zoom.isFinite()) return null
        if (zoom < minArchiveZoom - HistoricImagery.ZOOM_TOLERANCE) return null
        val z = maxOf(MIN_GRID_ZOOM, floor(zoom).toInt() - GRID_ZOOM_OFFSET)
        val cell = CoverageCell(
            z,
            WebMercator.tileX(bounds.west, z), WebMercator.tileY(bounds.north, z),
            WebMercator.tileX(bounds.east, z), WebMercator.tileY(bounds.south, z),
        )
        return cell.takeIf { it.x1 - it.x0 < MAX_SPAN && it.y1 - it.y0 < MAX_SPAN }
    }

    /** True for an epoch whose imagery can be probed (a partial-coverage WMS). */
    fun isProbed(epoch: HistoricEpoch): Boolean = (epoch.source as? HistoricTileSource.Wms)?.noDataTransparent == true

    /** The probe GetMap of [epoch] over [cell], or null when the epoch is not probed or does not reach the cell at all. */
    fun probeUrl(epoch: HistoricEpoch, cell: CoverageCell): String? {
        val source = epoch.source as? HistoricTileSource.Wms ?: return null
        if (!source.noDataTransparent || !epoch.covers(cell.bounds)) return null
        return source.rangeUrl(cell.z, cell.x0, cell.y0, cell.x1, cell.y1, PROBE_PX)
    }

    /**
     * True when the probe answer shows imagery: some pixel is opaque after the scan collars are removed (the same rule as
     * the tiles, so a probe that only catches a black collar counts as empty). Changes [tile].
     */
    fun hasImagery(tile: DecodedTile): Boolean {
        TileMasker.keyCollar(tile.argb, tile.width, tile.height)
        return TileMasker.hasVisible(tile.argb, tile.width * tile.height)
    }

    /** [available] without the epochs whose ids are in [noData] (probed empty in this view). */
    fun withoutEmpty(available: List<HistoricEpoch>, noData: Set<String>): List<HistoricEpoch> =
        if (noData.isEmpty()) available else available.filter { it.id !in noData }
}

/** Fetches and decodes a probe; null for any failure (network, non-image answer, undecodable body). */
fun interface CoverageFetcher {
    suspend fun fetch(url: String): DecodedTile?
}

/**
 * The coverage answers per archive year and [CoverageCell]. The memory cache is an LRU ([maxEntries]); an answer expires after
 * [ttlMs]. A failed probe is not an answer: that year stays "unknown" (listed) and is not asked again for [retryAfterMs].
 * At most [maxInFlight] probes run at once.
 */
class HistoricCoverageRepository(
    private val fetcher: CoverageFetcher,
    private val clock: Clock = SystemClock,
    private val maxEntries: Int = 512,
    private val maxInFlight: Int = 3,
    private val ttlMs: Long = 6L * 60 * 60 * 1000,
    private val retryAfterMs: Long = 60_000L,
) {
    private data class Key(val id: String, val cell: CoverageCell)
    private class Entry(val covered: Boolean, val atMs: Long)

    private val lock = Any()
    private val answers = object : LinkedHashMap<Key, Entry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Entry>?) = size > maxEntries
    }
    private val failedAt = HashMap<Key, Long>()
    private val inFlight = HashSet<Key>()
    private val permits = Semaphore(maxInFlight)

    /** True or false when known, null when not probed (yet), failed or expired. */
    fun lookup(epochId: String, cell: CoverageCell): Boolean? = synchronized(lock) {
        val key = Key(epochId, cell)
        val entry = answers[key] ?: return null
        if (clock.nowMs() - entry.atMs > ttlMs) {
            answers.remove(key)
            null
        } else entry.covered
    }

    /** The ids of [epochs] known to have no imagery in [cell]. */
    fun noData(cell: CoverageCell, epochs: List<HistoricEpoch>): Set<String> =
        epochs.filter { lookup(it.id, cell) == false }.mapTo(HashSet()) { it.id }

    /**
     * Probes the [epochs] that can be probed and have no fresh answer for [cell], at most [maxInFlight] at a time. Returns true
     * when at least one answer is new (the caller then recomputes the timeline). Cancellation stops the requests.
     */
    suspend fun probe(cell: CoverageCell, epochs: List<HistoricEpoch>): Boolean {
        val claimed = ArrayList<Key>()
        // Every claimed key is released however this ends (done, failed or cancelled before the requests even start).
        try {
            return probeClaimed(cell, epochs, claimed)
        } finally {
            synchronized(lock) { inFlight.removeAll(claimed.toSet()) }
        }
    }

    private suspend fun probeClaimed(cell: CoverageCell, epochs: List<HistoricEpoch>, claimed: MutableList<Key>): Boolean {
        val todo = epochs.mapNotNull { e ->
            val url = HistoricCoverage.probeUrl(e, cell) ?: return@mapNotNull null
            val key = Key(e.id, cell)
            val won = synchronized(lock) {
                val failed = failedAt[key]
                when {
                    lookup(e.id, cell) != null -> false
                    failed != null && clock.nowMs() - failed < retryAfterMs -> false
                    else -> inFlight.add(key)
                }
            }
            if (won) { claimed += key; key to url } else null
        }
        if (todo.isEmpty()) return false
        return coroutineScope {
            todo.map { (key, url) ->
                async { permits.withPermit { probeOne(key, url) } }
            }.map { it.await() }.any { it }
        }
    }

    private suspend fun probeOne(key: Key, url: String): Boolean {
        val tile = try {
            fetcher.fetch(url)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        synchronized(lock) {
            if (tile == null) {
                if (failedAt.size >= maxEntries) failedAt.clear()
                failedAt[key] = clock.nowMs()
                return false
            }
            failedAt.remove(key)
            answers[key] = Entry(HistoricCoverage.hasImagery(tile), clock.nowMs())
        }
        return true
    }
}

/** The production [CoverageFetcher]: a GET on [client] (which carries the FieldTick User-Agent the ČÚZK server requires), decoded with [codec]. */
class OkHttpCoverageFetcher(private val client: Call.Factory, private val codec: TileCodec = AndroidTileCodec) : CoverageFetcher {
    override suspend fun fetch(url: String): DecodedTile? {
        val bytes = suspendCancellableCoroutine<ByteArray?> { cont ->
            val call = client.newCall(Request.Builder().url(url).build())
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = cont.resume(null)

                override fun onResponse(call: Call, response: Response) {
                    val body = response.use { r ->
                        if (r.code == 200 && r.header("Content-Type").orEmpty().startsWith("image/")) {
                            try { r.body?.bytes() } catch (_: IOException) { null }
                        } else null
                    }
                    cont.resume(body)
                }
            })
        } ?: return null
        return codec.decode(bytes)
    }
}

/** The app-wide coverage repository: probes go direct to the service on the map's paced client (FieldTick User-Agent, the same per-host pacer as the tiles). */
object HistoricCoverageProbes {
    val repository: HistoricCoverageRepository by lazy {
        HistoricCoverageRepository(OkHttpCoverageFetcher(FieldTickMaps.pacedClient))
    }
}
