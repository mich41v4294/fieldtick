package app.fieldtick.community.data

/**
 * The one normalisation of a source's name field, shared by every parser: trims, decodes the HTML entities
 * some backends leave in titles, and maps blank to null so "no name" is always `null` (never "" or "null").
 * The localised fallback label for a nameless point is resolved in one place, `pointDisplayName` (UI).
 */
object CommunityNames {
    fun normalise(raw: String?): String? {
        val s = raw?.replace("&nbsp;", " ")?.replace("&lt;", "<")?.replace("&gt;", ">")
            ?.replace("&quot;", "\"")?.replace("&#39;", "'")?.replace("&amp;", "&")
            ?.replace(Regex("\\s+"), " ")?.trim()
        return s?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
    }
}
