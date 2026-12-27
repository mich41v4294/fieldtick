package app.fieldtick.brother

/**
 * A 1-bit image, one bit per dot, rows packed MSB first (the bit order of Brother's raster lines). `true` = black dot.
 * The same object feeds the on-screen preview and the encoder, so what the user sees is exactly what is sent.
 */
class BitImage private constructor(val width: Int, val height: Int, private val bits: ByteArray) {
    val stride: Int get() = (width + 7) / 8

    operator fun get(x: Int, y: Int): Boolean {
        if (x !in 0 until width || y !in 0 until height) return false
        return (bits[y * stride + (x shr 3)].toInt() shr (7 - (x and 7))) and 1 == 1
    }

    operator fun set(x: Int, y: Int, black: Boolean) {
        require(x in 0 until width && y in 0 until height) { "($x,$y) outside ${width}x$height" }
        val i = y * stride + (x shr 3)
        val mask = 1 shl (7 - (x and 7))
        bits[i] = (if (black) bits[i].toInt() or mask else bits[i].toInt() and mask.inv()).toByte()
    }

    fun isRowBlank(y: Int): Boolean {
        val s = y * stride
        for (i in s until s + stride) if (bits[i].toInt() != 0) return false
        return true
    }

    val isBlank: Boolean get() = (0 until height).all { isRowBlank(it) }

    fun blackCount(): Int {
        var n = 0
        for (b in bits) n += Integer.bitCount(b.toInt() and 0xFF)
        return n
    }

    /** Bounding box of the black dots as (left, top, right, bottom) inclusive, or null for a blank image. */
    fun inkBounds(): IntArray? {
        var l = width; var t = height; var r = -1; var b = -1
        for (y in 0 until height) for (x in 0 until width) if (get(x, y)) {
            if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y
        }
        return if (r < 0) null else intArrayOf(l, t, r, b)
    }

    fun copy(): BitImage = BitImage(width, height, bits.copyOf())

    /** Rotates by 90 degrees clockwise (width and height swap). */
    fun rotate90Clockwise(): BitImage {
        val out = blank(height, width)
        for (y in 0 until height) for (x in 0 until width) if (get(x, y)) out[height - 1 - y, x] = true
        return out
    }

    fun rotate180(): BitImage {
        val out = blank(width, height)
        for (y in 0 until height) for (x in 0 until width) if (get(x, y)) out[width - 1 - x, height - 1 - y] = true
        return out
    }

    fun flipHorizontal(): BitImage {
        val out = blank(width, height)
        for (y in 0 until height) for (x in 0 until width) if (get(x, y)) out[width - 1 - x, y] = true
        return out
    }

    /** Copy with [extraBottom] white rows added at the bottom (feed direction end). */
    fun padBottom(newHeight: Int): BitImage {
        require(newHeight >= height)
        val out = blank(width, newHeight)
        System.arraycopy(bits, 0, out.bits, 0, bits.size)
        return out
    }

    /** One text row per image row, `#` = black, anything else white. Handy in tests and logs. */
    fun toAscii(): String = (0 until height).joinToString("\n") { y -> (0 until width).joinToString("") { x -> if (get(x, y)) "#" else "." } }

    override fun equals(other: Any?) = other is BitImage && other.width == width && other.height == height && other.bits.contentEquals(bits)
    override fun hashCode() = 31 * (31 * width + height) + bits.contentHashCode()

    companion object {
        fun blank(width: Int, height: Int): BitImage {
            require(width >= 0 && height >= 0)
            return BitImage(width, height, ByteArray((width + 7) / 8 * height))
        }

        /** Builds an image from text rows (`#` = black); every row must have the same length. */
        fun fromAscii(vararg rows: String): BitImage {
            val h = rows.size
            val w = rows.firstOrNull()?.length ?: 0
            require(rows.all { it.length == w }) { "ragged rows" }
            val img = blank(w, h)
            rows.forEachIndexed { y, r -> r.forEachIndexed { x, c -> if (c == '#') img[x, y] = true } }
            return img
        }

        /** Thresholds an ARGB pixel array (luminance below [threshold] = black; fully transparent counts as white). */
        fun fromArgb(pixels: IntArray, width: Int, height: Int, threshold: Int = 160): BitImage {
            require(pixels.size >= width * height)
            val img = blank(width, height)
            for (y in 0 until height) for (x in 0 until width) {
                val p = pixels[y * width + x]
                val a = p ushr 24
                if (a == 0) continue
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                // Composite over white, then Rec. 601 luma.
                val rr = (r * a + 255 * (255 - a)) / 255
                val gg = (g * a + 255 * (255 - a)) / 255
                val bb = (b * a + 255 * (255 - a)) / 255
                val luma = (299 * rr + 587 * gg + 114 * bb) / 1000
                if (luma < threshold) img[x, y] = true
            }
            return img
        }
    }
}
