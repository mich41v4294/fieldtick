package app.fieldtick.export


/**
 * A tiny, strict-enough JSON reader (RFC 8259) for importing third-party files without a library.
 * Objects become `Map<String, Any?>` (insertion-ordered), arrays `List<Any?>`, numbers `Double`,
 * plus `String`, `Boolean` and `null`.
 */
internal class JsonReader private constructor(private val s: String) {
    private var i = 0

    companion object {
        /** Parses a complete JSON document. Throws [ExportFormatException] on malformed input. */
        fun parse(text: String): Any? {
            val r = JsonReader(text.removePrefix("\uFEFF"))
            r.ws()
            val v = r.value(0)
            r.ws()
            if (r.i != r.s.length) r.fail("Trailing characters")
            return v
        }

        private const val MAX_DEPTH = 64
    }

    private fun fail(msg: String): Nothing = throw ExportFormatException("JSON: $msg at offset $i")

    private fun ws() {
        while (i < s.length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\n' || s[i] == '\r')) i++
    }

    private fun value(depth: Int): Any? {
        if (depth > MAX_DEPTH) fail("Nesting too deep")
        if (i >= s.length) fail("Unexpected end")
        return when (val c = s[i]) {
            '{' -> obj(depth)
            '[' -> arr(depth)
            '"' -> str()
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", null)
            else -> if (c == '-' || c in '0'..'9') num() else fail("Unexpected '$c'")
        }
    }

    private fun literal(word: String, v: Any?): Any? {
        if (!s.startsWith(word, i)) fail("Expected $word")
        i += word.length
        return v
    }

    private fun obj(depth: Int): Map<String, Any?> {
        i++ // {
        val m = LinkedHashMap<String, Any?>()
        ws()
        if (i < s.length && s[i] == '}') { i++; return m }
        while (true) {
            ws()
            if (i >= s.length || s[i] != '"') fail("Expected key")
            val k = str()
            ws()
            if (i >= s.length || s[i] != ':') fail("Expected ':'")
            i++
            ws()
            m[k] = value(depth + 1)
            ws()
            if (i >= s.length) fail("Unterminated object")
            when (s[i]) {
                ',' -> i++
                '}' -> { i++; return m }
                else -> fail("Expected ',' or '}'")
            }
        }
    }

    private fun arr(depth: Int): List<Any?> {
        i++ // [
        val l = ArrayList<Any?>()
        ws()
        if (i < s.length && s[i] == ']') { i++; return l }
        while (true) {
            ws()
            l.add(value(depth + 1))
            ws()
            if (i >= s.length) fail("Unterminated array")
            when (s[i]) {
                ',' -> i++
                ']' -> { i++; return l }
                else -> fail("Expected ',' or ']'")
            }
        }
    }

    private fun str(): String {
        i++ // opening quote
        val sb = StringBuilder()
        while (true) {
            if (i >= s.length) fail("Unterminated string")
            val c = s[i++]
            when {
                c == '"' -> return sb.toString()
                c == '\\' -> {
                    if (i >= s.length) fail("Bad escape")
                    when (val e = s[i++]) {
                        '"' -> sb.append('"'); '\\' -> sb.append('\\'); '/' -> sb.append('/')
                        'b' -> sb.append('\b'); 'f' -> sb.append('\u000C'); 'n' -> sb.append('\n')
                        'r' -> sb.append('\r'); 't' -> sb.append('\t')
                        'u' -> {
                            if (i + 4 > s.length) fail("Bad \\u escape")
                            val hex = s.substring(i, i + 4)
                            sb.append(hex.toIntOrNull(16)?.toChar() ?: fail("Bad \\u escape"))
                            i += 4
                        }
                        else -> fail("Bad escape '\\$e'")
                    }
                }
                c < ' ' -> fail("Control character in string")
                else -> sb.append(c)
            }
        }
    }

    private fun num(): Double {
        val start = i
        if (s[i] == '-') i++
        while (i < s.length && (s[i].isDigit() || s[i] == '.' || s[i] == 'e' || s[i] == 'E' || s[i] == '+' || s[i] == '-')) i++
        return s.substring(start, i).toDoubleOrNull() ?: fail("Bad number '${s.substring(start, i)}'")
    }
}

/** Thrown when an imported file is not in the expected format. */
class ExportFormatException(message: String, cause: Throwable? = null) : java.io.IOException(message, cause)
