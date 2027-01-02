package app.fieldtick.map

import kotlin.math.abs

/**
 * The ČÚZK archive years grouped into periods (1998–2002, 2003–2005, ...) for the timeline of a view from a distance: each year
 * covers only part of Czechia, the years of a period together cover it. Pure rules; the grouping is data in
 * [HistoricSources.ARCHIVE_PERIODS].
 *
 * The stored choice stays one year id. Below [showsPeriods] the timeline lists one entry per period ([entry], id
 * `cuzk-p<from>-<to>`); the entry that holds the chosen year is selected, picking an entry stores the chosen year when the
 * period holds it, else the period's newest year ([storedId]). What is drawn is [rendered]: the period's years with the chosen
 * year (or the newest) on top and the others below in order of distance in years; its id (`cuzk-p<from>-<to>-t<top>`) is in
 * the tile path, so MapLibre's tile cache follows the order.
 */
object HistoricPeriods {
    /** The map zoom from which individual years are shown (with [HistoricImagery.ZOOM_TOLERANCE], so from zoom 11.5).
     * At zoom 12 a phone shows about 13 km of the map, the size of the patches a year covers and of its gaps; further out
     * a single year looks like scattered islands, and a period (up to five requests a tile for the grey era) is the better picture. */
    const val SWITCH_ZOOM = 12

    /** True when the timeline lists periods at map [zoom] (null = unknown: individual years). */
    fun showsPeriods(zoom: Double?): Boolean = zoom != null && zoom < SWITCH_ZOOM - HistoricImagery.ZOOM_TOLERANCE

    /** The years of one period, oldest first. */
    class Period(val from: Int, val to: Int, val years: List<HistoricEpoch>) {
        val id: String get() = "cuzk-p$from-$to"
        val grey: Boolean get() = to <= HistoricSources.GREY_LAST_YEAR
    }

    val ALL: List<Period> by lazy {
        val archive = HistoricImagery.EPOCHS.filter { HistoricCoverage.isProbed(it) }
        HistoricSources.ARCHIVE_PERIODS.map { r -> Period(r.first, r.last, archive.filter { it.yearFrom in r }) }.filter { it.years.isNotEmpty() }
    }

    fun periodOfYear(epochId: String?): Period? = ALL.firstOrNull { p -> p.years.any { it.id == epochId } }

    fun periodById(id: String?): Period? = ALL.firstOrNull { it.id == id }

    /** The timeline entry of [period]: one epoch spanning its years, covering where any of them does. Not in [HistoricImagery.EPOCHS]. */
    fun entry(period: Period): HistoricEpoch = compose(period, period.years.last(), period.id)

    /** True when [epoch] is a period entry or a drawn period. */
    fun isPeriod(epoch: HistoricEpoch?): Boolean = epoch?.source is HistoricTileSource.WmsComposite

    /** [years] with every archive year replaced by the entry of its period (at the period's first year), other epochs kept. */
    fun collapse(years: List<HistoricEpoch>): List<HistoricEpoch> {
        val seen = HashSet<String>()
        val out = ArrayList<HistoricEpoch>()
        for (e in years) {
            val p = periodOfYear(e.id)
            if (p == null) out += e else if (seen.add(p.id)) out += entry(p)
        }
        return out
    }

    /** True when timeline entry [entry] shows the year or epoch [chosenId]. */
    fun holds(entry: HistoricEpoch, chosenId: String?): Boolean =
        entry.id == chosenId || (isPeriod(entry) && (periodOfYear(chosenId)?.id == periodIdOf(entry.id)))

    /** The entry to select: the one holding [chosenId], else the nearest in time (the stored choice is not changed). */
    fun effective(available: List<HistoricEpoch>, chosenId: String?): HistoricEpoch? {
        val holder = available.firstOrNull { holds(it, chosenId) }
        return holder ?: HistoricImagery.effective(available, chosenId)
    }

    /** The id to store when the user picks [entry]: the chosen year when a picked period holds it, else the period's newest year. */
    fun storedId(entry: HistoricEpoch, chosenId: String?): String {
        if (!isPeriod(entry)) return entry.id
        val p = periodById(periodIdOf(entry.id)) ?: return entry.id
        return if (p.years.any { it.id == chosenId }) chosenId!! else p.years.last().id
    }

    /** What to draw for the selected timeline [entry] and the stored [chosenId]: a period with the chosen year on top, else [entry] itself. */
    fun rendered(entry: HistoricEpoch, chosenId: String?): HistoricEpoch {
        if (!isPeriod(entry)) return entry
        val p = periodById(periodIdOf(entry.id)) ?: return entry
        val top = p.years.firstOrNull { it.id == chosenId } ?: p.years.last()
        return compose(p, top, "${p.id}-t${top.yearFrom}")
    }

    /** The drawn period of a tile path id (`cuzk-p<from>-<to>-t<top>`), or null for anything else. */
    fun renderedById(id: String?): HistoricEpoch? {
        val m = RENDERED.matchEntire(id ?: return null) ?: return null
        val p = periodById("cuzk-p${m.groupValues[1]}-${m.groupValues[2]}") ?: return null
        val top = p.years.firstOrNull { it.yearFrom == m.groupValues[3].toInt() } ?: return null
        return compose(p, top, id)
    }

    private val RENDERED = Regex("cuzk-p(\\d{4})-(\\d{4})-t(\\d{4})")

    private fun periodIdOf(id: String): String = id.replace(TOP_SUFFIX, "")

    private val TOP_SUFFIX = Regex("-t\\d{4}$")

    private fun compose(period: Period, top: HistoricEpoch, id: String): HistoricEpoch {
        // Priority: the top year, then the others by distance in years, the newer first on a tie.
        val ordered = period.years.sortedWith(compareBy<HistoricEpoch>({ abs(it.yearFrom - top.yearFrom) }, { -it.yearFrom }))
        val first = period.years.first()
        return HistoricEpoch(
            id = id,
            label = first.label,
            yearFrom = first.yearFrom,
            yearTo = period.years.last().yearFrom,
            kind = first.kind,
            coverage = period.years.flatMap { it.coverage },
            source = HistoricTileSource.WmsComposite(
                members = ordered,
                mergeOnDevice = period.grey,
                minZoom = period.years.maxOf { it.source.minZoom },
                maxZoom = period.years.minOf { it.source.maxZoom },
            ),
            attribution = first.attribution,
            attributionUrl = first.attributionUrl,
            licence = first.licence,
        )
    }
}
