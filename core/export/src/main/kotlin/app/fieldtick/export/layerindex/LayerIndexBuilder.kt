package app.fieldtick.export.layerindex

import app.fieldtick.export.ExportFormatException
import app.fieldtick.export.GpxAreas
import app.fieldtick.export.GpxReader
import app.fieldtick.export.PointRecord
import app.fieldtick.model.CustomMapPathKind
import app.fieldtick.model.CustomMapPoint
import app.fieldtick.model.CustomMapStyle
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream

/**
 * Builds the on-disk spatial index ([LayerIndex]) of one GPX layer in a single streaming pass over the file.
 *
 * Memory is bounded by the point count, not by the file: about 24 bytes per waypoint (E7 coordinates, name
 * offset, colour/type ids, sort key) and 8 + 4 bytes per path point live on the heap while building; each point's
 * details (see [PointRecord]) are parsed once and spooled to a temporary file, never held. For 1M waypoints that is ~25 MB.
 *
 * File layout (big endian, version [VERSION]):
 * ```
 * header (128 B) | points N x 20 B (morton, lat, lon, nameOff, colour) sorted by morton
 * | records blob | palette | cluster directory + per-level cells (16 B: key,count,lat,lon)
 * | segments (32 B) | segment points (12 B: lat, lon, Douglas-Peucker importance)
 * ```
 * A record (version 2 and later) is the parsed details of one waypoint, every string UTF-8 with an u16 byte length, name first
 * so a search reads only that: `name | type | text | u16 fields, (label, value)* | u16 links, (u8 flags, url, label)*`.
 * Version 1 kept the raw description clipped to 1200 bytes, which cut OsmAnd HTML in mid-tag; version 3 adds OsmAnd data
 * extensions to the fields and shows plain decimals without trailing zeros.
 */
object LayerIndexBuilder {
    const val VERSION = 3
    const val MAGIC = 0x46544C58 // "FTLX"
    internal const val HEADER = 128
    internal const val POINT_BYTES = 20
    internal const val CLUSTER_BYTES = 16
    internal const val SEG_BYTES = 32
    internal const val SEGPT_BYTES = 12
    internal const val MAX_LEVEL = 15

    /** Most bytes stored per waypoint record; fields and links beyond it are left out whole, never cut. */
    internal const val MAX_RECORD_BYTES = 24_000
    private const val MAX_STRING_BYTES = 8_000

    data class Stats(val points: Int, val segments: Int, val pathPoints: Int, val clusterLevels: Int, val fileBytes: Long, val areas: Int = 0)

    /** True when [file] is a readable index of the current version built from a source of [sourceBytes]. */
    fun isCurrent(file: File, sourceBytes: Long): Boolean {
        val idx = LayerIndex.open(file) ?: return false
        return (idx.sourceBytes == sourceBytes).also { idx.close() }
    }

    /**
     * Reads [source] (a GPX document of [sourceBytes] bytes) and writes the index to [target] (via `.part` + rename).
     * [progress] is called with 0..1, at most about 100 times. [checkCancelled] may throw to abort; the partial files
     * are removed.
     */
    fun build(
        source: InputStream,
        sourceBytes: Long,
        target: File,
        progress: (Float) -> Unit = {},
        checkCancelled: () -> Unit = {},
        maxBytes: Int = GpxReader.DEFAULT_MAX_BYTES,
        /** False skips closed-ring areas entirely (their `Area` marker waypoints stay as points): a smaller, faster index. */
        importAreas: Boolean = true,
    ): Stats {
        target.absoluteFile.parentFile?.mkdirs()
        val part = File(target.absoluteFile.parentFile, target.name + ".part")
        val namesFile = File(target.absoluteFile.parentFile, target.name + ".names")
        try {
            val sink = Collector(namesFile, importAreas)
            val counted = CountingStream(source, sourceBytes, progress, checkCancelled)
            val result = try {
                GpxReader.streamForMap(counted, sink, maxBytes)
            } finally {
                sink.closeNames()
            }
            val stats = write(sink, result.layer.pointGroups, result.layer.style, sourceBytes, namesFile, part, checkCancelled)
            progress(1f)
            if (target.exists() && !target.delete()) throw ExportFormatException("Cannot replace layer index")
            if (!part.renameTo(target)) throw ExportFormatException("Cannot store layer index")
            return stats
        } finally {
            part.delete()
            namesFile.delete()
        }
    }

