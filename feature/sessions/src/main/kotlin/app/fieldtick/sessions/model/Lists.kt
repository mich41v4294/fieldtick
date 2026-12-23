package app.fieldtick.sessions.model

import app.fieldtick.model.AlarmLevel
import app.fieldtick.sessions.format.SessionFormat
import app.fieldtick.signal.ComparableScore
import app.fieldtick.signal.RockComparison
import app.fieldtick.signal.RockRanking
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

/** Searching, filtering, sorting and grouping of list content. Pure functions. */
object Lists {

    /** Lower-cases and strips diacritics, so "jachymov" finds "Jáchymov" and "sachta" finds "šachta". */
    fun fold(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(COMBINING, "").lowercase(Locale.ROOT)

    private val COMBINING = Regex("\\p{Mn}+")

    /**
     * Sessions matching [query] (all whitespace-separated terms must match name, note, device
     * model/serial or the localised date) and [filter], newest first.
     */
    fun filterSessions(
        items: List<SessionListItem>,
        query: String,
        filter: SessionFilter,
        locale: Locale,
        zone: ZoneId,
    ): List<SessionListItem> {
        val terms = fold(query).split(' ', '\t').filter { it.isNotBlank() }
        return items.asSequence()
            .filter {
                when (filter) {
                    SessionFilter.ALL -> true
                    SessionFilter.WITH_FINDS -> it.findCount > 0
                    SessionFilter.ELEVATED -> it.level >= AlarmLevel.NOTICE
                    SessionFilter.SHARED -> !it.isPrivate
                }
            }
            .filter { s ->
                if (terms.isEmpty()) return@filter true
                val hay = fold(
                    listOf(
                        s.name, s.note, s.deviceModel, s.deviceSerial,
                        SessionFormat.date(s.startWallMs, locale, zone),
                        SessionFormat.monthHeader(s.startWallMs, locale, zone),
                    ).joinToString(" "),
                )
                terms.all { it in hay }
            }
            .sortedWith(compareByDescending<SessionListItem> { it.isActive }.thenByDescending { it.startWallMs })
            .toList()
    }

    /** A month section of the sessions list. */
    data class Section<T>(val key: String, val title: String, val items: List<T>)

    /** Groups (already sorted) sessions by calendar month in [zone], keeping order. */
    fun groupByMonth(items: List<SessionListItem>, locale: Locale, zone: ZoneId): List<Section<SessionListItem>> {
        val out = LinkedHashMap<String, MutableList<SessionListItem>>()
        val titles = HashMap<String, String>()
        for (s in items) {
            val ym = Instant.ofEpochMilli(s.startWallMs).atZone(zone).let { "%04d-%02d".format(Locale.ROOT, it.year, it.monthValue) }
            out.getOrPut(ym) { mutableListOf() } += s
            titles.getOrPut(ym) { SessionFormat.monthHeader(s.startWallMs, locale, zone) }
        }
        return out.map { (k, v) -> Section(k, titles.getValue(k), v) }
    }

    /**
     * Leaderboard order, matching the SQL orderings in `FindDao` (nulls last, same tie-breaks) so the
     * screen can re-sort instantly while the new query loads. SCORE additionally ranks rocks without
     * a known background after those with one, like `RockRanking.rank`.
     */
    fun sortFinds(finds: List<FindItem>, order: FindOrder): List<FindItem> = when (order) {
        FindOrder.NEWEST -> finds.sortedByDescending { it.wallMs }
        FindOrder.PEAK_DOSE -> finds.sortedWith(compareByDescending<FindItem> { it.peakDoseRate }.thenByDescending { it.wallMs })
        FindOrder.RATIO -> finds.sortedWith(
            compareBy<FindItem> { it.ratio == null }.thenByDescending { it.ratio ?: 0.0 }.thenByDescending { it.peakDoseRate },
        )
        FindOrder.SCORE -> finds.sortedWith(
            compareBy<FindItem> { it.rock == null }
                .thenByDescending { it.rock?.backgroundKnown == true }
                .thenByDescending { it.rock?.netMicroSvH ?: 0.0 }
                .thenByDescending { it.peakDoseRate },
        )
    }

    /** Whether [f] has the key [order] ranks by (unranked finds get no "#n"). */
    fun isRanked(f: FindItem, order: FindOrder): Boolean = when (order) {
        FindOrder.NEWEST -> false
        FindOrder.PEAK_DOSE -> true
        FindOrder.RATIO -> f.ratio != null
        FindOrder.SCORE -> f.rock?.backgroundKnown == true
    }

    /**
     * Rock ranking order (`RockDao` tie-breaks). SCORE ranks measurements with a known background first,
     * like `RockRanking.rank` (the SQL ordering does not).
     */
    fun sortRocks(rocks: List<RockUi>, order: RockOrder, onlySettled: Boolean, onlyStandard: Boolean = false): List<RockUi> {
        val r = rocks.filter { (!onlySettled || it.settled) && (!onlyStandard || it.compliant) }
        return when (order) {
            RockOrder.SCORE -> r.sortedWith(
                compareByDescending<RockUi> { it.backgroundKnown }.thenByDescending { it.netMicroSvH }.thenByDescending { it.wallMs },
            )
            RockOrder.CONTACT_DOSE -> r.sortedWith(compareByDescending<RockUi> { it.contactMicroSvH }.thenByDescending { it.wallMs })
            RockOrder.RATIO -> r.sortedWith(compareBy<RockUi> { it.ratio == null }.thenByDescending { it.ratio ?: 0.0 }.thenByDescending { it.wallMs })
            RockOrder.NEWEST -> r.sortedByDescending { it.wallMs }
        }
    }

    /**
     * Leaderboard sections: standard measurements are ranked per protocol geometry (hand specimens and outcrops are
     * never compared); otherwise one section ([RockSection.geometry] null).
     */
    fun rockSections(rocks: List<RockUi>, order: RockOrder, onlySettled: Boolean, onlyStandard: Boolean): List<RockSection> {
        val sorted = sortRocks(rocks, order, onlySettled, onlyStandard)
        if (!onlyStandard) return if (sorted.isEmpty()) emptyList() else listOf(RockSection(null, sorted))
        val byGeometry = sorted.groupBy { it.geometry ?: GEOMETRY_SPECIMEN }
        return listOf(GEOMETRY_SPECIMEN, GEOMETRY_OUTCROP).mapNotNull { g -> byGeometry[g]?.let { RockSection(g, it) } } +
            byGeometry.filterKeys { it != GEOMETRY_SPECIMEN && it != GEOMETRY_OUTCROP }.map { (g, l) -> RockSection(g, l) }
    }

    const val GEOMETRY_SPECIMEN = "SPECIMEN"
    const val GEOMETRY_OUTCROP = "OUTCROP"

    /** Value used for the leaderboard's score bars (0..1 of the best in the list). */
    fun barFraction(value: Double, best: Double): Float =
        if (!value.isFinite() || !best.isFinite() || best <= 0 || value <= 0) 0f else (value / best).coerceIn(0.0, 1.0).toFloat()
}

/** One ranked group of the rock leaderboard; [geometry] null = all measurements together. */
data class RockSection(val geometry: String?, val rocks: List<RockUi>)

/** What two finds were compared on. */
enum class ComparisonBasis {
    /** Both have rock measurements with a known background: net µSv/h ± σ, a real statistical verdict. */
    ROCK_NET,

