package app.fieldtick.map.reproject

import app.fieldtick.geo.WebMercator
import app.fieldtick.map.DecodedTile
import app.fieldtick.map.TileCodec
import okhttp3.Call
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import kotlin.math.cos

/** A warped tile: PNG [png] (null = fully transparent), and whether every source tile it needed was answered. */
class WarpedTile(val png: ByteArray?, val complete: Boolean)

/**
 * Serves Web-Mercator tiles of a [ReprojectedWmtsSource]: picks the source level whose resolution matches, fetches the few
 * source tiles the tile needs, warps them ([TileWarper]) and encodes a PNG with transparency outside the source's coverage.
 * Blocking; the proxy calls it on OkHttp's dispatcher threads, never on the main thread.
 *
 * Politeness and memory:
 *  - only the source tiles of the requested tile are fetched (at most [MAX_SOURCE_TILES]; a coarser level is used if more
 *    would be needed), up to [FETCH_THREADS] at a time, and the same source tile is never fetched twice at once;
 *  - requests go through [upstream], which the app builds with the shared per-host pacer (`PoliteHostInterceptor`: request
 *    spacing, concurrency cap, `Retry-After` back-off);
 *  - source tiles (raw bytes, about 100 KB each) and warped PNGs are kept in byte-bounded in-memory LRUs, so neighbouring tiles
 *    reuse their shared source tiles; MapLibre's own tile cache persists the warped result per virtual URL. A 404 source tile
 *    is remembered as "no data";
 *  - source tiles are decoded one request at a time (at most 16 x 1 MB).
 *
 * Errors never throw: a source tile that fails (network, 5xx, 429, undecodable) leaves its area transparent and the result is
 * marked incomplete, which the proxy answers with a short cache lifetime so the tile is asked again soon.
 */
