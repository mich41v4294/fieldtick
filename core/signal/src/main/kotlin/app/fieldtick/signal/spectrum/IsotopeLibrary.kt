package app.fieldtick.signal.spectrum

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

/** Decay series / source a gamma line belongs to. */
enum class Series(val label: String) {
    K40("K-40"),
    U238("U-238 series"),
    TH232("Th-232 series"),
    U235("U-235"),
    CS137("Cs-137"),
    AM241("Am-241"),
}

/**
 * One gamma line.
 *
 * @property intensity photons per decay of the *series parent* in secular equilibrium (branching already
 *   folded in, e.g. Tl-208 583 keV = 85 % × 35.9 %), used to weight lines within a series.
 * @property primary shown as a marker in the UI and used for peak identification.
 */
data class GammaLine(
    val energyKeV: Double,
    val intensity: Double,
    val nuclide: String,
    val series: Series,
    val primary: Boolean = true,
)

/** Reference gamma lines for prospecting (natural K/U/Th series plus common check/fallout sources). */
object IsotopeLibrary {
    val lines: List<GammaLine> = listOf(
        // K-40
        GammaLine(1460.8, 0.1066, "K-40", Series.K40),
        // U-238 series (Ra-226 → Pb-214 → Bi-214 and Th-234)
        GammaLine(63.3, 0.037, "Th-234", Series.U238),
        GammaLine(92.6, 0.043, "Th-234", Series.U238),
        GammaLine(186.2, 0.036, "Ra-226", Series.U238),
        GammaLine(242.0, 0.073, "Pb-214", Series.U238, primary = false),
        GammaLine(295.2, 0.184, "Pb-214", Series.U238),
        GammaLine(351.9, 0.356, "Pb-214", Series.U238),
        GammaLine(609.3, 0.455, "Bi-214", Series.U238),
        GammaLine(768.4, 0.049, "Bi-214", Series.U238, primary = false),
        GammaLine(934.1, 0.031, "Bi-214", Series.U238, primary = false),
        GammaLine(1120.3, 0.149, "Bi-214", Series.U238),
        GammaLine(1238.1, 0.058, "Bi-214", Series.U238, primary = false),
        GammaLine(1377.7, 0.040, "Bi-214", Series.U238, primary = false),
        GammaLine(1408.0, 0.024, "Bi-214", Series.U238, primary = false),
        GammaLine(1729.6, 0.029, "Bi-214", Series.U238, primary = false),
        GammaLine(1764.5, 0.153, "Bi-214", Series.U238),
        GammaLine(1847.4, 0.021, "Bi-214", Series.U238, primary = false),
        GammaLine(2204.1, 0.049, "Bi-214", Series.U238, primary = false),
        // U-235 (186 keV overlaps Ra-226)
        GammaLine(185.7, 0.572, "U-235", Series.U235),
        // Th-232 series
        GammaLine(238.6, 0.436, "Pb-212", Series.TH232),
        GammaLine(338.3, 0.113, "Ac-228", Series.TH232),
        GammaLine(583.2, 0.304, "Tl-208", Series.TH232),
        GammaLine(727.3, 0.067, "Bi-212", Series.TH232, primary = false),
        GammaLine(794.9, 0.043, "Ac-228", Series.TH232, primary = false),
        GammaLine(860.6, 0.045, "Tl-208", Series.TH232, primary = false),
        GammaLine(911.2, 0.258, "Ac-228", Series.TH232),
        GammaLine(964.8, 0.050, "Ac-228", Series.TH232, primary = false),
        GammaLine(969.0, 0.158, "Ac-228", Series.TH232),
        GammaLine(1588.2, 0.032, "Ac-228", Series.TH232, primary = false),
        GammaLine(2614.5, 0.358, "Tl-208", Series.TH232),
        // Man-made / check sources
        GammaLine(661.7, 0.851, "Cs-137", Series.CS137),
        GammaLine(59.5, 0.359, "Am-241", Series.AM241),
    )

    /** Lines suitable as UI markers. */
    val primaryLines: List<GammaLine> get() = lines.filter { it.primary }

    fun linesOf(series: Series): List<GammaLine> = lines.filter { it.series == series }

