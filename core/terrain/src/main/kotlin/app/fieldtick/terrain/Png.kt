package app.fieldtick.terrain

import java.io.ByteArrayOutputStream
import java.util.zip.Inflater
import kotlin.math.abs

/**
 * Small PNG reader (8-bit RGB or RGBA, no interlace) for Terrarium terrain tiles; `javax.imageio` is not on Android.
 * Pixels come back as packed 0xRRGGBB ints, row-major.
 */
object Png {
    class Image(val width: Int, val height: Int, val rgb: IntArray)

    private val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private const val MAX_PIXELS = 1024 * 1024

    fun decode(b: ByteArray): Image? = try {
        read(b)
    } catch (_: Exception) {
        null
    }

    private fun be32(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)

    private fun read(b: ByteArray): Image? {
        if (b.size < 8 + 25 || !b.copyOfRange(0, 8).contentEquals(SIGNATURE)) return null
        var pos = 8
        var w = 0
        var h = 0
        var channels = 0
        val idat = ByteArrayOutputStream()
        while (pos + 8 <= b.size) {
            val len = be32(b, pos)
            val type = String(b, pos + 4, 4, Charsets.ISO_8859_1)
            val data = pos + 8
            if (len < 0 || data + len > b.size) return null
            when (type) {
                "IHDR" -> {
                    w = be32(b, data); h = be32(b, data + 4)
                    val depth = b[data + 8].toInt()
                    val color = b[data + 9].toInt()
                    val interlace = b[data + 12].toInt()
                    if (depth != 8 || interlace != 0) return null
                    channels = when (color) { 2 -> 3; 6 -> 4; else -> return null }
                }
                "IDAT" -> idat.write(b, data, len)
                "IEND" -> break
            }
            pos = data + len + 4
        }
        if (w < 1 || h < 1 || w.toLong() * h > MAX_PIXELS || channels == 0) return null
        val stride = w * channels
        val raw = ByteArray((stride + 1) * h)
        val inf = Inflater()
        inf.setInput(idat.toByteArray())
        var got = 0
        while (got < raw.size && !inf.finished()) {
            val k = inf.inflate(raw, got, raw.size - got)
            if (k == 0 && (inf.needsInput() || inf.needsDictionary())) break
            got += k
        }
        inf.end()
        if (got < raw.size) return null
        val cur = ByteArray(stride)
        var prev = ByteArray(stride)
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val f = raw[y * (stride + 1)].toInt()
            val o = y * (stride + 1) + 1
            for (x in 0 until stride) {
                val a = if (x >= channels) cur[x - channels].toInt() and 0xFF else 0
                val up = prev[x].toInt() and 0xFF
                val c = if (x >= channels) prev[x - channels].toInt() and 0xFF else 0
                val v = raw[o + x].toInt() and 0xFF
                cur[x] = when (f) {
                    0 -> v
                    1 -> v + a
                    2 -> v + up
                    3 -> v + (a + up) / 2
                    4 -> v + paeth(a, up, c)
                    else -> return null
                }.toByte()
            }
            for (x in 0 until w) {
                val i = x * channels
                out[y * w + x] = ((cur[i].toInt() and 0xFF) shl 16) or ((cur[i + 1].toInt() and 0xFF) shl 8) or (cur[i + 2].toInt() and 0xFF)
            }
            prev = cur.copyOf()
        }
        return Image(w, h, out)
    }

    private fun paeth(a: Int, b: Int, c: Int): Int {
        val p = a + b - c
        val pa = abs(p - a)
        val pb = abs(p - b)
        val pc = abs(p - c)
        return if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c
    }

    /** Terrarium: height in metres = (R * 256 + G + B / 256) - 32768. */
    fun terrarium(rgb: Int): Float = (((rgb shr 16) and 0xFF) * 256 + ((rgb shr 8) and 0xFF) + (rgb and 0xFF) / 256f - 32768f)
}
