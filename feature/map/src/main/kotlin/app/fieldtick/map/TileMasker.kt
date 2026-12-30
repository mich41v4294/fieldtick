package app.fieldtick.map

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.tan

/** Provider-specific opaque "no data" pixel colours (0xRRGGBB) that must become transparent. */
class NoData(val rgb: IntArray, val tolerance: Int = 0)

/**
 * Pure pixel work for LiDAR tile masking, independent of Android (decode/encode live in [TileCodec]).
 * Everything operates on straight-alpha ARGB [IntArray]s; hot loops allocate nothing.
 */
object TileMasker {
    const val SIZE = 256
    private const val SUBSAMPLES = 4

    /**
     * Coverage (0..255, anti-aliased) of the polygon [rings] (lon/lat, even-odd) over tile z/x/y,
     * rasterised in Web Mercator pixel space of a [size] x [size] tile: 4 vertical sub-scanlines and
     * exact horizontal span coverage per pixel.
     */
    fun rasterize(rings: List<DoubleArray>, z: Int, x: Int, y: Int, size: Int = SIZE): ByteArray {
        val world = size.toDouble() * (1L shl z)
        val ox = x.toDouble() * size
        val oy = y.toDouble() * size
        // Latitude band of the tile rows: edges outside it are skipped before the costly Mercator projection.
        val latTop = Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * oy / world))))
        val latBottom = Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * (oy + size) / world))))
        var edgeCount = 0
        for (r in rings) edgeCount += r.size / 2 - 1
        val ex0 = DoubleArray(edgeCount); val ey0 = DoubleArray(edgeCount)
        val ex1 = DoubleArray(edgeCount); val ey1 = DoubleArray(edgeCount)
        var n = 0
        for (ring in rings) {
            var px = 0.0
            var py = 0.0
            var prevProjected = false
            var prevLat = ring[1]
            var i = 2
            while (i < ring.size) {
                val lat = ring[i + 1]
                if ((prevLat > latTop && lat > latTop) || (prevLat < latBottom && lat < latBottom)) {
                    // Entirely above or below the tile rows: never crosses a sub-scanline of this tile.
                    prevLat = lat
                    prevProjected = false
                    i += 2
                    continue
                }
                if (!prevProjected) {
                    px = (ring[i - 2] + 180.0) / 360.0 * world - ox
                    py = mercY(ring[i - 1]) * world - oy
                }
                val cx = (ring[i] + 180.0) / 360.0 * world - ox
                val cy = mercY(lat) * world - oy
                prevLat = lat
                if (py != cy) {
                    val minY = if (py < cy) py else cy
                    val maxY = if (py < cy) cy else py
                    // Keep every edge that spans the tile's rows: edges left or right of it still pair up crossings.
                    if (maxY > 0.0 && minY < size) {
                        if (py < cy) { ex0[n] = px; ey0[n] = py; ex1[n] = cx; ey1[n] = cy }
                        else { ex0[n] = cx; ey0[n] = cy; ex1[n] = px; ey1[n] = py }
                        n++
                    }
                }
                px = cx; py = cy
                prevProjected = true
                i += 2
            }
        }
        val mask = ByteArray(size * size)
        if (n == 0) return mask
        // Active-edge list: edges sorted by their top y, so each sub-scanline only visits the edges that span it
        // (a detailed border has tens of thousands of sub-pixel edges per tile; scanning them all per line was slow).
        val order = (0 until n).sortedBy { ey0[it] }.toIntArray()
        var nextEdge = 0
        val active = IntArray(n)
        var activeCount = 0
        val crossings = DoubleArray(n)
        val acc = DoubleArray(size)
        val scale = 255.0 / SUBSAMPLES
        for (row in 0 until size) {
            java.util.Arrays.fill(acc, 0.0)
            var any = false
            for (s in 0 until SUBSAMPLES) {
                val sy = row + (s + 0.5) / SUBSAMPLES
                while (nextEdge < n && ey0[order[nextEdge]] <= sy) active[activeCount++] = order[nextEdge++]
                var c = 0
                var keepCount = 0
                for (ai in 0 until activeCount) {
                    val e = active[ai]
                    if (sy < ey1[e]) {
                        active[keepCount++] = e
                        val x = ex0[e] + (sy - ey0[e]) * (ex1[e] - ex0[e]) / (ey1[e] - ey0[e])
                        // insertion sort keeps crossings ordered without allocation
                        var j = c
                        while (j > 0 && crossings[j - 1] > x) { crossings[j] = crossings[j - 1]; j-- }
                        crossings[j] = x
                        c++
                    }
                }
                activeCount = keepCount
                var k = 0
                while (k + 1 < c) {
                    var a = crossings[k]
                    var b = crossings[k + 1]
                    k += 2
                    if (b <= 0.0 || a >= size) continue
                    if (a < 0.0) a = 0.0
                    if (b > size) b = size.toDouble()
                    any = true
                    val ia = floor(a).toInt()
                    val ib = floor(b).toInt()
                    if (ia == ib) {
                        acc[ia] += b - a
                    } else {
                        acc[ia] += ia + 1 - a
                        for (p in ia + 1 until ib) acc[p] += 1.0
                        if (ib < size) acc[ib] += b - ib
                    }
                }
            }
            if (any) {
                val base = row * size
                for (p in 0 until size) {
                    val v = (acc[p] * scale + 0.5).toInt()
                    mask[base + p] = (if (v > 255) 255 else v).toByte()
                }
            }
        }
        return mask
    }

    private fun mercY(lat: Double): Double {
        val l = lat.coerceIn(-app.fieldtick.geo.Geo.MAX_MERCATOR_LAT, app.fieldtick.geo.Geo.MAX_MERCATOR_LAT)
        return 0.5 - ln(tan(PI / 4.0 + Math.toRadians(l) / 2.0)) / (2.0 * PI)
    }

    /** Multiplies each pixel's alpha by the matching [mask] coverage. Returns the number of visible pixels left. */
    fun applyMask(argb: IntArray, mask: ByteArray): Int {
        var visible = 0
        for (i in argb.indices) {
            val m = mask[i].toInt() and 0xFF
            val px = argb[i]
            if (m != 255) {
                val a = ((px ushr 24) * m + 127) / 255
                argb[i] = (a shl 24) or (px and 0xFFFFFF)
                if (a != 0) visible++
            } else if ((px ushr 24) != 0) visible++
        }
        return visible
    }

    /** Makes pixels matching [noData] fully transparent. Returns how many were keyed. */
    fun keyNoData(argb: IntArray, noData: NoData): Int {
        var keyed = 0
        val tol = noData.tolerance
        val colours = noData.rgb
        for (i in argb.indices) {
            val px = argb[i]
            if ((px ushr 24) == 0) continue
            val r = (px shr 16) and 0xFF; val g = (px shr 8) and 0xFF; val b = px and 0xFF
            for (c in colours) {
                if (abs(r - ((c shr 16) and 0xFF)) <= tol && abs(g - ((c shr 8) and 0xFF)) <= tol && abs(b - (c and 0xFF)) <= tol) {
                    argb[i] = px and 0xFFFFFF
                    keyed++
                    break
                }
            }
        }
        return keyed
    }

    /** Composites each pixel onto opaque [rgb] (0xRRGGBB), leaving every pixel fully opaque. Returns how many had alpha < 255. */
    fun flatten(argb: IntArray, rgb: Int): Int {
        var changed = 0
        val br = (rgb shr 16) and 0xFF; val bg = (rgb shr 8) and 0xFF; val bb = rgb and 0xFF
        for (i in argb.indices) {
            val px = argb[i]
            val a = px ushr 24
            if (a == 255) continue
            changed++
            val r = (((px shr 16) and 0xFF) * a + br * (255 - a) + 127) / 255
            val g = (((px shr 8) and 0xFF) * a + bg * (255 - a) + 127) / 255
            val b = ((px and 0xFF) * a + bb * (255 - a) + 127) / 255
            argb[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return changed
    }

    private fun abs(v: Int) = if (v < 0) -v else v
}

/** Decoded straight-alpha ARGB pixels. */
class DecodedTile(val width: Int, val height: Int, val argb: IntArray)

/** Image codec seam: Android's [BitmapFactory]-based implementation in production, ImageIO in tests. */
interface TileCodec {
    /** Decodes PNG or JPEG; null when the bytes are not a decodable image. */
    fun decode(bytes: ByteArray): DecodedTile?
    fun encodePng(tile: DecodedTile): ByteArray
}

/** Result of processing one proxied tile. */
sealed interface LidarTileResult {
    /** Serve the upstream bytes untouched. */
    data object PassThrough : LidarTileResult
    /** Serve these PNG bytes (with alpha). */
    class Png(val bytes: ByteArray) : LidarTileResult
    /** Nothing visible remains: serve a transparent tile. */
    data object Empty : LidarTileResult
}

/**
 * Masks a provider tile to its border polygon and keys provider no-data colours, caching the per-tile
 * polygon coverage in a small LRU (only border-straddling tiles need one).
 */
class LidarTileProcessor(private val codec: TileCodec, private val maxMasks: Int = 48) {
    private data class Key(val id: String, val z: Int, val x: Int, val y: Int)

    private val masks = object : LinkedHashMap<Key, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, ByteArray>?) = size > maxMasks
    }

    val cachedMasks: Int get() = synchronized(masks) { masks.size }

    fun mask(provider: LidarProvider, rings: List<DoubleArray>, z: Int, x: Int, y: Int): ByteArray {
        val key = Key(provider.id, z, x, y)
        synchronized(masks) { masks[key]?.let { return it } }
        val m = TileMasker.rasterize(rings, z, x, y)
        synchronized(masks) { masks[key] = m }
        return m
    }

    fun process(provider: LidarProvider, z: Int, x: Int, y: Int, bytes: ByteArray): LidarTileResult {
        val rings = CountryBorders.rings(provider.id) ?: return LidarTileResult.PassThrough
        val cls = CountryBorders.classify(rings, GeoMath.tileBounds(z, x, y))
        if (cls == CountryBorders.OUTSIDE) return LidarTileResult.Empty
        val noData = provider.noData
        val flat = provider.flattenOnto
        if (cls == CountryBorders.INSIDE && noData == null && flat == null) return LidarTileResult.PassThrough
        val tile = codec.decode(bytes) ?: return LidarTileResult.PassThrough
        if (noData != null) TileMasker.keyNoData(tile.argb, noData)
        if (flat != null) TileMasker.flatten(tile.argb, flat)
        if (cls == CountryBorders.PARTIAL && tile.width == TileMasker.SIZE && tile.height == TileMasker.SIZE) {
            val visible = TileMasker.applyMask(tile.argb, mask(provider, rings, z, x, y))
            if (visible == 0) return LidarTileResult.Empty
        } else if (tile.argb.none { (it ushr 24) != 0 }) {
            return LidarTileResult.Empty
        }
        return LidarTileResult.Png(codec.encodePng(tile))
    }
}
