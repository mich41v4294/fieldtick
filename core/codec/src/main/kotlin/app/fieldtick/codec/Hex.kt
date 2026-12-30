package app.fieldtick.codec

/** Hexadecimal encoding and decoding of byte arrays. */
object Hex {
    internal const val DIGITS_LOWER = "0123456789abcdef"
    private const val DIGITS_UPPER = "0123456789ABCDEF"

    /** [b] as hex digits: lower case and no separator by default; [separator] goes between bytes. */
    fun encode(b: ByteArray, separator: String = "", upper: Boolean = false): String {
        val digits = if (upper) DIGITS_UPPER else DIGITS_LOWER
        val out = StringBuilder(b.size * (2 + separator.length))
        for ((i, x) in b.withIndex()) {
            if (i > 0) out.append(separator)
            val v = x.toInt() and 0xFF
            out.append(digits[v ushr 4]).append(digits[v and 0xF])
        }
        return out.toString()
    }

    /** Strict decoder: an even number of hex digits and nothing else. @throws IllegalArgumentException otherwise. */
    fun decode(s: String): ByteArray = decodeOrNull(s, lenient = false) ?: throw IllegalArgumentException("bad hex")

    /**
     * Decoder that returns null when malformed. With [lenient] (the default) spaces, colons, dashes and a leading `0x` are
     * ignored, which is how detector captures and datasheets write byte strings.
     */
    fun decodeOrNull(s: String, lenient: Boolean = true): ByteArray? {
        val clean = if (lenient) s.replace(" ", "").replace(":", "").replace("-", "").removePrefix("0x") else s
        if (clean.length % 2 != 0) return null
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            val hi = digit(clean[i * 2])
            val lo = digit(clean[i * 2 + 1])
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    /** ASCII hex digit value, or -1. (`Character.digit` also accepts Unicode digits, which network input must not use.) */
    private fun digit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }
}

/** Lower-case hex without separators. */
fun ByteArray.toHex(): String = Hex.encode(this)

/** Parses hex with optional spaces, colons, dashes or a `0x` prefix; null when malformed. */
fun String.hexToBytesOrNull(): ByteArray? = Hex.decodeOrNull(this)

/** Strict hex with whitespace ignored (test vectors written as spaced groups). @throws IllegalArgumentException when malformed. */
fun String.hexToBytes(): ByteArray = Hex.decode(filterNot { it.isWhitespace() })
