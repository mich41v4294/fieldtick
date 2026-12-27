package app.fieldtick.terrain

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Inflater

/**
 * Minimal single-band GeoTIFF reader for what the elevation services return: little- or big-endian, strips or tiles,
 * uncompressed or deflate (no predictor), 32-bit float, 16-bit and 8-bit integer samples. Anything else (LZW, JPEG, several
 * bands, BigTIFF) returns null so the caller moves on to the next source. The georeference (ModelPixelScale and
 * ModelTiepoint) is read when present.
 */
object Tiff {
    private const val MAX_PIXELS = 2200L * 2200L

    fun decode(bytes: ByteArray): GeoRaster? = try {
        read(bytes)
    } catch (_: Exception) {
        null
    }

    private class Entry(val tag: Int, val type: Int, val count: Long, val valueOffset: Int, val inline: Boolean)

    private fun read(b: ByteArray): GeoRaster? {
        if (b.size < 16) return null
        val order = when {
            b[0] == 'I'.code.toByte() && b[1] == 'I'.code.toByte() -> ByteOrder.LITTLE_ENDIAN
            b[0] == 'M'.code.toByte() && b[1] == 'M'.code.toByte() -> ByteOrder.BIG_ENDIAN
            else -> return null
        }
        val bb = ByteBuffer.wrap(b).order(order)
        if (bb.getShort(2).toInt() != 42) return null
        val ifd = bb.getInt(4)
        if (ifd < 8 || ifd + 2 > b.size) return null
        val n = bb.getShort(ifd).toInt() and 0xFFFF
        val entries = HashMap<Int, Entry>()
        for (i in 0 until n) {
            val o = ifd + 2 + i * 12
            if (o + 12 > b.size) return null
            val tag = bb.getShort(o).toInt() and 0xFFFF
            val type = bb.getShort(o + 2).toInt() and 0xFFFF
            val count = bb.getInt(o + 4).toLong() and 0xFFFFFFFFL
            val size = typeSize(type) * count
            entries[tag] = if (size <= 4) Entry(tag, type, count, o + 8, true) else Entry(tag, type, count, bb.getInt(o + 8), false)
        }
        fun longs(tag: Int): LongArray? {
            val e = entries[tag] ?: return null
            if (e.count > 1_000_000) return null
            return LongArray(e.count.toInt()) { i ->
                val p = e.valueOffset + i * typeSize(e.type)
                when (e.type) {
                    3 -> (bb.getShort(p).toInt() and 0xFFFF).toLong()
                    4 -> bb.getInt(p).toLong() and 0xFFFFFFFFL
                    else -> throw IllegalStateException("bad int type")
                }
            }
        }
        fun doubles(tag: Int): DoubleArray? {
            val e = entries[tag] ?: return null
            if (e.type != 12 || e.count > 64) return null
            return DoubleArray(e.count.toInt()) { bb.getDouble(e.valueOffset + it * 8) }
        }
        val w = longs(256)?.firstOrNull()?.toInt() ?: return null
        val h = longs(257)?.firstOrNull()?.toInt() ?: return null
        if (w < 1 || h < 1 || w.toLong() * h > MAX_PIXELS) return null
        val bits = longs(258)?.firstOrNull()?.toInt() ?: return null
        val compression = longs(259)?.firstOrNull()?.toInt() ?: 1
        val samplesPerPixel = longs(277)?.firstOrNull()?.toInt() ?: 1
        val sampleFormat = longs(339)?.firstOrNull()?.toInt() ?: 1
        val planar = longs(284)?.firstOrNull()?.toInt() ?: 1
        val predictor = longs(317)?.firstOrNull()?.toInt() ?: 1
        if (samplesPerPixel != 1 || planar != 1 || predictor != 1) return null
        if (compression != 1 && compression != 8 && compression != 32946) return null
        val bytesPerSample = when {
            bits == 32 && sampleFormat == 3 -> 4
            bits == 16 && (sampleFormat == 1 || sampleFormat == 2) -> 2
            bits == 8 && (sampleFormat == 1 || sampleFormat == 2) -> 1
            else -> return null
        }
        val z = FloatArray(w * h) { Float.NaN }

        fun sample(buf: ByteBuffer, idx: Int): Float = when (bytesPerSample) {
            4 -> buf.getFloat(idx * 4)
            2 -> if (sampleFormat == 2) buf.getShort(idx * 2).toFloat().let { if (it == -32768f) Float.NaN else it } else (buf.getShort(idx * 2).toInt() and 0xFFFF).toFloat()
            else -> if (sampleFormat == 2) buf.get(idx).toFloat() else (buf.get(idx).toInt() and 0xFF).toFloat()
        }

        fun block(offset: Long, count: Long, expected: Int): ByteBuffer? {
            if (offset < 0 || offset + count > b.size || count < 0) return null
            val raw = b.copyOfRange(offset.toInt(), (offset + count).toInt())
            val data = if (compression == 1) raw else {
                val inf = Inflater()
                inf.setInput(raw)
                val out = ByteArray(expected)
                var got = 0
                while (got < expected && !inf.finished()) {
                    val k = inf.inflate(out, got, expected - got)
                    if (k == 0 && (inf.needsInput() || inf.needsDictionary())) break
                    got += k
                }
                inf.end()
                out
            }
            return ByteBuffer.wrap(data).order(order)
        }

        val tw = longs(322)?.firstOrNull()?.toInt()
        val th = longs(323)?.firstOrNull()?.toInt()
        if (tw != null && th != null) {
            val offs = longs(324) ?: return null
            val cnts = longs(325) ?: return null
            val across = (w + tw - 1) / tw
            val down = (h + th - 1) / th
            if (offs.size < across * down || cnts.size < across * down) return null
            for (ty in 0 until down) for (tx in 0 until across) {
                val k = ty * across + tx
                val buf = block(offs[k], cnts[k], tw * th * bytesPerSample) ?: return null
                if (buf.limit() < tw * th * bytesPerSample && compression == 1) return null
                for (y in 0 until th) {
                    val yy = ty * th + y
                    if (yy >= h) break
                    for (x in 0 until tw) {
                        val xx = tx * tw + x
                        if (xx >= w) break
                        z[yy * w + xx] = GeoRaster.clean(sample(buf, y * tw + x))
                    }
                }
            }
        } else {
            val rps = (longs(278)?.firstOrNull()?.toInt() ?: h).coerceAtLeast(1)
            val offs = longs(273) ?: return null
            val cnts = longs(279) ?: return null
            val strips = (h + rps - 1) / rps
            if (offs.size < strips) return null
            for (s in 0 until strips) {
                val rows = minOf(rps, h - s * rps)
                val buf = block(offs[s], cnts.getOrElse(s) { rows.toLong() * w * bytesPerSample }, rows * w * bytesPerSample) ?: return null
                if (buf.limit() < rows * w * bytesPerSample) return null
                for (y in 0 until rows) for (x in 0 until w) z[(s * rps + y) * w + x] = GeoRaster.clean(sample(buf, y * w + x))
            }
        }
        val scale = doubles(33550)
        val tie = doubles(33922)
        return if (scale != null && scale.size >= 2 && tie != null && tie.size >= 6) {
            GeoRaster(w, h, z, tie[3] - tie[0] * scale[0], tie[4] + tie[1] * scale[1], scale[0], scale[1])
        } else GeoRaster(w, h, z)
    }

    private fun typeSize(type: Int): Int = when (type) {
        1, 2, 6, 7 -> 1
        3, 8 -> 2
        4, 9, 11 -> 4
        5, 10, 12 -> 8
        else -> 1
    }
}

/** Raw 32-bit float little-endian raster with no header (IGN `image/x-bil;bits=32`), row 0 north. */
object Bil32 {
    fun decode(bytes: ByteArray, width: Int, height: Int): GeoRaster? {
        if (width < 1 || height < 1 || bytes.size != width * height * 4) return null
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return GeoRaster(width, height, FloatArray(width * height) { GeoRaster.clean(bb.getFloat(it * 4)) })
    }
}