    /**
     * Library lines within [toleranceKeV] of [energyKeV], most plausible first.
     *
     * Ranking: `closeness × intensity × abundance × context`, where closeness is a Gaussian in the distance with
     * width [sigmaKeV] (default `toleranceKeV / 1.1774`, i.e. the detector σ when the tolerance is FWHM/2 as in
     * [PeakSearch]); intensity is the line's photons per parent decay; abundance folds in the natural U-235/U-238
     * activity ratio for U-235 lines; and [context] down-weights series that other, unambiguous peaks do not
     * support (see [SeriesContext]). At CsI resolution neighbouring lines (Ac-228 911 / Bi-214 934, Tl-208 583
     * / Bi-214 609, Ac-228 338 / Pb-214 352) can't be separated by position alone: without context the stronger
     * line wins when both are about equally close; with context the series the rest of the spectrum supports
     * wins. All candidates within the tolerance are returned, so callers can still pick by series.
     */
    fun match(
        energyKeV: Double,
        toleranceKeV: Double,
        context: SeriesContext = SeriesContext.NONE,
        sigmaKeV: Double = toleranceKeV / 1.1774,
    ): List<GammaLine> {
        val s = if (sigmaKeV > 0 && sigmaKeV.isFinite()) sigmaKeV else max(toleranceKeV, 1e-6)
        return lines
            .filter { abs(it.energyKeV - energyKeV) <= toleranceKeV }
            .map { line ->
                val z = (line.energyKeV - energyKeV) / s
                line to exp(-0.5 * z * z) * plausibility(line) * context.weight(line.series)
            }
            .sortedWith(compareByDescending<Pair<GammaLine, Double>> { it.second }.thenBy { abs(it.first.energyKeV - energyKeV) })
            .map { it.first }
    }

    /** Context-free plausibility of a line: intensity, with U-235 scaled to its natural abundance. */
    fun plausibility(line: GammaLine): Double =
        line.intensity * if (line.series == Series.U235) IsotopeClassifier.U235_ACTIVITY_RATIO else 1.0
}

/**
 * Which series the rest of a spectrum supports, for [IsotopeLibrary.match].
 *
 * [support] is accumulated evidence per series family (U-235 counts as U-238: same ore), e.g. the summed
 * significance of peaks that match only that family. [weight] is 1 for the best-supported family, falls
 * linearly towards a floor for families with less support, and is 1 for everything when there is no evidence
 * at all ([NONE]). The floor is high for K-40 (present in every natural environment and in every raw
 * spectrum's background), low (5 %) for U, Th and Cs-137 (fallout is common in CZ/SK soils), and 1 % for
 * Am-241 (a man-made check source). An unsupported series still wins a peak that has no plausible alternative.
 */
data class SeriesContext(
    val support: Map<Series, Double>,
    /**
     * 0..1: how strongly the context overrides a peak's own (context-free) ranking; weights are raised to this
     * power. See [forPeak].
     */
    val strength: Double = 1.0,
) {
    private val max = support.values.maxOrNull()?.takeIf { it > 0 }

    fun weight(series: Series): Double {
        val m = max ?: return 1.0
        val f = family(series)
        val floor = when (f) {
            Series.K40 -> K40_FLOOR
            Series.AM241 -> MAN_MADE_FLOOR
            else -> FLOOR
        }
        val w = floor + (1 - floor) * ((support[f] ?: 0.0) / m).coerceIn(0.0, 1.0)
        return if (strength >= 1.0) w else Math.pow(w, strength.coerceAtLeast(0.0))
    }

    /**
     * This context as applied to a peak of [significance]: the stronger the peak is compared with the evidence
     * elsewhere (`strength = support / (support + significance)`), the more it speaks for itself — a 500σ
     * Am-241 check-source peak isn't relabelled Th-234 because the background shows some uranium, while a
     * 13σ peak in a uranium ore still follows the ore.
     */
    fun forPeak(significance: Double): SeriesContext {
        val m = max ?: return this
        val sig = if (significance.isFinite()) significance.coerceAtLeast(0.0) else 0.0
        return copy(strength = m / (m + sig))
    }

    companion object {
        private const val FLOOR = 0.05
        private const val K40_FLOOR = 0.5
        /** Am-241 does not occur in nature in measurable amounts: a check source must show itself. */
        private const val MAN_MADE_FLOOR = 0.01

        val NONE = SeriesContext(emptyMap())

        fun family(series: Series): Series = if (series == Series.U235) Series.U238 else series

        /** Context from explicit per-series support (merged into families; non-positive values ignored). */
        fun of(support: Map<Series, Double>): SeriesContext {
            val out = HashMap<Series, Double>()
            for ((s, v) in support) if (v > 0 && v.isFinite()) out.merge(family(s), v, Double::plus)
            return if (out.isEmpty()) NONE else SeriesContext(out)
        }

        /**
         * Context from peaks given as (library candidates, significance): only peaks whose candidates all belong
         * to one family count — an ambiguous peak (911/934, 583/609) is what the context has to decide.
         */
        fun fromMatches(peaks: List<Pair<List<GammaLine>, Double>>): SeriesContext {
            val out = HashMap<Series, Double>()
            for ((matches, sig) in peaks) {
                if (matches.isEmpty() || !(sig > 0)) continue
                val fams = matches.map { family(it.series) }.toSet()
                if (fams.size == 1) out.merge(fams.first(), sig, Double::plus)
            }
            return of(out)
        }
    }
}
