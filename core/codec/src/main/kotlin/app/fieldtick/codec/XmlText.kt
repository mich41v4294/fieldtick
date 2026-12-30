package app.fieldtick.codec

/** XML 1.0 text escaping: invalid characters are dropped, the markup characters become references. */
object XmlText {
    /** True if [cp] is a character allowed by the XML 1.0 `Char` production. */
    fun isValidCodePoint(cp: Int): Boolean =
        cp == 0x9 || cp == 0xA || cp == 0xD ||
            cp in 0x20..0xD7FF || cp in 0xE000..0xFFFD || cp in 0x10000..0x10FFFF

    /** Removes characters that may not appear in an XML 1.0 document (including lone surrogates). */
    fun stripInvalid(s: String): String {
        var i = 0
        var clean = true
        while (i < s.length) {
            val cp = s.codePointAt(i)
            // An unpaired surrogate comes back from codePointAt as itself (D800..DFFF), which is invalid.
            if (!isValidCodePoint(cp)) {
                clean = false
                break
            }
            i += Character.charCount(cp)
        }
        if (clean) return s
        val sb = StringBuilder(s.length)
        i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (isValidCodePoint(cp)) sb.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        return sb.toString()
    }

    /** Escapes character data. `>` is escaped too so `]]>` can never appear in text. */
    fun escapeText(s: String): String {
        val v = stripInvalid(s)
        val sb = StringBuilder(v.length + 16)
        for (c in v) when (c) {
            '&' -> sb.append("&amp;")
            '<' -> sb.append("&lt;")
            '>' -> sb.append("&gt;")
            '\r' -> sb.append("&#13;") // a raw CR would be normalised to LF by parsers
            else -> sb.append(c)
        }
        return sb.toString()
    }

    /** Escapes an attribute value (for use inside double or single quotes). */
    fun escapeAttr(s: String): String {
        val v = stripInvalid(s)
        val sb = StringBuilder(v.length + 16)
        for (c in v) when (c) {
            '&' -> sb.append("&amp;")
            '<' -> sb.append("&lt;")
            '>' -> sb.append("&gt;")
            '"' -> sb.append("&quot;")
            '\'' -> sb.append("&apos;")
            '\t' -> sb.append("&#9;")
            '\n' -> sb.append("&#10;")
            '\r' -> sb.append("&#13;")
            else -> sb.append(c)
        }
        return sb.toString()
    }
}
