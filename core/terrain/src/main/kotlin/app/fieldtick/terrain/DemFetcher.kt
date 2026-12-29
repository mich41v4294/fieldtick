package app.fieldtick.terrain

import app.fieldtick.geo.Geo
import app.fieldtick.model.coverage.GeoPolygon
import app.fieldtick.model.terrain.DemGrid
import app.fieldtick.model.terrain.TerrainInfo
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sinh
import kotlin.math.tan

enum class DemFailure { NO_NETWORK, TOO_LARGE, NO_DATA, BAD_AREA }

sealed interface FetchOutcome {
    data class Ok(val grid: DemGrid, val info: TerrainInfo) : FetchOutcome
    data class Failed(val reason: DemFailure) : FetchOutcome
}

/**
 * Fetches the elevation of one area, on the user's action: the box of the polygon plus a margin, at most
 * [DemGrid.MAX_CELLS_PER_SIDE] cells per side, one request per source (a handful of tiles for the coarse fallback), with
 * timeouts. No bulk download, no retries in a loop. Blocking: call from a background thread.
 */
class DemFetcher(
    client: OkHttpClient,
    private val userAgent: String,
    private val sources: List<DemSource> = DemSources.ALL,
    private val terrariumBase: String = DemSources.TERRARIUM_URL,
) {
    private val http = client.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .callTimeout(75, TimeUnit.SECONDS)
        .build()

    /** The bounding box of [polygon] plus [MARGIN_M] on every side, or null when it is unusable or huge. */
    fun boxOf(polygon: GeoPolygon): Bbox? {
        if (!polygon.isUsable) return null
        val lats = polygon.outer.map { it.lat }
        val lons = polygon.outer.map { it.lon }
        if (lons.max() - lons.min() > 1.0) return null
        val midLat = (lats.min() + lats.max()) / 2
        val dLat = MARGIN_M / Geo.METERS_PER_DEG_LAT
        val dLon = MARGIN_M / (Geo.METERS_PER_DEG_LAT * cos(Math.toRadians(midLat)).coerceAtLeast(1e-3))
        return Bbox((lats.min() - dLat).coerceAtLeast(-90.0), lons.min() - dLon, (lats.max() + dLat).coerceAtMost(90.0), lons.max() + dLon)
    }

    fun fetch(polygon: GeoPolygon, onProgress: (String) -> Unit = {}): FetchOutcome {
        val box = boxOf(polygon) ?: return FetchOutcome.Failed(DemFailure.BAD_AREA)
        var networkError = false
        var tooLarge = false
        for (src in sources.filter { it.coverage.contains(box) }) {
            if (src.maxAreaKm2 != null && box.areaKm2 > src.maxAreaKm2) { tooLarge = true; continue }
            onProgress(src.label)
            val (cols, rows, cellM) = gridSize(box, src.resolutionM)
            val bytes = try {
                get(src.url(box, cols, rows), maxBytes = cols.toLong() * rows * 4 + 1_000_000)
            } catch (_: IOException) {
                networkError = true
                continue
            } ?: continue
            val raster = src.decode(bytes, cols, rows) ?: continue
            val grid = raster.toGrid(box.south, box.west, box.north, box.east)
            if (validShare(grid, polygon) < MIN_VALID_SHARE) continue
            return FetchOutcome.Ok(grid, src.info.copy(resolutionM = max(src.resolutionM, cellM)))
        }
        onProgress("terrarium")
        return when (val r = terrarium(box, polygon)) {
            is FetchOutcome.Ok -> r
            is FetchOutcome.Failed -> if (networkError && r.reason == DemFailure.NO_DATA) FetchOutcome.Failed(DemFailure.NO_NETWORK) else if (tooLarge && r.reason == DemFailure.NO_DATA) FetchOutcome.Failed(DemFailure.TOO_LARGE) else r
        }
    }

    // ---- national sources -----------------------------------------------------------------------------------------

    private fun get(url: HttpUrl, maxBytes: Long): ByteArray? {
        val req = Request.Builder().url(url).header("User-Agent", userAgent).build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val type = resp.header("Content-Type").orEmpty().lowercase()
            if (type.contains("xml") || type.contains("html") || type.contains("json") || type.startsWith("text/")) return null
            val body = resp.body ?: return null
            if (body.contentLength() > maxBytes) return null
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            body.byteStream().use { s ->
                while (true) {
                    val n = s.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > maxBytes) return null
                }
            }
            return out.toByteArray()
        }
    }

    // ---- coarse worldwide tiles ------------------------------------------------------------------------------------

    private fun terrarium(box: Bbox, polygon: GeoPolygon): FetchOutcome {
        var z = 13
        var range = tileRange(box, z)
        while (z > 9 && range.count > MAX_TILES) { z--; range = tileRange(box, z) }
        if (range.count > MAX_TILES) return FetchOutcome.Failed(DemFailure.TOO_LARGE)
        val mosaicW = (range.x1 - range.x0 + 1) * 256
        val mosaicH = (range.y1 - range.y0 + 1) * 256
        val mosaic = FloatArray(mosaicW * mosaicH) { Float.NaN }
        var got = 0
        var io = false
        for (ty in range.y0..range.y1) for (tx in range.x0..range.x1) {
            val url = "$terrariumBase/$z/$tx/$ty.png".toHttpUrl()
            val bytes = try {
                get(url, 600_000)
            } catch (_: IOException) {
                io = true
                null
            } ?: continue
            val img = Png.decode(bytes) ?: continue
            if (img.width != 256 || img.height != 256) continue
            got++
            val ox = (tx - range.x0) * 256
            val oy = (ty - range.y0) * 256
            for (y in 0 until 256) for (x in 0 until 256) mosaic[(oy + y) * mosaicW + ox + x] = GeoRaster.clean(Png.terrarium(img.rgb[y * 256 + x]))
        }
        if (got == 0) return FetchOutcome.Failed(if (io) DemFailure.NO_NETWORK else DemFailure.NO_DATA)
        // Resample to a lat/lon grid at the pixel size of the tiles.
        val midLat = (box.south + box.north) / 2
        val pxM = 156_543.03392 * cos(Math.toRadians(midLat)) / (1 shl z)
        val rows = ceil(box.latSpan * Geo.METERS_PER_DEG_LAT / pxM).toInt().coerceIn(2, DemGrid.MAX_CELLS_PER_SIDE)
        val cols = ceil(box.lonSpan * Geo.METERS_PER_DEG_LAT * cos(Math.toRadians(midLat)) / pxM).toInt().coerceIn(2, DemGrid.MAX_CELLS_PER_SIDE)
        val dLat = box.latSpan / rows
        val dLon = box.lonSpan / cols
        val zOut = FloatArray(rows * cols)
        val n = (1 shl z) * 256.0
        for (r in 0 until rows) {
            val lat = box.north - (r + 0.5) * dLat
            val fy = mercY(lat) * n - range.y0 * 256 - 0.5
            for (c in 0 until cols) {
                val lon = box.west + (c + 0.5) * dLon
                val fx = ((lon + 180.0) / 360.0) * n - range.x0 * 256 - 0.5
                zOut[r * cols + c] = bilinear(mosaic, mosaicW, mosaicH, fx, fy)
            }
        }
        val grid = DemGrid(box.south, box.west, dLat, dLon, rows, cols, zOut)
        if (validShare(grid, polygon) < MIN_VALID_SHARE) return FetchOutcome.Failed(DemFailure.NO_DATA)
        return FetchOutcome.Ok(grid, DemSources.TERRARIUM)
    }

    private class TileRange(val x0: Int, val x1: Int, val y0: Int, val y1: Int) {
        val count: Int get() = (x1 - x0 + 1) * (y1 - y0 + 1)
    }

    private fun tileRange(box: Bbox, z: Int): TileRange {
        val n = 1 shl z
        fun tx(lon: Double) = floor((lon + 180.0) / 360.0 * n).toInt().coerceIn(0, n - 1)
        fun ty(lat: Double) = floor(mercY(lat) * n).toInt().coerceIn(0, n - 1)
        return TileRange(tx(box.west), tx(box.east), ty(box.north), ty(box.south))
    }

    private fun bilinear(m: FloatArray, w: Int, h: Int, fx: Double, fy: Double): Float {
        val x0 = floor(fx).toInt().coerceIn(0, w - 2)
        val y0 = floor(fy).toInt().coerceIn(0, h - 2)
        val tx = (fx - x0).coerceIn(0.0, 1.0)
        val ty = (fy - y0).coerceIn(0.0, 1.0)
        val a = m[y0 * w + x0]
        val b = m[y0 * w + x0 + 1]
        val c = m[(y0 + 1) * w + x0]
        val d = m[(y0 + 1) * w + x0 + 1]
        if (a.isNaN() || b.isNaN() || c.isNaN() || d.isNaN()) return Float.NaN
        return ((a * (1 - tx) + b * tx) * (1 - ty) + (c * (1 - tx) + d * tx) * ty).toFloat()
    }

    companion object {
        /** A fetcher with its own HTTP client (callers outside this module need no OkHttp dependency). */
        fun create(userAgent: String): DemFetcher = DemFetcher(OkHttpClient(), userAgent)

        const val MARGIN_M = 40.0
        const val MAX_TILES = 25
        const val MIN_VALID_SHARE = 0.9

        /** Normalised Web-Mercator y in [0, 1], 0 at the north. */
        fun mercY(lat: Double): Double {
            val r = Math.toRadians(lat.coerceIn(-85.05, 85.05))
            return (1 - ln(tan(r) + 1 / cos(r)) / PI) / 2
        }

        fun latOfMercY(y: Double): Double = Math.toDegrees(atan(sinh(PI * (1 - 2 * y))))

        /** Columns, rows and the ground cell size: native resolution, coarser when the 2000-cell cap requires it. */
        fun gridSize(box: Bbox, resM: Double): Triple<Int, Int, Double> {
            val midLat = (box.south + box.north) / 2
            val heightM = box.latSpan * Geo.METERS_PER_DEG_LAT
            val widthM = box.lonSpan * Geo.METERS_PER_DEG_LAT * cos(Math.toRadians(midLat))
            // Square pixels in degrees (what ArcGIS expects for the aspect of the box): the finer axis sets the count.
            var cell = resM
            while (true) {
                val rows = ceil(heightM / cell).toInt().coerceAtLeast(2)
                val cols = ceil(box.lonSpan / box.latSpan * rows).toInt().coerceAtLeast(2)
                if (rows <= DemGrid.MAX_CELLS_PER_SIDE && cols <= DemGrid.MAX_CELLS_PER_SIDE) return Triple(cols, rows, max(cell, resM).coerceAtLeast(heightM / rows))
                cell *= 1.25
                if (cell > 1000 || widthM <= 0) return Triple(2, 2, cell)
            }
        }

        /** Share of the grid cells inside [polygon] that hold a height. */
        fun validShare(grid: DemGrid, polygon: GeoPolygon): Double {
            val ring = polygon.outer
            var total = 0
            var valid = 0
            val strideR = max(1, grid.rows / 200)
            val strideC = max(1, grid.cols / 200)
            var r = 0
            while (r < grid.rows) {
                val lat = grid.latOfRow(r)
                var c = 0
                while (c < grid.cols) {
                    val lon = grid.lonOfCol(c)
                    if (inside(ring, lat, lon)) { total++; if (!grid.at(r, c).isNaN()) valid++ }
                    c += strideC
                }
                r += strideR
            }
            return if (total == 0) 0.0 else valid.toDouble() / total
        }

        private fun inside(ring: List<app.fieldtick.model.coverage.GeoPoint>, lat: Double, lon: Double): Boolean {
            var inside = false
            var j = ring.size - 1
            for (i in ring.indices) {
                val a = ring[i]
                val b = ring[j]
                if ((a.lat > lat) != (b.lat > lat) && lon < a.lon + (lat - a.lat) / (b.lat - a.lat) * (b.lon - a.lon)) inside = !inside
                j = i
            }
            return inside
        }
    }
}