class ReprojectedTileService(
    private val upstream: Call.Factory,
    private val codec: TileCodec,
    private val executor: Executor = sharedPool,
    private val sourceCache: ByteLruCache = ByteLruCache(SOURCE_CACHE_BYTES),
    private val outputCache: ByteLruCache = ByteLruCache(OUTPUT_CACHE_BYTES),
) {
    private sealed interface Fetch {
        class Bytes(val data: ByteArray) : Fetch
        data object Missing : Fetch
        data object Failed : Fetch
    }

    private val inflight = ConcurrentHashMap<String, CompletableFuture<Fetch>>()

    fun tile(source: ReprojectedWmtsSource, z: Int, x: Int, y: Int): WarpedTile {
        val outKey = outputKey(source, z, x, y)
        outputCache.get(outKey)?.let { return WarpedTile(it.takeIf { b -> b.isNotEmpty() }, complete = true) }

        val matrix = source.matrix
        val out = source.outputPx
        val lat = WebMercator.tileYToLat(y + 0.5, z)
        var level = matrix.levelFor(WebMercator.CIRCUMFERENCE_M / (out * (1L shl z)) * cos(Math.toRadians(lat)))
        var grid = TileWarper.grid(matrix, level, z, x, y, out)
        var range = rangeOf(matrix, level, grid)
        while (range.count > MAX_SOURCE_TILES && level > 0) {
            level--
            grid = TileWarper.grid(matrix, level, z, x, y, out)
            range = rangeOf(matrix, level, grid)
        }
        if (range.count == 0) return WarpedTile(null, complete = true).also { outputCache.put(outKey, EMPTY) }

        val fetched = fetchAll(source, range.tiles())
        val decoded = HashMap<SourceTile, DecodedTile?>()
        var complete = fetched.values.none { it is Fetch.Failed }
        val warped = TileWarper.warp(grid, matrix, level, out) { col, row ->
            val tile = SourceTile(level, col, row)
            decoded.getOrPut(tile) {
                when (val f = fetched[tile]) {
                    is Fetch.Bytes -> codec.decode(f.data).also { if (it == null) complete = false }
                    else -> null
                }
            }
        }
        val png = warped?.let { codec.encodePng(it) }
        if (complete) outputCache.put(outKey, png ?: EMPTY)
        return WarpedTile(png, complete)
    }

    private fun rangeOf(matrix: WmtsTileMatrixSet, level: Int, grid: TileWarper.Grid): TileRange {
        val f = grid.footprint
        return matrix.rangeFor(level, f.u0, f.v0, f.u1, f.v1)
    }

    /** Fetches all [tiles] concurrently (bounded by the pool), waiting for all of them. */
    private fun fetchAll(source: ReprojectedWmtsSource, tiles: List<SourceTile>): Map<SourceTile, Fetch> {
        val futures = tiles.associateWith { tile -> fetchOne(source, tile) }
        return futures.mapValues { (_, f) -> try { f.join() } catch (_: RuntimeException) { Fetch.Failed } }
    }

    private fun fetchOne(source: ReprojectedWmtsSource, tile: SourceTile): CompletableFuture<Fetch> {
        val key = sourceKey(source, tile)
        sourceCache.get(key)?.let { return CompletableFuture.completedFuture(if (it.isEmpty()) Fetch.Missing else Fetch.Bytes(it)) }
        return inflight.computeIfAbsent(key) {
            CompletableFuture.supplyAsync({ download(source, tile, key) }, executor).whenComplete { _, _ -> inflight.remove(key) }
        }
    }

    private fun download(source: ReprojectedWmtsSource, tile: SourceTile, key: String): Fetch = try {
        val request = Request.Builder().url(source.upstreamUrl(tile)).build()
        upstream.newCall(request).execute().use { r ->
            when {
                r.code == 200 -> {
                    val data = r.body?.bytes() ?: ByteArray(0)
                    if (data.isEmpty() || data.size > MAX_SOURCE_BYTES) Fetch.Failed
                    else Fetch.Bytes(data).also { sourceCache.put(key, data) }
                }
                r.code == 404 || r.code == 204 -> Fetch.Missing.also { sourceCache.put(key, EMPTY) }
                else -> Fetch.Failed
            }
        }
    } catch (_: IOException) {
        Fetch.Failed
    } catch (_: RuntimeException) {
        Fetch.Failed
    }

    companion object {
        const val MAX_SOURCE_TILES = 16
        const val FETCH_THREADS = 4
        const val SOURCE_CACHE_BYTES = 8L * 1024 * 1024
        const val OUTPUT_CACHE_BYTES = 2L * 1024 * 1024
        private const val MAX_SOURCE_BYTES = 4 * 1024 * 1024
        private val EMPTY = ByteArray(0)

        /** Cache key of a warped tile. The virtual dir carries the output version, the size makes 256/512 px variants distinct. */
        fun outputKey(source: ReprojectedWmtsSource, z: Int, x: Int, y: Int): String =
            "${ReprojectedWmtsSource.VIRTUAL_DIR}/${source.id}/${source.outputPx}/$z/$x/$y"

        /** Cache key of a source tile: the source, and the matrix level, column and row. */
        fun sourceKey(source: ReprojectedWmtsSource, tile: SourceTile): String =
            "${source.id}/${tile.level}/${tile.col}/${tile.row}"

        private val sharedPool: Executor by lazy {
            Executors.newFixedThreadPool(
                FETCH_THREADS,
                ThreadFactory { r -> Thread(r, "reproject-fetch").apply { isDaemon = true } },
            )
        }
    }
}

/** A thread-safe least-recently-used map of byte arrays bounded by total size. Empty arrays are valid values. */
class ByteLruCache(private val maxBytes: Long) {
    private val map = object : LinkedHashMap<String, ByteArray>(16, 0.75f, true) {}
    private var bytes = 0L

    @Synchronized
    fun get(key: String): ByteArray? = map[key]

    @Synchronized
    fun put(key: String, value: ByteArray) {
        if (value.size > maxBytes) return
        map.put(key, value)?.let { bytes -= it.size }
        bytes += value.size
        val it = map.entries.iterator()
        while (bytes > maxBytes && it.hasNext()) {
            val e = it.next()
            bytes -= e.value.size
            it.remove()
        }
    }

    @Synchronized
    fun sizeBytes(): Long = bytes
}
