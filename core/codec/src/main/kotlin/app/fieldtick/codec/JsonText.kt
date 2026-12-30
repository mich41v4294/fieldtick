package app.fieldtick.codec

/** The one JSON string escaper (RFC 8259), shared by every hand-written JSON writer. */
object JsonText {
    /** [s] as a quoted JSON string. Control characters, U+2028 and U+2029 become `\\uXXXX` (lower case); `\\b \\f \\n \\r \\t` stay short. */
    fun quote(s: String): String = buildString(s.length + 2) { appendQuoted(s) }

    /** Appends [s] as a quoted JSON string to this builder. */
    fun StringBuilder.appendQuoted(s: String): StringBuilder {
        append('"')
        for (c in s) {
            when {
                c == '"' -> append("\\\"")
                c == '\\' -> append("\\\\")
                c == '\n' -> append("\\n")
                c == '\r' -> append("\\r")
                c == '\t' -> append("\\t")
                c == '\b' -> append("\\b")
                c == '\u000C' -> append("\\f")
                c < ' ' || c == '\u2028' || c == '\u2029' -> {
                    append("\\u")
                    val v = c.code
                    for (shift in intArrayOf(12, 8, 4, 0)) append(Hex.DIGITS_LOWER[(v shr shift) and 0xF])
                }
                else -> append(c)
            }
        }
        return append('"')
    }
}