    /** At least one lacks a rock measurement: single peak readings in µSv/h, no uncertainty available. */
    PEAK,
}

/** Result of comparing two finds (friend vs. friend, RC-110 vs. RC-103…). */
data class FindComparison(
    val first: FindItem,
    val second: FindItem,
    val basis: ComparisonBasis,
    /** Statistical verdict; null for [ComparisonBasis.PEAK] (no uncertainty → no honest verdict). */
    val verdict: RockComparison?,
    /** Which one reads higher regardless of significance (0 = equal). */
    val higher: Int,
    /** first − second, µSv/h. */
    val differenceMicroSvH: Double,
    /** Combined 1σ of the difference (ROCK_NET only). */
    val combinedSigma: Double?,
    /** first / second, when both are positive. */
    val factor: Double?,
    val sigmas: Double,
) {
    /** |difference| in units of the combined σ. */
    val significance: Double? get() = combinedSigma?.takeIf { it > 0 }?.let { abs(differenceMicroSvH) / it }

    /** True when the two finds were measured with different detector models (the point of normalising). */
    val crossDevice: Boolean
        get() = first.deviceModel.isNotBlank() && second.deviceModel.isNotBlank() && first.deviceModel != second.deviceModel
}

/** Compares finds in device-independent units, following `RockRanking.compare`. */
object FindComparator {
    /**
     * Relative calibration uncertainty added (in quadrature) when the two finds were measured with
     * different detector models: unit-to-unit sensitivity spread and the different energy response to
     * U/Th spectra are not covered by counting statistics.
     */
    const val CROSS_DEVICE_SYSTEMATIC = 0.15

    fun compare(first: FindItem, second: FindItem, sigmas: Double = 2.0): FindComparison {
        val a = first.rock
        val b = second.rock
        val crossDevice = first.deviceModel.isNotBlank() && second.deviceModel.isNotBlank() && first.deviceModel != second.deviceModel
        return if (a != null && b != null && a.backgroundKnown && b.backgroundKnown) {
            fun withSystematic(s: ComparableScore): ComparableScore = if (!crossDevice) s else s.copy(
                netMicroSvHSigma = sqrt(s.netMicroSvHSigma * s.netMicroSvHSigma + (CROSS_DEVICE_SYSTEMATIC * s.netMicroSvH).let { it * it }),
            )
            val sa: ComparableScore = withSystematic(a.comparable)
            val sb: ComparableScore = withSystematic(b.comparable)
            val d = sa.netMicroSvH - sb.netMicroSvH
            FindComparison(
                first, second, ComparisonBasis.ROCK_NET,
                verdict = RockRanking.compare(sa, sb, sigmas),
                higher = if (d > 0) 1 else if (d < 0) 2 else 0,
                differenceMicroSvH = d,
                combinedSigma = sqrt(sa.netMicroSvHSigma * sa.netMicroSvHSigma + sb.netMicroSvHSigma * sb.netMicroSvHSigma),
                factor = if (sa.netMicroSvH > 0 && sb.netMicroSvH > 0) sa.netMicroSvH / sb.netMicroSvH else null,
                sigmas = sigmas,
            )
        } else {
            val d = first.peakDoseRate - second.peakDoseRate
            FindComparison(
                first, second, ComparisonBasis.PEAK,
                verdict = null,
                higher = if (d > 0) 1 else if (d < 0) 2 else 0,
                differenceMicroSvH = d,
                combinedSigma = null,
                factor = if (first.peakDoseRate > 0 && second.peakDoseRate > 0) first.peakDoseRate / second.peakDoseRate else null,
                sigmas = sigmas,
            )
        }
    }
}
