package app.fieldtick.map.geology

import java.util.Locale
import kotlin.math.abs

/**
 * A geological map unit at a tapped point, as far as the source tells (every field except [name] can be missing).
 * Plain data (cached as JSON by [GeologyAnswerCache]); nothing here identifies the user, only the tapped place is part of the cache key.
 */
data class GeologyUnit(
    val name: String,
    /** Rock types, most abundant first. */
    val lithology: List<String> = emptyList(),
    /** Age of the top (younger end) and base (older end) in millions of years; null when unknown. */
    val topAgeMa: Double? = null,
    val baseAgeMa: Double? = null,
    /** Geological time interval names of the two ends ("Ordovician"); a source may name only one. */
    val topInterval: String? = null,
    val baseInterval: String? = null,
    val description: String? = null,
    /** Short source credit, e.g. the map's title, authors and year. */
    val sourceCredit: String? = null,
    /** http(s) link to the source record, or null. */
    val sourceUrl: String? = null,
    /** Which service answered: [PROVIDER_MACROSTRAT] or a national id. */
    val provider: String = PROVIDER_MACROSTRAT,
) {
    companion object {
        const val PROVIDER_MACROSTRAT = "macrostrat"
    }
}

/** Age formatting for the identify card; the number-unit gap is a no-break space. */
object GeologyAge {
    private const val NBSP = '\u00A0'
    private const val EN_DASH = '\u2013'

    /** "Cambrian – Ordovician", "Ordovician", or null. The older interval comes first, as geologists write it. */
    fun intervals(base: String?, top: String?): String? {
        val b = base?.trim()?.takeIf { it.isNotEmpty() }
        val t = top?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            b == null -> t
            t == null || t.equals(b, ignoreCase = true) -> b
            else -> "$b $EN_DASH $t"
        }
    }

    /** "443–487 Ma" (younger–older), "66 Ma" when both ends round alike; null when no age is known. */
    fun range(topMa: Double?, baseMa: Double?, locale: Locale = Locale.getDefault()): String? {
        val values = listOfNotNull(topMa, baseMa).filter { it.isFinite() && it >= 0 }
        if (values.isEmpty()) return null
        val lo = values.min()
        val hi = values.max()
        val a = number(lo, locale)
        val b = number(hi, locale)
        return if (a == b) "$a${NBSP}Ma" else "$a$EN_DASH$b${NBSP}Ma"
    }

    /** At most three significant digits: 443, 66.0 -> 66, 5.3, 0.78. */
    internal fun number(ma: Double, locale: Locale): String {
        val decimals = when {
            ma >= 10 -> 0
            ma >= 1 -> 1
            else -> 2
        }
        val s = String.format(locale, "%.${decimals}f", ma)
        return if (abs(ma) < 0.005) String.format(locale, "%.2f", 0.0) else s
    }

    /** Interval names and the Ma range as one line, e.g. "Ordovician · 443–487 Ma". */
    fun describe(unit: GeologyUnit, locale: Locale = Locale.getDefault()): String? {
        val names = intervals(unit.baseInterval, unit.topInterval)
        val ma = range(unit.topAgeMa, unit.baseAgeMa, locale)
        return when {
            names != null && ma != null -> "$names \u00B7 $ma"
            else -> names ?: ma
        }
    }
}

/**
 * Rock types a radiation prospector may care about. A neutral keyword match over the unit's name, lithology and description
 * (English, Czech and Slovak); it never says anything about a measurement, only that this kind of rock is often
 * more radioactive than average.
 */
object GeologyRadiationHint {
    private val patterns: List<Regex> = listOf(
        // granites and relatives
        "granit", "granodiorit", "syenit", "\\u017eul[aeyu]", "leukogranit",
        // pegmatite
        "pegmatit",
        // black / alum shales
        "black shale", "alum shale", "carbonaceous shale", "organic-rich shale", "\\u010dern\\S* b\\u0159idlic", "\\u010dierne bridlic", "kamenec", "alaun",
        // phosphorites
        "phosphorit", "phosphate", "fosforit", "fosf[\\u00e1a]t",
        // uranium / thorium bearing
        "uranium", "uranin", "pitchblende", "thorium", "monazit", "autunit", "\\buran", "smolinec",
    ).map { Regex(it, RegexOption.IGNORE_CASE) }

    fun applies(unit: GeologyUnit): Boolean {
        val text = buildString {
            append(unit.name).append(' ')
            unit.lithology.forEach { append(it).append(' ') }
            unit.description?.let { append(it) }
        }
        return patterns.any { it.containsMatchIn(text) }
    }
}
