package app.fieldtick.sessions.model

import androidx.compose.runtime.Immutable
import app.fieldtick.data.db.FindVisibility
import app.fieldtick.signal.RockComparison
import app.fieldtick.signal.spectrum.Chain
import app.fieldtick.signal.spectrum.MainChain
import app.fieldtick.signal.spectrum.SpectrumData
import kotlin.math.abs
import kotlin.math.max

/*
 * The rock catalogue: the collector's view of every rock measurement as a photo grid, plus the pure logic behind
 * it (filter, sort, group, compare with significance). No Android types except Compose's @Immutable, so all of it
 * is unit-tested on the JVM.
 */

/** Radiation chain of a rock as the catalogue filters and groups it (from the stored, indicative spectrum hint). */
enum class CatalogueChain { URANIUM, THORIUM, POTASSIUM, MIXED, OTHER, UNKNOWN }

/** Sort orders of the grid. SCORE is the leaderboard order (a known background first, then net µSv/h). */
enum class CatalogueSort { SCORE, NET_DOSE, RATIO, NEWEST, OLDEST, NAME }

/** How the grid is sectioned. */
enum class CatalogueGroup { NONE, SITE, CHAIN }

/** The "Rocks" tab shows either the ranked leaderboard or the photo catalogue. */
enum class RocksView { RANKING, CATALOGUE }

/**
 * One catalogue entry: a find with its latest rock measurement, or a rock measurement that is not linked to a find
 * (then [find] is a stand-in without name, place or photos, and [linked] is false).
 */
@Immutable
data class CatalogueItem(
    val find: FindItem,
    val rock: RockUi,
    val linked: Boolean,
    /** Where it was found: the walk (session) name, blank when unknown. Never coordinates. */
    val site: String = "",
) {
    val key: String get() = if (linked) "f${find.id}" else "r${rock.id}"
    val title: String get() = find.name.trim()
    val wallMs: Long get() = rock.wallMs
    val photo: PhotoRef? get() = find.coverPhoto
    val mainChain: MainChain? get() = MainChain.fromStored(rock.isotopeHint, rock.hintConfidence)
    val chain: CatalogueChain get() = Catalogue.chainOf(mainChain)
    val visibility: FindVisibility? get() = if (linked) find.visibility else null

    /** Measured by someone else (a friend's find kept from a group outing, or from a shared trip): not the user's own. */
    val fromOthers: Boolean get() = !find.observer.isNullOrBlank() || !find.originLabel.isNullOrBlank()

    /** Coordinates may be printed or exported only for the user's own finds. */
    val coordinatesAllowed: Boolean get() = linked && !fromOthers && find.hasLocation
}

/** Filters of the grid. All of them apply together. */
@Immutable
data class CatalogueFilter(
    val query: String = "",
    /** Empty = every chain. */
    val chains: Set<CatalogueChain> = emptySet(),
    /** Exact site name; null = every site. */
    val site: String? = null,
    val withPhotoOnly: Boolean = false,
    /** Hide rocks whose net rate is not significant above a known background. */
    val significantOnly: Boolean = false,
) {
    val active: Boolean get() = query.isNotBlank() || chains.isNotEmpty() || site != null || withPhotoOnly || significantOnly
}

/** Everything the grid shows is derived from these three plus the items. */
@Immutable
data class CatalogueControls(
    val filter: CatalogueFilter = CatalogueFilter(),
    val sort: CatalogueSort = CatalogueSort.SCORE,
    val group: CatalogueGroup = CatalogueGroup.NONE,
)

/** One section of the grid; [chain] / [site] name the group (both null when not grouped). */
@Immutable
data class CatalogueSection(val chain: CatalogueChain?, val site: String?, val items: List<CatalogueItem>)

/** State of the catalogue view: the whole collection (unfiltered) and the controls. */
@Immutable
data class CatalogueUiState(
    val items: List<CatalogueItem> = emptyList(),
    val controls: CatalogueControls = CatalogueControls(),
    val loading: Boolean = false,
)

