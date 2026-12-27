package app.fieldtick.capture

/** Lower-case hex without separators. */
fun ByteArray.toHex(): String {
    val digits = "0123456789abcdef"
    val out = StringBuilder(size * 2)
    for (b in this) {
        val v = b.toInt() and 0xFF
        out.append(digits[v ushr 4]).append(digits[v and 0xF])
    }
    return out.toString()
}

/** Parses hex with optional spaces, colons, dashes or a `0x` prefix; null when malformed. */
fun String.hexToBytesOrNull(): ByteArray? {
    val clean = replace(" ", "").replace(":", "").replace("-", "").removePrefix("0x")
    if (clean.length % 2 != 0) return null
    val out = ByteArray(clean.length / 2)
    for (i in out.indices) {
        val hi = Character.digit(clean[i * 2], 16)
        val lo = Character.digit(clean[i * 2 + 1], 16)
        if (hi < 0 || lo < 0) return null
        out[i] = ((hi shl 4) or lo).toByte()
    }
    return out
}
