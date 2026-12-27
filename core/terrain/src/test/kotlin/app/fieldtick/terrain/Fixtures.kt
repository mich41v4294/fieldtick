package app.fieldtick.terrain

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.GZIPInputStream

/** Tiny hand-built files in the formats the decoders read. */
object Fixtures {
    fun resource(name: String): ByteArray = Fixtures::class.java.classLoader.getResourceAsStream(name)!!.use { it.readBytes() }

    fun gunzipResource(name: String): ByteArray = GZIPInputStream(resource(name).inputStream()).use { it.readBytes() }

    fun deflate(raw: ByteArray, nowrap: Boolean = false): ByteArray {
        val d = Deflater(9, nowrap)
        d.setInput(raw); d.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        d.end()
        return out.toByteArray()
    }

    /**
     * A single-band TIFF. [kind] f32 / i16 / u8; [tile] > 0 writes tiles of that size (padded), else one strip per
     * [rowsPerStrip] rows; [deflate] compresses each block; geo adds ModelPixelScale and ModelTiepoint.
     */
    fun tiff(
        w: Int, h: Int, z: FloatArray, kind: String = "f32", bigEndian: Boolean = false, tile: Int = 0,
        rowsPerStrip: Int = 0, deflate: Boolean = false, geo: DoubleArray? = null, predictor: Int = 1,
    ): ByteArray {
        val order = if (bigEndian) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN
        val bps = when (kind) { "f32" -> 4; "i16" -> 2; else -> 1 }
        fun encode(vals: FloatArray): ByteArray {
            val bb = ByteBuffer.allocate(vals.size * bps).order(order)
            for (v in vals) when (kind) { "f32" -> bb.putFloat(v); "i16" -> bb.putShort(v.toInt().toShort()); else -> bb.put(v.toInt().toByte()) }
            return bb.array()
        }
        val blocks = ArrayList<ByteArray>()
        if (tile > 0) {
            val across = (w + tile - 1) / tile
            val down = (h + tile - 1) / tile
            for (ty in 0 until down) for (tx in 0 until across) {
                val v = FloatArray(tile * tile)
                for (y in 0 until tile) for (x in 0 until tile) {
                    val xx = tx * tile + x; val yy = ty * tile + y
                    v[y * tile + x] = if (xx < w && yy < h) z[yy * w + xx] else 0f
                }
                blocks += encode(v)
            }
        } else {
            val rps = if (rowsPerStrip > 0) rowsPerStrip else h
            var y = 0
            while (y < h) {
                val rows = minOf(rps, h - y)
                blocks += encode(z.copyOfRange(y * w, (y + rows) * w))
                y += rows
            }
        }
        val data = blocks.map { if (deflate) deflate(it) else it }
        class E(val tag: Int, val type: Int, val count: Int, val value: ByteArray)
        fun s(v: Int) = ByteBuffer.allocate(4).order(order).putShort(v.toShort()).array()
        fun l(v: Int) = ByteBuffer.allocate(4).order(order).putInt(v).array()
        val entries = ArrayList<E>()
        entries += E(256, 3, 1, s(w)); entries += E(257, 3, 1, s(h))
        entries += E(258, 3, 1, s(bps * 8))
        entries += E(259, 3, 1, s(if (deflate) 8 else 1))
        entries += E(262, 3, 1, s(1)); entries += E(277, 3, 1, s(1))
        if (predictor != 1) entries += E(317, 3, 1, s(predictor))
        entries += E(339, 3, 1, s(if (kind == "f32") 3 else if (kind == "i16") 2 else 1))
        val headerSize = 8
        // Layout: header, IFD, extra arrays, block data.
        val nEntries = entries.size + (if (tile > 0) 4 else 3) + (if (geo != null) 2 else 0)
        val ifdSize = 2 + nEntries * 12 + 4
        var extra = headerSize + ifdSize
        val extraBytes = ByteArrayOutputStream()
        fun reserve(b: ByteArray): Int { val o = extra + extraBytes.size(); extraBytes.write(b); return o }
        val offsets = IntArray(data.size)
        val counts = IntArray(data.size) { data[it].size }
        val dataStart = headerSize + ifdSize + (data.size * 8 + (if (geo != null) 24 + 48 else 0)) // upper bound; fixed below
        // Compute extra arrays first to know where the data begins.
        val offBytes = ByteBuffer.allocate(data.size * 4).order(order)
        val cntBytes = ByteBuffer.allocate(data.size * 4).order(order)
        var pos = dataStart
        for (i in data.indices) { offsets[i] = pos; pos += data[i].size; offBytes.putInt(offsets[i]); cntBytes.putInt(counts[i]) }
        val offArr = if (data.size == 1) l(offsets[0]) else null
        val cntArr = if (data.size == 1) l(counts[0]) else null
        val offPtr = if (offArr == null) reserve(offBytes.array()) else 0
        val cntPtr = if (cntArr == null) reserve(cntBytes.array()) else 0
        var scalePtr = 0; var tiePtr = 0
        if (geo != null) {
            val sc = ByteBuffer.allocate(24).order(order).putDouble(geo[0]).putDouble(geo[1]).putDouble(0.0).array()
            val ti = ByteBuffer.allocate(48).order(order).putDouble(0.0).putDouble(0.0).putDouble(0.0).putDouble(geo[2]).putDouble(geo[3]).putDouble(0.0).array()
            scalePtr = reserve(sc); tiePtr = reserve(ti)
        }
        if (tile > 0) {
            entries += E(322, 3, 1, s(tile)); entries += E(323, 3, 1, s(tile))
            entries += E(324, 4, data.size, offArr ?: l(offPtr)); entries += E(325, 4, data.size, cntArr ?: l(cntPtr))
        } else {
            entries += E(273, 4, data.size, offArr ?: l(offPtr)); entries += E(278, 3, 1, s(if (rowsPerStrip > 0) rowsPerStrip else h))
            entries += E(279, 4, data.size, cntArr ?: l(cntPtr))
        }
        if (geo != null) { entries += E(33550, 12, 3, l(scalePtr)); entries += E(33922, 12, 6, l(tiePtr)) }
        entries.sortBy { it.tag }
        val out = ByteBuffer.allocate(dataStart + data.sumOf { it.size } + 64).order(order)
        out.put(if (bigEndian) byteArrayOf('M'.code.toByte(), 'M'.code.toByte()) else byteArrayOf('I'.code.toByte(), 'I'.code.toByte()))
        out.putShort(42); out.putInt(8)
        out.putShort(entries.size.toShort())
        for (e in entries) { out.putShort(e.tag.toShort()); out.putShort(e.type.toShort()); out.putInt(e.count); out.put(e.value) }
        out.putInt(0)
        out.put(extraBytes.toByteArray())
        while (out.position() < dataStart) out.put(0)
        for (d in data) out.put(d)
        return out.array().copyOf(out.position())
    }