/** A normalised spectrum for the compare overlay: [values] are evenly spaced bins from 0 to [maxKeV], area-normalised. */
@Immutable
class SpectrumCurve(val maxKeV: Double, val values: FloatArray, val liveTimeS: Double, val totalCounts: Double) {
    val peak: Float get() = values.maxOrNull() ?: 0f
}

object Catalogue {
    /** How many rocks one compare view holds. */
    const val MIN_COMPARE = 2
    const val MAX_COMPARE = 4

    /** Rocks the printed catalogue takes at most in one job (25 A4 pages of eight cards). */
    const val MAX_SHEET_CARDS = 200

    /** The 1σ multiple that makes a difference "significant" (same default as the find comparison). */
    const val SIGNIFICANT_SIGMAS = 2.0

    fun chainOf(c: MainChain?): CatalogueChain = when {
        c == null -> CatalogueChain.UNKNOWN
        c.alsoPresent.any { it == Chain.U238 || it == Chain.TH232 } && c.chain in setOf(Chain.U238, Chain.TH232) -> CatalogueChain.MIXED
        c.chain == Chain.U238 -> CatalogueChain.URANIUM
        c.chain == Chain.TH232 -> CatalogueChain.THORIUM
        c.chain == Chain.K40 -> CatalogueChain.POTASSIUM
        else -> CatalogueChain.OTHER
    }

    /** Short chain glyph for the photo placeholder and the chain badge: "U", "Th", "K", "U+Th", "Cs", "?" for unknown. */
    fun glyph(c: MainChain?): String = when (chainOf(c)) {
        CatalogueChain.UNKNOWN -> "?"
        CatalogueChain.MIXED -> "U+Th"
        else -> c?.chain?.label?.substringBefore('-') ?: "?"
    }

    /**
     * Builds the entries of the catalogue: a find with a rock measurement is one entry (its latest measurement);
     * rock measurements without a find (quick measurements never saved as a find) are entries of their own.
     * [siteOf] gives the walk name of a session id.
     */
    fun items(finds: List<FindItem>, unlinkedRocks: List<RockUi>, siteOf: (Long?) -> String): List<CatalogueItem> {
        val out = ArrayList<CatalogueItem>(finds.size + unlinkedRocks.size)
        for (f in finds) {
            val r = f.rock ?: continue
            out += CatalogueItem(f, r, linked = true, site = siteOf(f.sessionId))
        }
        for (r in unlinkedRocks) {
            val stand = FindItem(
                id = -r.id, name = "", wallMs = r.wallMs, lat = null, lon = null,
                peakDoseRate = r.contactMicroSvH, peakCps = r.grossCps, ratio = r.ratio, rock = r,
                isPrivate = true, deviceModel = r.deviceModel, deviceSerial = r.deviceSerial,
            )
            out += CatalogueItem(stand, r, linked = false)
        }
        return out
    }

    private fun matches(item: CatalogueItem, f: CatalogueFilter, terms: List<String>): Boolean {
        if (f.chains.isNotEmpty() && item.chain !in f.chains) return false
        if (f.site != null && item.site != f.site) return false
        if (f.withPhotoOnly && item.photo == null) return false
        if (f.significantOnly && !(item.rock.backgroundKnown && item.rock.significance >= SIGNIFICANT_SIGMAS)) return false
        if (terms.isEmpty()) return true
        val hay = Lists.fold(listOf(item.title, item.site, item.find.note, item.rock.deviceModel).joinToString(" "))
        return terms.all { it in hay }
    }

    fun filter(items: List<CatalogueItem>, f: CatalogueFilter): List<CatalogueItem> {
        if (!f.active) return items
        val terms = Lists.fold(f.query).split(' ', '\t').filter { it.isNotBlank() }
        return items.filter { matches(it, f, terms) }
    }

