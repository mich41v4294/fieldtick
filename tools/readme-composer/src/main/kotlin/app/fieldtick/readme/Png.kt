package app.fieldtick.readme

import java.awt.image.BufferedImage
import java.awt.image.IndexColorModel
import java.io.File
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.stream.FileImageOutputStream

/**
 * PNG output kept small without external tools: a 256-colour palette (median cut over RGBA,
 * nearest-colour mapping, no dithering; UI screenshots are mostly flat colour and anti-aliased
 * edges, which survive this well) written with maximum deflate compression.
 */
internal object Png {
    fun write(img: BufferedImage, file: File): File {
        val indexed = Quantizer.toIndexed(img, 256)
        val writer = ImageIO.getImageWritersByFormatName("png").next()
        val param = writer.defaultWriteParam
        if (param.canWriteCompressed()) {
            param.compressionMode = ImageWriteParam.MODE_EXPLICIT
            param.compressionQuality = 0f // 0 = best compression
        }
        file.delete()
        FileImageOutputStream(file).use { out ->
            writer.output = out
            writer.write(null, IIOImage(indexed, null, null), param)
        }
        writer.dispose()
        return file
    }
}

internal object Quantizer {
    private class Box(val colors: IntArray, val counts: IntArray, val from: Int, val to: Int) {
        val size get() = to - from
        fun weight(): Long { var s = 0L; for (i in from until to) s += counts[i]; return s }

        /** Channel (0=a,1=r,2=g,3=b) with the largest weighted spread, and the spread. */
        fun widest(): Pair<Int, Int> {
            var best = 0
            var bestRange = -1
            for (ch in 0..3) {
                var mn = 255
                var mx = 0
                for (i in from until to) {
                    val v = channel(colors[i], ch)
                    if (v < mn) mn = v
                    if (v > mx) mx = v
                }
                // Alpha differences matter less than colour differences except at the extremes.
                val range = (mx - mn) * (if (ch == 0) 3 else 4)
                if (range > bestRange) { bestRange = range; best = ch }
            }
            return best to bestRange
        }

        fun mean(): Int {
            var w = 0.0
            val s = DoubleArray(4)
            for (i in from until to) {
                val c = colors[i]
                val n = counts[i].toDouble()
                w += n
                for (ch in 0..3) s[ch] += channel(c, ch) * n
            }
            fun ch(k: Int) = (s[k] / w).let { Math.round(it).toInt().coerceIn(0, 255) }
            return (ch(0) shl 24) or (ch(1) shl 16) or (ch(2) shl 8) or ch(3)
        }
    }

    private fun channel(c: Int, ch: Int) = when (ch) {
        0 -> c ushr 24
        1 -> (c shr 16) and 0xFF
        2 -> (c shr 8) and 0xFF
        else -> c and 0xFF
    }

    fun toIndexed(img: BufferedImage, maxColors: Int): BufferedImage {
        val w = img.width
        val h = img.height
        val px = IntArray(w * h).also { img.getRGB(0, 0, w, h, it, 0, w) }
        for (i in px.indices) if ((px[i] ushr 24) == 0) px[i] = 0
        // Histogram (sorted, so the result does not depend on hash order).
        val sorted = px.copyOf().also { it.sort() }
        val uniq = ArrayList<Int>()
        val cnt = ArrayList<Int>()
        var i = 0
        while (i < sorted.size) {
            var j = i
            while (j < sorted.size && sorted[j] == sorted[i]) j++
            uniq += sorted[i]
            cnt += j - i
            i = j
        }
        val colors = uniq.toIntArray()
        val counts = cnt.toIntArray()

        val palette: IntArray = if (colors.size <= maxColors) colors else medianCut(colors, counts, maxColors)
        val lookup = HashMap<Int, Int>(colors.size * 2)
        val idx = ByteArray(w * h)
        for (p in px.indices) {
            val c = px[p]
            val k = lookup.getOrPut(c) { nearest(palette, c) }
            idx[p] = k.toByte()
        }
        val n = palette.size
        val a = ByteArray(n) { (palette[it] ushr 24).toByte() }
        val r = ByteArray(n) { (palette[it] shr 16).toByte() }
        val g = ByteArray(n) { (palette[it] shr 8).toByte() }
        val b = ByteArray(n) { palette[it].toByte() }
        val bits = when {
            n <= 2 -> 1
            n <= 4 -> 2
            n <= 16 -> 4
            else -> 8
        }
        val cm = IndexColorModel(bits, n, r, g, b, a)
        val out = BufferedImage(w, h, if (bits == 8) BufferedImage.TYPE_BYTE_INDEXED else BufferedImage.TYPE_BYTE_BINARY, cm)
        val raster = out.raster
        for (y in 0 until h) for (x in 0 until w) raster.setSample(x, y, 0, idx[y * w + x].toInt() and 0xFF)
        return out
    }

    private fun medianCut(colors: IntArray, counts: IntArray, maxColors: Int): IntArray {
        val boxes = ArrayList<Box>()
        boxes += Box(colors, counts, 0, colors.size)
        while (boxes.size < maxColors) {
            // Split the box with the largest spread × sqrt(weight).
            var bestIdx = -1
            var bestScore = -1.0
            for ((bi, box) in boxes.withIndex()) {
                if (box.size < 2) continue
                val (_, range) = box.widest()
                if (range == 0) continue
                val score = range * Math.sqrt(box.weight().toDouble())
                if (score > bestScore) { bestScore = score; bestIdx = bi }
            }
            if (bestIdx < 0) break
            val box = boxes.removeAt(bestIdx)
            val (ch, _) = box.widest()
            // Sort the slice by the channel (stable: ties by colour value) and cut at the weighted median.
            val order = (box.from until box.to).sortedWith(compareBy<Int>({ channel(colors[it], ch) }, { colors[it] }))
            val c2 = IntArray(order.size) { colors[order[it]] }
            val n2 = IntArray(order.size) { counts[order[it]] }
            c2.copyInto(colors, box.from)
            n2.copyInto(counts, box.from)
            val half = box.weight() / 2
            var acc = 0L
            var cut = box.from + 1
            for (k in box.from until box.to - 1) {
                acc += counts[k]
                if (acc >= half) { cut = k + 1; break }
                cut = k + 2
            }
            cut = cut.coerceIn(box.from + 1, box.to - 1)
            boxes += Box(colors, counts, box.from, cut)
            boxes += Box(colors, counts, cut, box.to)
        }
        return boxes.map { it.mean() }.distinct().toIntArray()
    }

    private fun nearest(palette: IntArray, c: Int): Int {
        var best = 0
        var bestD = Long.MAX_VALUE
        val a = c ushr 24
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        for (k in palette.indices) {
            val p = palette[k]
            val da = a - (p ushr 24)
            // Colour differences are weighted by opacity (they barely show on transparent pixels).
            val wgt = maxOf(a, p ushr 24) + 1
            val dr = r - ((p shr 16) and 0xFF)
            val dg = g - ((p shr 8) and 0xFF)
            val db = b - (p and 0xFF)
            val d = 3L * da * da * 256 + wgt.toLong() * (2L * dr * dr + 4L * dg * dg + db.toLong() * db)
            if (d < bestD) { bestD = d; best = k }
        }
        return best
    }
}
