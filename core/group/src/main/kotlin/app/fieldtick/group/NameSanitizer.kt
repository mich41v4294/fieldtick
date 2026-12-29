package app.fieldtick.group

/**
 * Display text that came from another phone is cleaned where it enters the model (decode of profiles, endorsements, welcome,
 * join requests): no bidi overrides or other format characters (they can reorder what a prompt says), no control characters,
 * no unassigned or private-use code points, whitespace collapsed, length counted in code points.
 */
object NameSanitizer {
    private fun bad(cp: Int): Boolean = when (Character.getType(cp)) {
        Character.CONTROL.toInt(), Character.FORMAT.toInt(), Character.SURROGATE.toInt(), Character.UNASSIGNED.toInt(), Character.PRIVATE_USE.toInt(),
        Character.LINE_SEPARATOR.toInt(), Character.PARAGRAPH_SEPARATOR.toInt() -> true
        else -> false
    }

    /** A single-line name: at most [maxCodePoints] code points; [fallback] when nothing is left. */
    fun clean(s: String, maxCodePoints: Int = 24, fallback: String = ""): String {
        val sb = StringBuilder(); var count = 0; var pendingSpace = false
        var i = 0
        while (i < s.length && count < maxCodePoints) {
            val cp = s.codePointAt(i); i += Character.charCount(cp)
            if (cp == ' '.code || cp == '\t'.code || cp == '\n'.code || cp == '\r'.code || Character.getType(cp) == Character.SPACE_SEPARATOR.toInt()) { pendingSpace = sb.isNotEmpty(); continue }
            if (bad(cp)) continue
            if (pendingSpace) { sb.append(' '); count++; pendingSpace = false; if (count >= maxCodePoints) break }
            sb.appendCodePoint(cp); count++
        }
        return sb.toString().trim().ifEmpty { fallback }
    }

    /** Outing names: the offered default ("Outing · Dec 29, 10:13 PM", longer in cs/sk) must survive whole. */
    const val MAX_OUTING_NAME = 40

    /**
     * An outing name: at most [MAX_OUTING_NAME] code points and [Limits.MAX_NAME] UTF-8 bytes (the wire limit), "Outing" when
     * nothing is left. Phones that cap at 24 code points only shorten it further, so the formats stay compatible.
     */
    fun cleanOuting(s: String): String {
        var out = clean(s, MAX_OUTING_NAME, "Outing")
        while (out.toByteArray(Charsets.UTF_8).size > Limits.MAX_NAME) out = out.substring(0, out.offsetByCodePoints(out.length, -1)).trimEnd()
        return out.ifEmpty { "Outing" }
    }

    /** Free text (find notes): line breaks and tabs stay, everything [clean] removes goes. */
    fun cleanText(s: String, maxCodePoints: Int = 2000): String {
        val sb = StringBuilder(); var count = 0; var i = 0
        while (i < s.length && count < maxCodePoints) {
            val cp = s.codePointAt(i); i += Character.charCount(cp)
            if (cp == '\n'.code || cp == '\t'.code) { sb.append(cp.toChar()); count++; continue }
            if (cp == '\r'.code) continue
            if (bad(cp)) continue
            sb.appendCodePoint(cp); count++
        }
        return sb.toString()
    }
}