    /** Stable orders with nulls and unknown backgrounds last, newest as the final tie-break. */
    fun sort(items: List<CatalogueItem>, sort: CatalogueSort): List<CatalogueItem> = when (sort) {
        CatalogueSort.SCORE -> items.sortedWith(
            compareByDescending<CatalogueItem> { it.rock.backgroundKnown }.thenByDescending { it.rock.netMicroSvH }.thenByDescending { it.wallMs },
        )
        CatalogueSort.NET_DOSE -> items.sortedWith(compareByDescending<CatalogueItem> { it.rock.netMicroSvH }.thenByDescending { it.wallMs })
        CatalogueSort.RATIO -> items.sortedWith(
            compareBy<CatalogueItem> { it.rock.ratio == null }.thenByDescending { it.rock.ratio ?: 0.0 }.thenByDescending { it.wallMs },
        )
        CatalogueSort.NEWEST -> items.sortedByDescending { it.wallMs }
        CatalogueSort.OLDEST -> items.sortedBy { it.wallMs }
        CatalogueSort.NAME -> items.sortedWith(
            compareBy<CatalogueItem> { it.title.isBlank() }.thenBy { Lists.fold(it.title) }.thenByDescending { it.wallMs },
        )
    }

    /** Sections in a stable, meaningful order: chains in enum order, sites by name with "no site" last. Items keep their sort order. */
    fun group(sorted: List<CatalogueItem>, group: CatalogueGroup): List<CatalogueSection> = when {
        sorted.isEmpty() -> emptyList()
        group == CatalogueGroup.NONE -> listOf(CatalogueSection(null, null, sorted))
        group == CatalogueGroup.CHAIN -> sorted.groupBy { it.chain }.toSortedMap().map { (c, l) -> CatalogueSection(c, null, l) }
        else -> sorted.groupBy { it.site }.entries
            .sortedWith(compareBy<Map.Entry<String, List<CatalogueItem>>> { it.key.isBlank() }.thenBy { Lists.fold(it.key) })
            .map { (s, l) -> CatalogueSection(null, s, l) }
    }

    /** Filter, then sort, then section. */
    fun arrange(items: List<CatalogueItem>, c: CatalogueControls): List<CatalogueSection> =
        group(sort(filter(items, c.filter), c.sort), c.group)

