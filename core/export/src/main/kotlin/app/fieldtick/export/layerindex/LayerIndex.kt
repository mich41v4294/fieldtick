package app.fieldtick.export.layerindex

import app.fieldtick.export.PointField
import app.fieldtick.export.PointLink
import app.fieldtick.export.PointRecord
import app.fieldtick.model.CustomMapBounds
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.floor

/** One thing to draw for a viewport: a single point ([count] == 1, [id] = record id) or a cluster of [count] points. */
class IndexedHit(val id: Int, val lat: Double, val lon: Double, val colorId: Int, val count: Int) {
    val isCluster: Boolean get() = count > 1
}

/** Result of [LayerIndex.query]: [hits] plus how it was produced. */
class ViewportResult(val hits: List<IndexedHit>, val clustered: Boolean, val sampled: Boolean, val candidates: Int)

class IndexedLine(val colorId: Int, val isRoute: Boolean, val isArea: Boolean, /** lat, lon, lat, lon ... in degrees */ val coords: DoubleArray)

/** The stored details of one indexed waypoint ([record]) and its position. */
class PointLabel(val record: PointRecord, val lat: Double, val lon: Double) {
    val name: String get() = record.name
}

/**
 * Read side of the layer index written by [LayerIndexBuilder]. The file is memory-mapped, so a 1M-point layer costs
 * no heap beyond the small objects of one query result. Instances are safe to use from several threads.
 *
 * - [query]: waypoints for a viewport - every point when it holds at most `budget`, otherwise precomputed grid
 *   clusters (count + centroid) of a cell size near 64 px at the current zoom.
 * - [lines]: tracks and routes inside a viewport, simplified with the precomputed Douglas-Peucker importances to
 *   about one pixel of tolerance at the zoom.
 * - [label]: the parsed details of one point (name, fields, links, text), read lazily from the records blob;
 *   [name] reads only the name, for searching.
 */
