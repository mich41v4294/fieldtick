package app.fieldtick.ui.map

/** Default names for new areas and the duplicate check of the naming dialog. */
internal object AreaNames {
    /** "Area 1", "Area 2" …: the lowest number whose name no existing area carries (ignoring case and spacing). */
    fun nextDefault(existing: Collection<String>, template: (Int) -> String): String {
        val taken = existing.mapTo(HashSet()) { key(it) }
        var n = 1
        while (key(template(n)) in taken) n++
        return template(n)
    }

    /** True when [name] (typed by the user) equals the name of another area. */
    fun isDuplicate(name: String, others: Collection<String>): Boolean {
        val k = key(name)
        return k.isNotEmpty() && others.any { key(it) == k }
    }

    private fun key(s: String) = s.trim().replace(Regex("\\s+"), " ").lowercase()
}

/**
 * A relative time ("3 hours ago", cs "Před 3 hodinami") set inside a sentence ("Swept %1$s"): ICU capitalises the
 * first letter of a standalone phrase, which reads wrong mid-sentence in cs/sk ("Prohledáno Před 3 hodinami").
 */
internal fun relativeTimeInSentence(text: String, locale: java.util.Locale): String = text.replaceFirstChar { it.lowercase(locale) }