    /** Distinct site names with their rock counts, biggest first (for the site filter). Blank sites are left out. */
    fun sites(items: List<CatalogueItem>): List<kotlin.Pair<String, Int>> =
        items.filter { it.site.isNotBlank() }.groupingBy { it.site }.eachCount().entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { Lists.fold(it.key) })
            .map { it.key to it.value }

    /** Count of items per chain (for the chain chips). */
    fun chainCounts(items: List<CatalogueItem>): Map<CatalogueChain, Int> = items.groupingBy { it.chain }.eachCount()

    // ---- compare ------------------------------------------------------------------------------

    /** How one rock of a comparison stands against the highest one. */
    enum class Standing {
        /** The highest net rate (the reference everything else is judged against). */
        HIGHEST,

        /** Lower than the highest, but not by more than the combined uncertainty allows to call it. */
        TIED_WITH_HIGHEST,

        /** Significantly lower than the highest. */
        LOWER,

        /** No known background: net values are gross, so no statistical statement is made. */
        NOT_COMPARABLE,
    }

    @Immutable
    data class Entry(
        val item: CatalogueItem,
        val standing: Standing,
        /** Versus the highest: |difference| / combined σ (null for the highest itself or when not comparable). */
        val sigmasFromHighest: Double?,
        /** Versus the highest: difference in µSv/h (negative = lower) and its combined σ. */
        val differenceMicroSvH: Double?,
        val differenceSigma: Double?,
        /** Different detector model from the highest one: the extra calibration uncertainty is in the σ. */
        val crossDevice: Boolean,
    )

    /** Pairwise verdict for the matrix under the table. */
    @Immutable
    data class PairResult(val a: Int, val b: Int, val comparison: FindComparison)

    @Immutable
    data class Comparison(val entries: List<Entry>, val pairs: List<PairResult>, val sigmas: Double) {
        /** True when at least two rocks have a known background, i.e. there is a statistical statement to make. */
        val anyComparable: Boolean get() = entries.count { it.standing != Standing.NOT_COMPARABLE } >= 2

        /** Every comparable rock is within the uncertainty of the highest: nothing separates them. */
        val allTied: Boolean
            get() = anyComparable && entries.none { it.standing == Standing.LOWER }
    }

    /**
     * Compares 2 to 4 rocks in the order given. The highest known-background net rate is the reference; every other
     * rock is judged against it with [FindComparator] (which also adds the unit-to-unit systematic of a different
     * detector model): "significant" only when the difference exceeds [sigmas] combined 1σ, otherwise "too close to
     * call". Rocks without a known background are marked not comparable instead of getting a made-up verdict.
     */
    fun compare(items: List<CatalogueItem>, sigmas: Double = SIGNIFICANT_SIGMAS): Comparison {
        require(items.size in MIN_COMPARE..MAX_COMPARE) { "compare 2-4 rocks, got ${items.size}" }
        val known = items.indices.filter { items[it].rock.backgroundKnown }
        val top = known.maxByOrNull { items[it].rock.netMicroSvH }
        val entries = items.mapIndexed { i, item ->
            when {
                !item.rock.backgroundKnown || top == null -> Entry(item, Standing.NOT_COMPARABLE, null, null, null, false)
                i == top -> Entry(item, Standing.HIGHEST, null, null, null, false)
                else -> {
                    val c = FindComparator.compare(item.find, items[top].find, sigmas)
                    val sig = c.significance
                    val standing = if (c.verdict == RockComparison.INDISTINGUISHABLE) Standing.TIED_WITH_HIGHEST else Standing.LOWER
                    Entry(item, standing, sig, c.differenceMicroSvH, c.combinedSigma, c.crossDevice)
                }
            }
        }
        val pairs = buildList {
            for (i in items.indices) for (j in i + 1 until items.size) add(PairResult(i, j, FindComparator.compare(items[i].find, items[j].find, sigmas)))
        }
        return Comparison(entries, pairs, sigmas)
    }

    // ---- spectrum overlay ------------------------------------------------------------------------

    /** Energy range of the overlay (keV) and its resolution; the 30 keV floor skips the detector's noise/X-ray edge. */
    const val OVERLAY_MAX_KEV = 3000.0
    const val OVERLAY_MIN_KEV = 30.0
    const val OVERLAY_BINS = 120

    /**
     * A spectrum as a shape for comparing rocks measured for different times: channel counts are summed into
     * [OVERLAY_BINS] equal energy bins, then divided by the total counts in 30 keV to 3 MeV, so every curve has area 1
     * and a hotter rock does not simply dwarf the others. Null for a spectrum without an energy scale or without counts.
     */
    fun spectrumCurve(data: SpectrumData): SpectrumCurve? {
        if (data.isUncalibrated) return null
        val width = OVERLAY_MAX_KEV / OVERLAY_BINS
        val bins = DoubleArray(OVERLAY_BINS)
        var total = 0.0
        for (ch in 0 until data.channels) {
            val e = data.calibration.energyKeV(ch)
            if (!e.isFinite() || e < OVERLAY_MIN_KEV || e >= OVERLAY_MAX_KEV) continue
            val c = max(data.counts[ch], 0.0)
            bins[(e / width).toInt().coerceIn(0, OVERLAY_BINS - 1)] += c
            total += c
        }
        if (total <= 0.0) return null
        return SpectrumCurve(OVERLAY_MAX_KEV, FloatArray(OVERLAY_BINS) { (bins[it] / total).toFloat() }, data.liveTimeS, total)
    }

    /** The y range that fits every curve (the highest bin of any), at least a small positive number. */
    fun overlayPeak(curves: List<SpectrumCurve>): Float = max(curves.maxOfOrNull { it.peak } ?: 0f, 1e-6f)

    /** Text-free summary used by tests and a11y: |net difference| in σ, null when there is no uncertainty. */
    fun sigmasBetween(a: RockUi, b: RockUi): Double? {
        val s = kotlin.math.sqrt(a.netMicroSvHSigma * a.netMicroSvHSigma + b.netMicroSvHSigma * b.netMicroSvHSigma)
        return if (s > 0) abs(a.netMicroSvH - b.netMicroSvH) / s else null
    }
}