    private class CountingStream(
        src: InputStream,
        private val total: Long,
        private val progress: (Float) -> Unit,
        private val check: () -> Unit,
    ) : FilterInputStream(src) {
        private var read = 0L
        private var lastStep = -1
        override fun read(): Int {
            val b = super.read()
            if (b >= 0) advance(1)
            return b
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) advance(n)
            return n
        }
        private fun advance(n: Int) {
            read += n
            check()
            if (total > 0) {
                val step = ((read.toDouble() / total) * 99).toInt().coerceIn(0, 99)
                if (step != lastStep) { lastStep = step; progress(step / 100f) }
            }
        }
    }

    private class Dict {
        val ids = HashMap<String, Int>()
        val list = ArrayList<String>().also { it += "" }
        fun id(s: String?): Int {
            if (s.isNullOrBlank()) return 0
            ids[s]?.let { return it }
            if (list.size >= 65_535) return 0
            list += s
            return (list.size - 1).also { ids[s] = it }
        }
    }

    private class Collector(namesFile: File, val importAreasFlag: Boolean) : GpxReader.PointSink {
        var markers = 0
        var segClosure = IntArray(64)
        var n = 0
        var lat = IntArray(1 shl 14)
        var lon = IntArray(1 shl 14)
        var nameOff = IntArray(1 shl 14)
        var colorId = ShortArray(1 shl 14)
        var typeId = ShortArray(1 shl 14)
        val colors = Dict()
        val types = Dict()
        private val namesOut = DataOutputStream(BufferedOutputStream(namesFile.outputStream(), 1 shl 16))
        var namesLen = 0L
        private var namesFull = false

        var sn = 0
        var slat = IntArray(1 shl 12)
        var slon = IntArray(1 shl 12)
        var segStart = IntArray(64)
        var segCount = IntArray(64)
        var segColor = IntArray(64)
        var segKind = IntArray(64)
        var segs = 0
        private var open = false
        private var curStart = 0
        private var curColor = 0
        private var curKind = 0
        private var curHidden = false

        override fun waypoint(point: CustomMapPoint) {
            if (point.style.hidden) return
            if (GpxAreas.isAreaMarker(point.type)) markers++
            if (n == lat.size) {
                val c = n + n / 2
                lat = lat.copyOf(c); lon = lon.copyOf(c); nameOff = nameOff.copyOf(c)
                colorId = colorId.copyOf(c); typeId = typeId.copyOf(c)
            }
            lat[n] = Geo.e7(point.lat)
            lon[n] = Geo.e7(point.lon)
            colorId[n] = colors.id(point.style.color).toShort()
            typeId[n] = types.id(point.type).toShort()
            nameOff[n] = writeRecord(
                PointRecord.of(point.name, point.description, point.comment, point.type, point.links, point.extensions),
            )
            n++
        }

        private val recordBytes = ByteArrayOutputStream(1024)
        private val record = DataOutputStream(recordBytes)

        private fun writeRecord(r: PointRecord): Int {
            if (r.isEmpty) return -1
            recordBytes.reset()
            str(r.name); str(r.type); str(r.text)
            // Counts are written after the items that fit, so build the item runs first.
            var budget = MAX_RECORD_BYTES - recordBytes.size() - 4
            val fields = ArrayList<Pair<ByteArray, ByteArray>>()
            for (f in r.fields) {
                val k = clip(f.label, MAX_STRING_BYTES); val v = clip(f.value, MAX_STRING_BYTES)
                val cost = 4 + k.size + v.size
                if (cost > budget) break
                budget -= cost; fields += k to v
            }
            val links = ArrayList<Triple<Boolean, ByteArray, ByteArray>>()
            for (l in r.links) {
                val u = clip(l.url, MAX_STRING_BYTES); val t = clip(l.label, MAX_STRING_BYTES)
                val cost = 5 + u.size + t.size
                if (cost > budget) break
                budget -= cost; links += Triple(l.image, u, t)
            }
            record.writeShort(fields.size)
            for ((k, v) in fields) { record.writeShort(k.size); record.write(k); record.writeShort(v.size); record.write(v) }
            record.writeShort(links.size)
            for ((img, u, t) in links) { record.writeByte(if (img) 1 else 0); record.writeShort(u.size); record.write(u); record.writeShort(t.size); record.write(t) }
            record.flush()
            val size = recordBytes.size()
            if (namesFull || namesLen + size > Int.MAX_VALUE / 2) { namesFull = true; return -1 }
            val off = namesLen.toInt()
            recordBytes.writeTo(namesOut)
            namesLen += size
            return off
        }

        private fun str(v: String) {
            val b = clip(v, MAX_STRING_BYTES)
            record.writeShort(b.size); record.write(b)
        }

        override fun beginSegment(kind: CustomMapPathKind, name: String, style: CustomMapStyle) {
            open = true
            curStart = sn
            curKind = if (kind == CustomMapPathKind.ROUTE) 1 else 0
            curColor = colors.id(style.color)
            curHidden = style.hidden
        }

        override fun pathPoint(lat: Double, lon: Double) {
            if (!open || curHidden) return
            if (sn == slat.size) { val c = sn + sn / 2; slat = slat.copyOf(c); slon = slon.copyOf(c) }
            slat[sn] = Geo.e7(lat)
            slon[sn] = Geo.e7(lon)
            sn++
        }

        override fun endSegment() {
            if (!open) return
            open = false
            val count = sn - curStart
            if (count < 2) { sn = curStart; return }
            if (segs == segStart.size) {
                val c = segs * 2
                segStart = segStart.copyOf(c); segCount = segCount.copyOf(c)
                segColor = segColor.copyOf(c); segKind = segKind.copyOf(c); segClosure = segClosure.copyOf(c)
            }
            segClosure[segs] = GpxAreas.closure(
                count, slat[curStart] / Geo.E7, slon[curStart] / Geo.E7, slat[sn - 1] / Geo.E7, slon[sn - 1] / Geo.E7,
            )
            segStart[segs] = curStart
            segCount[segs] = count
            segColor[segs] = curColor
            segKind[segs] = curKind
            segs++
        }

        fun closeNames() = namesOut.close()
    }

    private fun clip(text: String, maxBytes: Int): ByteArray {
        val b = text.toByteArray(Charsets.UTF_8)
        if (b.size <= maxBytes) return b
        var end = maxBytes
        // Never cut a UTF-8 sequence in half.
        while (end > 0 && (b[end].toInt() and 0xC0) == 0x80) end--
        return b.copyOf(end)
    }

    private fun write(
        c: Collector,
        groups: Map<String, CustomMapStyle>,
        layerStyle: CustomMapStyle,
        sourceBytes: Long,
        namesFile: File,
        part: File,
        checkCancelled: () -> Unit,
    ): Stats {
        val n = c.n
        val layerColor = c.colors.id(layerStyle.color)
        val typeColor = IntArray(c.types.list.size)
        val typeHidden = BooleanArray(c.types.list.size)
        for ((i, t) in c.types.list.withIndex()) {
            if (i == 0) continue
            val g = groups[t] ?: continue
            typeColor[i] = c.colors.id(g.color)
            typeHidden[i] = g.hidden
        }
        // Final colour per point, then sort keys (morton << 32 | index) of the kept points.
        val keys = LongArray(n)
        var kept = 0
        var minLat = Int.MAX_VALUE; var maxLat = Int.MIN_VALUE; var minLon = Int.MAX_VALUE; var maxLon = Int.MIN_VALUE
        for (i in 0 until n) {
            val t = c.typeId[i].toInt() and 0xffff
            if (typeHidden[t]) continue
            val own = c.colorId[i].toInt() and 0xffff
            val color = if (own != 0) own else if (typeColor[t] != 0) typeColor[t] else layerColor
            c.colorId[i] = color.toShort()
            val la = c.lat[i]; val lo = c.lon[i]
            keys[kept++] = (Geo.morton(la / Geo.E7, lo / Geo.E7).toLong() shl 32) or i.toLong()
            if (la < minLat) minLat = la
            if (la > maxLat) maxLat = la
            if (lo < minLon) minLon = lo
            if (lo > maxLon) maxLon = lo
        }
        java.util.Arrays.sort(keys, 0, kept)
        val total = kept
        checkCancelled()

        // Cluster levels: level L = Morton prefix of 2L bits (a Web-Mercator tile of zoom L). Stop once a level
        // barely aggregates anything (cells close to the point count): points are shown individually there.
        val levelCells = ArrayList<Int>()
        for (level in 1..MAX_LEVEL) {
            val shift = 30 - 2 * level
            var cells = 0
            var prev = -1
            for (r in 0 until total) {
                val p = (keys[r] ushr 32).toInt() ushr shift
                if (p != prev) { cells++; prev = p }
            }
            if (total > 0 && cells >= total * 0.6) break
            levelCells += cells
        }
        val levels = levelCells.size

        // Closed rings are areas (kind 2) - or dropped when areas are not wanted.
        val hasMarkers = c.markers > 0
        val order = ArrayList<Int>(c.segs)
        var areaCount = 0
        for (s in 0 until c.segs) {
            val area = (c.segKind[s] == 0 || c.segKind[s] == 1) && GpxAreas.isArea(c.segClosure[s], hasMarkers)
            if (area) { if (!c.importAreasFlag) continue; c.segKind[s] = 2; areaCount++ }
            order += s
        }
        // Path importances (Douglas-Peucker) and bounds.
        val imp = FloatArray(c.sn)
        val segBounds = IntArray(c.segs * 4)
        val keptSegs = order.size
        var keptPoints = 0
        for (s in order) keptPoints += c.segCount[s]
        for (s in order) {
            val from = c.segStart[s]; val to = from + c.segCount[s]
            Simplify.importance(c.slat, c.slon, from, to, imp)
            var a = Int.MAX_VALUE; var b = Int.MIN_VALUE; var d = Int.MAX_VALUE; var e = Int.MIN_VALUE
            for (i in from until to) {
                if (c.slat[i] < a) a = c.slat[i]
                if (c.slat[i] > b) b = c.slat[i]
                if (c.slon[i] < d) d = c.slon[i]
                if (c.slon[i] > e) e = c.slon[i]
            }
            segBounds[s * 4] = a; segBounds[s * 4 + 1] = d; segBounds[s * 4 + 2] = b; segBounds[s * 4 + 3] = e
            if (a < minLat) minLat = a
            if (b > maxLat) maxLat = b
            if (d < minLon) minLon = d
            if (e > maxLon) maxLon = e
            checkCancelled()
        }
        if (total == 0 && keptSegs == 0) { minLat = 0; maxLat = 0; minLon = 0; maxLon = 0 }

        val palette = c.colors.list
        val paletteUtf = palette.map { it.toByteArray(Charsets.UTF_8) }
        var paletteBytes = 4L
        for (b in paletteUtf) paletteBytes += 2 + b.size

        val pointsOff = HEADER.toLong()
        val namesOff = pointsOff + total.toLong() * POINT_BYTES
        val paletteOff = namesOff + c.namesLen
        val dirOff = paletteOff + paletteBytes
        var cursor = dirOff + levels * 12L
        val levelOff = LongArray(levels)
        for (l in 0 until levels) { levelOff[l] = cursor; cursor += levelCells[l].toLong() * CLUSTER_BYTES }
        val segOff = cursor
        val segPtsOff = segOff + keptSegs.toLong() * SEG_BYTES
        val fileEnd = segPtsOff + keptPoints.toLong() * SEGPT_BYTES
        if (fileEnd >= Int.MAX_VALUE) throw ExportFormatException("Layer index would exceed 2 GiB")

        DataOutputStream(BufferedOutputStream(part.outputStream(), 1 shl 17)).use { out ->
            out.writeInt(MAGIC); out.writeInt(VERSION); out.writeLong(sourceBytes)
            out.writeInt(total); out.writeInt(if (layerStyle.hidden) 1 else 0)
            out.writeInt(minLat); out.writeInt(minLon); out.writeInt(maxLat); out.writeInt(maxLon)
            out.writeLong(pointsOff); out.writeLong(namesOff); out.writeLong(c.namesLen)
            out.writeLong(paletteOff); out.writeLong(dirOff); out.writeInt(levels)
            out.writeInt(keptSegs); out.writeLong(segOff); out.writeLong(segPtsOff); out.writeInt(keptPoints)
            out.writeLong(fileEnd)
            while (out.size() < HEADER) out.write(0)
            for (r in 0 until total) {
                val i = (keys[r] and 0xffffffffL).toInt()
                out.writeInt((keys[r] ushr 32).toInt())
                out.writeInt(c.lat[i]); out.writeInt(c.lon[i]); out.writeInt(c.nameOff[i])
                out.writeInt(c.colorId[i].toInt() and 0xffff)
            }
            checkCancelled()
            namesFile.inputStream().use { it.copyTo(out, 1 shl 16) }
            out.writeInt(palette.size)
            for (b in paletteUtf) { out.writeShort(b.size); out.write(b) }
            for (l in 0 until levels) { out.writeLong(levelOff[l]); out.writeInt(levelCells[l]) }
            for (l in 0 until levels) writeLevel(out, c, keys, total, l + 1)
            var newStart = 0
            for (s in order) {
                out.writeInt(newStart); out.writeInt(c.segCount[s])
                newStart += c.segCount[s]
                out.writeInt(segBounds[s * 4]); out.writeInt(segBounds[s * 4 + 1])
                out.writeInt(segBounds[s * 4 + 2]); out.writeInt(segBounds[s * 4 + 3])
                out.writeInt(if (c.segColor[s] != 0) c.segColor[s] else layerColor); out.writeInt(c.segKind[s])
            }
            for (s in order) for (i in c.segStart[s] until c.segStart[s] + c.segCount[s]) {
                out.writeInt(c.slat[i]); out.writeInt(c.slon[i]); out.writeFloat(imp[i])
            }
        }
        return Stats(total, keptSegs, keptPoints, levels, fileEnd, areaCount)
    }

    private fun writeLevel(out: DataOutputStream, c: Collector, keys: LongArray, total: Int, level: Int) {
        val shift = 30 - 2 * level
        var r = 0
        while (r < total) {
            val prefix = (keys[r] ushr 32).toInt() ushr shift
            var sLat = 0.0; var sLon = 0.0; var cnt = 0
            while (r < total && ((keys[r] ushr 32).toInt() ushr shift) == prefix) {
                val i = (keys[r] and 0xffffffffL).toInt()
                sLat += c.lat[i]; sLon += c.lon[i]; cnt++; r++
            }
            out.writeInt(prefix); out.writeInt(cnt)
            out.writeInt(Math.round(sLat / cnt).toInt()); out.writeInt(Math.round(sLon / cnt).toInt())
        }
    }
}