    /** An 8-bit RGB PNG; [filter] 0..4 applied to every row (to exercise the unfilter code). */
    fun png(w: Int, h: Int, rgb: IntArray, filter: Int = 0, channels: Int = 3): ByteArray {
        val stride = w * channels
        val raw = ByteArrayOutputStream()
        var prev = ByteArray(stride)
        for (y in 0 until h) {
            val cur = ByteArray(stride)
            for (x in 0 until w) {
                val p = rgb[y * w + x]
                cur[x * channels] = (p shr 16).toByte(); cur[x * channels + 1] = (p shr 8).toByte(); cur[x * channels + 2] = p.toByte()
                if (channels == 4) cur[x * channels + 3] = 0xFF.toByte()
            }
            raw.write(filter)
            for (x in 0 until stride) {
                val a = if (x >= channels) cur[x - channels].toInt() and 0xFF else 0
                val b = prev[x].toInt() and 0xFF
                val c = if (x >= channels) prev[x - channels].toInt() and 0xFF else 0
                val pred = when (filter) {
                    0 -> 0; 1 -> a; 2 -> b; 3 -> (a + b) / 2
                    else -> { val p0 = a + b - c; val pa = Math.abs(p0 - a); val pb = Math.abs(p0 - b); val pc = Math.abs(p0 - c); if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c }
                }
                raw.write(((cur[x].toInt() and 0xFF) - pred) and 0xFF)
            }
            prev = cur
        }
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        fun chunk(type: String, body: ByteArray) {
            out.write(ByteBuffer.allocate(4).putInt(body.size).array())
            val tb = type.toByteArray(Charsets.ISO_8859_1)
            out.write(tb); out.write(body)
            val crc = CRC32(); crc.update(tb); crc.update(body)
            out.write(ByteBuffer.allocate(4).putInt(crc.value.toInt()).array())
        }
        chunk("IHDR", ByteBuffer.allocate(13).putInt(w).putInt(h).put(8).put(if (channels == 4) 6 else 2).put(0).put(0).put(0).array())
        chunk("IDAT", deflate(raw.toByteArray()))
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    /** Terrarium colour of a height in metres. */
    fun terrarium(m: Double): Int {
        val v = ((m + 32768.0) * 256.0).toInt()
        return ((v shr 16) and 0xFF shl 16) or ((v shr 8) and 0xFF shl 8) or (v and 0xFF)
    }
}