class LayerIndex private constructor(
    private val buf: ByteBuffer,
    val sourceBytes: Long,
    val pointCount: Int,
    val hidden: Boolean,
    val bounds: CustomMapBounds?,
    private val pointsOff: Int,
    private val namesOff: Int,
    private val namesLen: Int,
    private val levelCount: Int,
    private val dirOff: Int,
    private val segCount: Int,
    private val segOff: Int,
    private val segPtsOff: Int,
    val palette: List<String>,
    private val channel: FileChannel?,
) : Closeable {
    val clusterLevels: Int get() = levelCount
    val segmentCount: Int get() = segCount

    /**
     * The file is a cache in app storage, mapped read-only. [parse] checks the section table and every cluster directory entry,
     * but not each record, which would read the whole file on open; a record that still points outside the file (bit rot, a
     * truncated copy) then answers with [fallback] (nothing to draw) instead of crashing the map.
     */
    private inline fun <T> guard(fallback: T, block: () -> T): T = try {
        block()
    } catch (e: IndexOutOfBoundsException) {
        fallback
    } catch (e: java.nio.BufferUnderflowException) {
        fallback
    } catch (e: IllegalArgumentException) {
        fallback
    } catch (e: NegativeArraySizeException) {
        fallback
    }

    /**
     * The most common point colour id (palette index) of the layer, sampled with a stride so a million points cost
     * a few thousand reads; the colour of this layer's clusters. 0 = the default point colour.
     */
    val dominantColorId: Int by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (pointCount == 0) return@lazy 0
        val stride = maxOf(1, pointCount / 20_000)
        val counts = HashMap<Int, Int>()
        var i = 0
        guard(Unit) { while (i < pointCount) { counts.merge(colorOf(i), 1, Int::plus); i += stride } }
        counts.maxByOrNull { it.value }?.key ?: 0
    }

    /** Number of area (closed ring) segments stored; 0 when the layer was indexed without areas. */
    val areaCount: Int by lazy(LazyThreadSafetyMode.PUBLICATION) {
        var n = 0
        guard(Unit) { for (s in 0 until segCount) if (buf.getInt(segOff + s * LayerIndexBuilder.SEG_BYTES + 28) == 2) n++ }
        n
    }

    private fun morton(i: Int) = buf.getInt(pointsOff + i * LayerIndexBuilder.POINT_BYTES)
    private fun latE7(i: Int) = buf.getInt(pointsOff + i * LayerIndexBuilder.POINT_BYTES + 4)
    private fun lonE7(i: Int) = buf.getInt(pointsOff + i * LayerIndexBuilder.POINT_BYTES + 8)
    private fun nameOff(i: Int) = buf.getInt(pointsOff + i * LayerIndexBuilder.POINT_BYTES + 12)
    private fun colorOf(i: Int) = buf.getInt(pointsOff + i * LayerIndexBuilder.POINT_BYTES + 16)

    fun latitude(id: Int): Double = latE7(id) / Geo.E7
    fun longitude(id: Int): Double = lonE7(id) / Geo.E7
    fun colorId(id: Int): Int = colorOf(id)

    /** First record whose Morton code is >= [code]. */
    private fun lowerBound(code: Int): Int {
        var lo = 0
        var hi = pointCount
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (morton(mid) < code) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private class Box(val w: Double, val s: Double, val e: Double, val n: Double)

    /** Splits a (possibly antimeridian-crossing or over-wide) lon range into plain boxes. */
    private fun boxes(west: Double, south: Double, east: Double, north: Double): List<Box> {
        val s = minOf(south, north).coerceIn(-90.0, 90.0)
        val n = maxOf(south, north).coerceIn(-90.0, 90.0)
        if (east - west >= 360.0) return listOf(Box(-180.0, s, 180.0, n))
        fun wrap(l: Double): Double { var x = (l + 180.0) % 360.0; if (x < 0) x += 360.0; return x - 180.0 }
        val w = wrap(west)
        val e = wrap(east)
        return if (w <= e) listOf(Box(w, s, e, n)) else listOf(Box(w, s, 180.0, n), Box(-180.0, s, e, n))
    }

    /** Calls [fn] with contiguous record ranges `[from, to)` that together cover every point inside the tile box. */
    private inline fun forRanges(x0: Int, x1: Int, y0: Int, y1: Int, fn: (Int, Int) -> Unit) {
        var q = Geo.BITS
        while (q > 0) {
            val sh = Geo.BITS - q
            val cells = ((x1 ushr sh) - (x0 ushr sh) + 1).toLong() * ((y1 ushr sh) - (y0 ushr sh) + 1)
            if (cells <= 64) break
            q--
        }
        val sh = Geo.BITS - q
        val span = 30 - 2 * q
        for (cy in (y0 ushr sh)..(y1 ushr sh)) for (cx in (x0 ushr sh)..(x1 ushr sh)) {
            val prefix = Geo.morton(cx, cy)
            val lo = prefix shl span
            val hiCode = lo + ((1 shl span) - 1)
            val from = lowerBound(lo)
            val to = if (hiCode == Int.MAX_VALUE) pointCount else lowerBound(hiCode + 1)
            if (to > from) fn(from, to)
        }
    }

    /**
     * Waypoints in the viewport. [zoom] is the MapLibre zoom (512 px tiles). At most about [budget] hits are returned
     * for any viewport; below [budget] candidates every point is returned exactly (never a duplicate or a miss).
     */
    fun query(west: Double, south: Double, east: Double, north: Double, zoom: Double, budget: Int = DEFAULT_BUDGET): ViewportResult =
        guard(ViewportResult(emptyList(), false, false, 0)) { queryUnchecked(west, south, east, north, zoom, budget) }

    private fun queryUnchecked(west: Double, south: Double, east: Double, north: Double, zoom: Double, budget: Int): ViewportResult {
        if (pointCount == 0) return ViewportResult(emptyList(), false, false, 0)
        val parts = boxes(west, south, east, north)
        // Candidates (an upper bound: whole boundary cells) decide between points and clusters.
        var candidates = 0
        for (b in parts) forRanges(Geo.tileX(b.w), Geo.tileX(b.e), Geo.tileY(b.n), Geo.tileY(b.s)) { f, t -> candidates += t - f }
        val wanted = floor(zoom).toInt() + 3
        val hardCap = budget * 4
        val clusterLevel = when {
            candidates <= budget -> 0
            levelCount == 0 -> 0
            wanted <= levelCount -> wanted.coerceAtLeast(1)
            candidates <= hardCap -> 0
            else -> levelCount
        }
        val out = ArrayList<IndexedHit>(minOf(candidates, hardCap).coerceAtLeast(16))
        if (clusterLevel == 0) {
            val limit = if (candidates <= budget) Int.MAX_VALUE else hardCap
            val stride = if (candidates > limit) (candidates + limit - 1) / limit else 1
            for (b in parts) {
                forRanges(Geo.tileX(b.w), Geo.tileX(b.e), Geo.tileY(b.n), Geo.tileY(b.s)) { from, to ->
                    var i = from
                    while (i < to) {
                        val la = latE7(i) / Geo.E7
                        val lo = lonE7(i) / Geo.E7
                        if (la >= b.s && la <= b.n && lo >= b.w && lo <= b.e) out += IndexedHit(i, la, lo, colorOf(i), 1)
                        i += stride
                    }
                }
            }
            return ViewportResult(out, false, stride > 1, candidates)
        }
        for (b in parts) clusters(b, clusterLevel, out)
        return ViewportResult(out, true, false, candidates)
    }

    private fun clusters(b: Box, requested: Int, out: MutableList<IndexedHit>) {
        var level = requested.coerceIn(1, levelCount)
        val x = Geo.tileX(b.w) to Geo.tileX(b.e)
        val y = Geo.tileY(b.n) to Geo.tileY(b.s)
        // A huge viewport must not enumerate millions of empty cells.
        while (level > 1) {
            val sh = Geo.BITS - level
            val cells = ((x.second ushr sh) - (x.first ushr sh) + 1).toLong() * ((y.second ushr sh) - (y.first ushr sh) + 1)
            if (cells <= 6000) break
            level--
        }
        val base = buf.getLong(dirOff + (level - 1) * 12).toInt()
        val cells = buf.getInt(dirOff + (level - 1) * 12 + 8)
        val sh = Geo.BITS - level
        for (cy in (y.first ushr sh)..(y.second ushr sh)) for (cx in (x.first ushr sh)..(x.second ushr sh)) {
            val key = Geo.morton(cx, cy)
            var lo = 0
            var hi = cells
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (buf.getInt(base + mid * LayerIndexBuilder.CLUSTER_BYTES) < key) lo = mid + 1 else hi = mid
            }
            if (lo < cells) {
                val at = base + lo * LayerIndexBuilder.CLUSTER_BYTES
                if (buf.getInt(at) == key) {
                    out += IndexedHit(-1, buf.getInt(at + 8) / Geo.E7, buf.getInt(at + 12) / Geo.E7, 0, buf.getInt(at + 4))
                }
            }
        }
    }

    /** Per-level cell counts: the sum of `count` over one level is always the number of indexed points. */
    fun clusterCells(level: Int): List<IndexedHit> = guard(emptyList()) { clusterCellsUnchecked(level) }

    private fun clusterCellsUnchecked(level: Int): List<IndexedHit> {
        if (level < 1 || level > levelCount) return emptyList()
        val base = buf.getLong(dirOff + (level - 1) * 12).toInt()
        val cells = buf.getInt(dirOff + (level - 1) * 12 + 8)
        return List(cells) { i ->
            val at = base + i * LayerIndexBuilder.CLUSTER_BYTES
            IndexedHit(-1, buf.getInt(at + 8) / Geo.E7, buf.getInt(at + 12) / Geo.E7, 0, buf.getInt(at + 4))
        }
    }

    fun label(id: Int): PointLabel? = guard(null) { labelUnchecked(id) }

    private fun labelUnchecked(id: Int): PointLabel? {
        if (id < 0 || id >= pointCount) return null
        val off = nameOff(id)
        val record = if (off >= 0 && off + 2 <= namesLen) RecordReader(namesOff + off).read() else PointRecord("")
        return PointLabel(record, latitude(id), longitude(id))
    }

    /** Name of point [id] alone ("" when it has none or the record is damaged); cheap enough to scan every point. */
    fun name(id: Int): String = guard("") {
        if (id < 0 || id >= pointCount) return@guard ""
        val off = nameOff(id)
        if (off < 0 || off + 2 > namesLen) "" else RecordReader(namesOff + off).string()
    }

    /** Reads one record, never past the end of the records blob (a damaged length ends the record early). */
    private inner class RecordReader(private var p: Int) {
        private val end = namesOff + namesLen

        private fun u16(): Int {
            if (p + 2 > end) throw IndexOutOfBoundsException()
            return (buf.getShort(p).toInt() and 0xffff).also { p += 2 }
        }

        fun string(): String {
            val len = u16()
            if (p + len > end) throw IndexOutOfBoundsException()
            return readUtf(buf, p, len).also { p += len }
        }

        fun read(): PointRecord {
            val name = string()
            val type = string()
            val text = string()
            val fieldCount = u16()
            val fields = ArrayList<PointField>(minOf(fieldCount, PointRecord.MAX_FIELDS))
            for (i in 0 until fieldCount) {
                val k = string(); val v = string()
                if (fields.size < PointRecord.MAX_FIELDS) fields += PointField(k, v)
            }
            val linkCount = u16()
            val links = ArrayList<PointLink>(minOf(linkCount, PointRecord.MAX_LINKS))
            for (i in 0 until linkCount) {
                if (p + 1 > end) throw IndexOutOfBoundsException()
                val flags = buf.get(p).toInt(); p++
                val u = string(); val l = string()
                if (links.size < PointRecord.MAX_LINKS) links += PointLink(u, l, flags and 1 != 0)
            }
            return PointRecord(name, type, text, fields, links)
        }
    }

    /**
     * Track/route polylines inside the viewport. A vertex survives when its Douglas-Peucker importance is at least
     * [pixelTolerance] pixels at [zoom]; edges outside the box are dropped. If more than [maxPoints] vertices would
     * be returned the tolerance doubles until the result fits.
     */
    fun lines(
        west: Double, south: Double, east: Double, north: Double, zoom: Double,
        maxPoints: Int = DEFAULT_LINE_POINTS, pixelTolerance: Double = 1.0,
    ): List<IndexedLine> = guard(emptyList()) { linesUnchecked(west, south, east, north, zoom, maxPoints, pixelTolerance) }

    private fun linesUnchecked(
        west: Double, south: Double, east: Double, north: Double, zoom: Double, maxPoints: Int, pixelTolerance: Double,
    ): List<IndexedLine> {
        if (segCount == 0) return emptyList()
        val parts = boxes(west, south, east, north)
        val midLat = (south + north) / 2
        var tol = Geo.metersPerPixel(midLat, zoom) * pixelTolerance
        repeat(12) {
            val r = emitLines(parts, tol, maxPoints)
            if (r != null) return r
            tol *= 2
        }
        return emptyList()
    }

    private fun emitLines(parts: List<Box>, tolM: Double, maxPoints: Int): List<IndexedLine>? {
        val result = ArrayList<IndexedLine>()
        var total = 0
        val tol = tolM.toFloat()
        for (b in parts) for (s in 0 until segCount) {
            val at = segOff + s * LayerIndexBuilder.SEG_BYTES
            val start = buf.getInt(at)
            val count = buf.getInt(at + 4)
            val sMinLat = buf.getInt(at + 8) / Geo.E7; val sMinLon = buf.getInt(at + 12) / Geo.E7
            val sMaxLat = buf.getInt(at + 16) / Geo.E7; val sMaxLon = buf.getInt(at + 20) / Geo.E7
            if (sMaxLat < b.s || sMinLat > b.n || sMaxLon < b.w || sMinLon > b.e) continue
            // Whole segment smaller than a pixel: nothing to draw.
            val extent = Geo.hypot(
                (sMaxLat - sMinLat) * Geo.KY_METERS_PER_DEG_LAT,
                (sMaxLon - sMinLon) * Geo.kxMetersPerDegLon((sMaxLat + sMinLat) / 2),
            )
            if (extent < tolM) continue
            val color = buf.getInt(at + 24)
            val kindCode = buf.getInt(at + 28)
            val route = kindCode == 1
            val area = kindCode == 2
            var run = DoubleArray(64)
            var runN = 0
            fun flush() {
                if (runN >= 2) { result += IndexedLine(color, route, area, run.copyOf(runN * 2)); total += runN }
                runN = 0
            }
            var pLat = 0.0; var pLon = 0.0; var havePrev = false
            for (k in 0 until count) {
                val pa = segPtsOff + (start + k) * LayerIndexBuilder.SEGPT_BYTES
                val imp = buf.getFloat(pa + 8)
                if (imp < tol) continue
                val la = buf.getInt(pa) / Geo.E7
                val lo = buf.getInt(pa + 4) / Geo.E7
                if (havePrev) {
                    // A ring is drawn whole (clipping would cut the polygon into open pieces); lines are clipped edge by edge.
                    val visible = area || maxOf(la, pLat) >= b.s && minOf(la, pLat) <= b.n && maxOf(lo, pLon) >= b.w && minOf(lo, pLon) <= b.e
                    if (visible) {
                        if (runN == 0) {
                            if (run.size < 4) run = DoubleArray(64)
                            run[0] = pLat; run[1] = pLon; runN = 1
                        }
                        if (runN * 2 + 2 > run.size) run = run.copyOf(run.size * 2)
                        run[runN * 2] = la; run[runN * 2 + 1] = lo; runN++
                    } else flush()
                }
                pLat = la; pLon = lo; havePrev = true
                if (total + runN > maxPoints) return null
            }
            flush()
            if (total > maxPoints) return null
        }
        return result
    }

    /** Visits every indexed point in Morton order (tests, tooling). */
    fun forEachPoint(fn: (id: Int, lat: Double, lon: Double) -> Unit) {
        for (i in 0 until pointCount) {
            val lat = guard(Double.NaN) { latitude(i) }
            if (!lat.isNaN()) fn(i, lat, longitude(i))
        }
    }

    override fun close() {
        // The mapping is released by the GC; closing the channel early is enough for the file handle.
        runCatching { channel?.close() }
    }

    companion object {
        const val DEFAULT_BUDGET = 6000

        private fun readUtf(b: ByteBuffer, at: Int, len: Int): String {
            val bytes = ByteArray(len)
            val d = b.duplicate()
            d.position(at)
            d.get(bytes)
            return String(bytes, Charsets.UTF_8)
        }
        const val DEFAULT_LINE_POINTS = 60_000

        /** Opens [file]; null when it is missing, truncated, of another version or otherwise unusable. */
        fun open(file: File): LayerIndex? {
            if (!file.isFile || file.length() < LayerIndexBuilder.HEADER || file.length() >= Int.MAX_VALUE) return null
            return try {
                RandomAccessFile(file, "r").use { raf ->
                    val ch = raf.channel
                    val map = ch.map(FileChannel.MapMode.READ_ONLY, 0, ch.size())
                    parse(map, ch.size())
                }
            } catch (e: Exception) {
                null
            }
        }

        private fun parse(b: ByteBuffer, size: Long): LayerIndex? {
            if (b.getInt(0) != LayerIndexBuilder.MAGIC || b.getInt(4) != LayerIndexBuilder.VERSION) return null
            val sourceBytes = b.getLong(8)
            val n = b.getInt(16)
            val hidden = b.getInt(20) == 1
            val bounds = if (n > 0 || b.getInt(84) > 0) CustomMapBounds(
                b.getInt(24) / Geo.E7, b.getInt(28) / Geo.E7, b.getInt(32) / Geo.E7, b.getInt(36) / Geo.E7,
            ) else null
            val pointsOff = b.getLong(40)
            val namesOff = b.getLong(48)
            val namesLen = b.getLong(56)
            val paletteOff = b.getLong(64).toInt()
            val dirOff = b.getLong(72)
            val levels = b.getInt(80)
            val segs = b.getInt(84)
            val segOff = b.getLong(88)
            val segPtsOff = b.getLong(96)
            val sn = b.getInt(104)
            val fileEnd = b.getLong(108)
            if (fileEnd != size || n < 0 || segs < 0 || levels < 0 || levels > LayerIndexBuilder.MAX_LEVEL) return null
            if (segPtsOff + sn.toLong() * LayerIndexBuilder.SEGPT_BYTES != fileEnd) return null
            if (pointsOff + n.toLong() * LayerIndexBuilder.POINT_BYTES != namesOff) return null
            // Every section must lie inside the file, in order, with Long arithmetic (Int offsets and counts from a damaged
            // header would wrap or point anywhere).
            val header = LayerIndexBuilder.HEADER.toLong()
            if (sn < 0 || pointsOff < header || namesLen < 0 || namesOff + namesLen > paletteOff.toLong() || paletteOff + 4L > dirOff) return null
            if (dirOff + levels.toLong() * 12 > segOff || segOff + segs.toLong() * LayerIndexBuilder.SEG_BYTES > segPtsOff || segPtsOff > fileEnd) return null
            for (lv in 0 until levels) {
                val base = b.getLong((dirOff + lv * 12L).toInt())
                val cells = b.getInt((dirOff + lv * 12L + 8).toInt())
                if (cells < 0 || base < header || base + cells.toLong() * LayerIndexBuilder.CLUSTER_BYTES > fileEnd) return null
            }
            // Palette
            var p = paletteOff
            val count = b.getInt(p); p += 4
            if (count < 0 || count.toLong() * 2 > dirOff - p) return null
            val palette = ArrayList<String>(count)
            repeat(count) {
                val l = b.getShort(p).toInt() and 0xffff
                p += 2
                if (p.toLong() + l > dirOff) return null
                palette += readUtf(b, p, l)
                p += l
            }
            return LayerIndex(
                b, sourceBytes, n, hidden, bounds, pointsOff.toInt(), namesOff.toInt(), namesLen.toInt(),
                levels, dirOff.toInt(), segs, segOff.toInt(), segPtsOff.toInt(), palette, null,
            )
        }
    }
}
