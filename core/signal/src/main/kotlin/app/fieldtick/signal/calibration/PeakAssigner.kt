package app.fieldtick.signal.calibration

import app.fieldtick.signal.spectrum.EnergyCalibration
import app.fieldtick.signal.spectrum.EnergyResolution
import app.fieldtick.signal.spectrum.PeakFit
import app.fieldtick.signal.spectrum.PeakFitResult
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class PeakNote {
    /** Not found near the expected channel. */
    NOT_FOUND,
    /** Found, but too weak (net area / σ below the threshold) to trust. */
    WEAK,
    /** Found, but its width is far from the expected resolution (a doublet, or a continuum feature). */
    ODD_WIDTH,
    /** The user placed it. */
    MANUAL,
    /** Another line of the same measurement claims the same peak (or the order of the peaks contradicts the energies). */
    CONFLICT,
    /**
     * Unresolved neighbours of the source (listed or not, e.g. Ac-228 964.8/969.0 next to 911.2 keV) are predicted to
     * pull the single-peak centroid by more than [PeakAssigner.CROWDED_PULL_FRACTION] of the line energy.
     */
    CROWDED,
}

/** A reference line matched to a peak in a measured spectrum (or not found). */
data class AssignedPeak(
    val source: ReferenceSource?,
    val line: ReferenceLine,
    /** Where the *old* calibration expects the line, channels (null: outside the spectrum). */
    val expectedChannel: Double?,
    val fit: PeakFitResult?,
    /** Channel and 1σ, from [fit] or placed by hand. */
    val channel: Double?,
    val channelSigma: Double?,
    /** Used in the calibration fit. */
    val enabled: Boolean,
    val note: PeakNote? = null,
    /**
     * Predicted shift of the single-peak centroid caused by the source's other emissions, keV (worst case over
     * plausible disequilibrium); carried into the fit as a systematic uncertainty of the point.
     */
    val pullKeV: Double = 0.0,
) {
    val manual: Boolean get() = note == PeakNote.MANUAL
    val point: CalibrationPoint? get() =
        if (channel != null && channelSigma != null && channel.isFinite() && channelSigma.isFinite()) {
            CalibrationPoint(channel, channelSigma, line.energyKeV, line.nuclide, systematicKeV = if (pullKeV.isFinite()) abs(pullKeV) else 0.0)
        } else {
            null
        }
}

/**
 * Finds the peaks of reference lines near the channels an existing calibration predicts, in a spectrum
 * accumulated from one source. The old calibration may be rough (that is why the user calibrates): the search
 * window is ±[searchFraction] of the expected channel, the strongest *interior* excess over a straight
 * background wins, and the Gaussian + linear fit ([PeakFit]) then measures it.
 */
object PeakAssigner {
    const val MIN_SIGNIFICANCE = 4.0
    /** Pre-selection threshold: weak lines need more. */
    const val SELECT_SIGNIFICANCE = 6.0
    const val SELECT_SIGNIFICANCE_WEAK = 10.0

    /**
     * A line whose predicted neighbour pull exceeds this fraction of its energy is not pre-selected: on its own it
     * would move the calibration by most of the 0.5 % [FitWarning.LARGE_RESIDUAL] tolerance.
     */
    const val CROWDED_PULL_FRACTION = 0.004

    /** Peak width outside this range of the measured resolution (and beyond 3σ of the width estimate) is [PeakNote.ODD_WIDTH]. */
    const val WIDTH_LOW = 0.6
    const val WIDTH_HIGH = 1.6

    /**
     * Finds every line of [lines] in [counts]. The detector's resolution is measured from the capture (median width
     * of the clearly significant peaks relative to [resolution], `FWHM ∝ √E`), so CsI, NaI, GAGG, LaBr3 or CZT
     * detectors are all judged against their own peak width; crowding is then predicted from the source's
     * [ReferenceSource.emissions] at that resolution.
     */
    fun find(
        counts: DoubleArray,
        source: ReferenceSource?,
        lines: List<ReferenceLine>,
        old: EnergyCalibration,
        resolution: EnergyResolution = EnergyResolution(),
        searchFraction: Double = 0.12,
    ): List<AssignedPeak> {
        val first = lines.map { findOne(counts, source, it, old, resolution, searchFraction) }
        val measured = measuredResolution(first, old, resolution)
        val found = if (measured == resolution) first else lines.map { findOne(counts, source, it, old, measured, searchFraction) }
        val emissions = source?.emissions ?: lines.map { Emission(it.energyKeV, 1.0, EmissionGroup.K40) }
        val scenarios = source?.disequilibria.orEmpty()
        return found.map { p ->
            if (p.channel == null) return@map p
            val pull = predictedPullKeV(p.line, emissions, old, measured, counts.size, scenarios)
            val crowded = !pull.isFinite() || abs(pull) > CROWDED_PULL_FRACTION * p.line.energyKeV
            when {
                crowded -> p.copy(enabled = false, note = PeakNote.CROWDED, pullKeV = pull)
                else -> p.copy(pullKeV = pull)
            }
        }
    }

    /**
     * The detector's resolution as measured in this capture: [model] scaled by the median of (fitted FWHM / model
     * FWHM) over peaks with significance ≥ [SELECT_SIGNIFICANCE]; [model] itself when no peak qualifies or the
     * scale is within 15 % of 1. Clamped to 0.2…1.8 × the model (≈ 1.7 … 15 % FWHM at 662 keV for the default).
     */
    fun measuredResolution(peaks: List<AssignedPeak>, old: EnergyCalibration, model: EnergyResolution): EnergyResolution {
        val ratios = peaks.mapNotNull { p ->
            val f = p.fit?.takeIf { it.significance >= SELECT_SIGNIFICANCE } ?: return@mapNotNull null
            val kev = old.keVPerChannel(f.centroid).takeIf { it > 0 } ?: return@mapNotNull null
            (f.fwhm * kev / model.fwhmKeV(p.line.energyKeV)).takeIf { it.isFinite() && it > 0 }
        }.sorted()
        if (ratios.isEmpty()) return model
        val median = if (ratios.size % 2 == 1) ratios[ratios.size / 2] else (ratios[ratios.size / 2 - 1] + ratios[ratios.size / 2]) / 2
        if (abs(median - 1) < 0.15) return model
        return EnergyResolution(model.fwhmAt662 * median.coerceIn(0.2, 1.8))
    }

    /**
     * How far the single Gaussian + linear background fit used for [line] lands from the line itself because of the
     * source's other [emissions], keV: a noise-free model of all emissions (Gaussians at [resolution], on a flat
     * background) is fitted exactly like a measured peak, in secular equilibrium and in each of the [disequilibria]
     * (activity scale per [EmissionGroup]); the largest shift is returned. NaN when the model peak cannot be fitted
     * at all (it is swallowed by a neighbour); 0 when the line is not among [emissions] or outside the spectrum.
     */
    fun predictedPullKeV(
        line: ReferenceLine,
        emissions: List<Emission>,
        cal: EnergyCalibration,
        resolution: EnergyResolution,
        channels: Int,
        disequilibria: List<Map<EmissionGroup, Double>> = emptyList(),
    ): Double {
        val self = emissions.filter { abs(it.energyKeV - line.energyKeV) < 0.3 }.maxByOrNull { it.photonsPerDecay } ?: return 0.0
        val c = cal.channel(line.energyKeV) ?: return 0.0
        val kev = cal.keVPerChannel(c)
        if (kev <= 0 || c < 8 || c > channels - 9) return 0.0
        val fwhmCh = resolution.fwhmKeV(line.energyKeV) / kev
        if (fwhmCh < 1.0) return 0.0
        val half = fitHalfWidth(fwhmCh)
        val lo = max(0, (c - 3 * half).toInt())
        val hi = min(channels - 1, (c + 3 * half).toInt() + 1)
        val selfSigma = fwhmCh / PeakFitResult.FWHM_PER_SIGMA
        val selfHeight = AREA / (selfSigma * SQRT_2PI)
        var worst = 0.0
        for (scale in listOf(emptyMap<EmissionGroup, Double>()) + disequilibria) {
            val selfScale = scale[self.group] ?: 1.0
            val model = DoubleArray(channels)
            for (ch in lo..hi) model[ch] = BACKGROUND_FRACTION * selfHeight
            for (e in emissions) {
                val ce = cal.channel(e.energyKeV) ?: continue
                val k = cal.keVPerChannel(ce).takeIf { it > 0 } ?: continue
                val s = resolution.sigmaKeV(e.energyKeV) / k
                if (ce + 6 * s < lo || ce - 6 * s > hi) continue
                val area = AREA * e.photonsPerDecay / self.photonsPerDecay * (scale[e.group] ?: 1.0) / selfScale
                for (ch in lo..hi) {
                    val z = (ch - ce) / s
                    if (z * z < 50) model[ch] += area * kotlin.math.exp(-0.5 * z * z) / (s * SQRT_2PI)
                }
            }
            var fit = PeakFit.fit(model, c, half, fwhmCh) ?: return Double.NaN
            fit = PeakFit.fit(model, fit.centroid, fitHalfWidth(fit.fwhm), fit.fwhm) ?: fit
            val pull = (fit.centroid - c) * kev
            if (abs(pull) > abs(worst)) worst = pull
        }
        return worst
    }

    private const val AREA = 1.0e5
    private const val BACKGROUND_FRACTION = 0.1
    private val SQRT_2PI = kotlin.math.sqrt(2 * kotlin.math.PI)

    fun findOne(
        counts: DoubleArray,
        source: ReferenceSource?,
        line: ReferenceLine,
        old: EnergyCalibration,
        resolution: EnergyResolution,
        searchFraction: Double = 0.12,
    ): AssignedPeak {
        val n = counts.size
        val expected = old.channel(line.energyKeV)
        fun missing(note: PeakNote = PeakNote.NOT_FOUND) = AssignedPeak(source, line, expected, null, null, null, false, note)
        if (expected == null || expected < 8 || expected > n - 9) return missing()
        val kev = old.keVPerChannel(expected)
        if (kev <= 0) return missing()
        val fwhmCh = resolution.fwhmKeV(line.energyKeV) / kev
        if (fwhmCh < 1.0) return missing() // sub-channel resolution: nothing a fit can resolve
        val half = max(2 * fwhmCh, searchFraction * expected).roundToInt()
        val lo = max(2, (expected - half).roundToInt())
        val hi = min(n - 3, (expected + half).roundToInt())
        if (hi - lo < 8) return missing()
        val candidate = strongestInterior(counts, lo, hi, max(1, (fwhmCh / 3).roundToInt()), max(2, (fwhmCh / 2).roundToInt()), expected, max(1.5 * fwhmCh, searchFraction * expected)) ?: return missing()

        var fit = PeakFit.fit(counts, candidate.toDouble(), fitHalfWidth(fwhmCh), fwhmCh)
        if (fit != null) fit = PeakFit.fit(counts, fit.centroid, fitHalfWidth(fit.fwhm), fit.fwhm) ?: fit
        if (fit == null || fit.significance < MIN_SIGNIFICANCE) return missing()
        return assign(source, line, expected, fit, fwhmCh)
    }

    /** The user placed [channel] by hand: fit around it; if the fit fails keep the position with a ½ FWHM σ. */
    fun refit(
        counts: DoubleArray,
        source: ReferenceSource?,
        line: ReferenceLine,
        channel: Double,
        old: EnergyCalibration,
        resolution: EnergyResolution,
    ): AssignedPeak {
        val expected = old.channel(line.energyKeV)
        val kev = (expected?.let { old.keVPerChannel(it) } ?: old.keVPerChannel(channel)).takeIf { it > 0 } ?: 1.0
        val fwhmCh = max(resolution.fwhmKeV(line.energyKeV) / kev, 2.0)
        val fit = PeakFit.fit(counts, channel, fitHalfWidth(fwhmCh), fwhmCh)
            ?.takeIf { abs(it.centroid - channel) <= fwhmCh }
        // The user's placement wins, but a predicted neighbour pull still counts as a systematic uncertainty.
        val pull = source?.let { predictedPullKeV(line, it.emissions, old, resolution, counts.size, it.disequilibria) }?.takeIf { it.isFinite() } ?: 0.0
        return if (fit != null) {
            AssignedPeak(source, line, expected, fit, fit.centroid, fit.centroidSigma, true, PeakNote.MANUAL, pull)
        } else {
            AssignedPeak(source, line, expected, null, channel, fwhmCh / 2, true, PeakNote.MANUAL, pull)
        }
    }

    /**
     * One peak per energy for lines that appear in several captures (K-40 in the potassium salt and in the
     * background, Bi-214 609.3 keV in ore and in the background): a manual placement wins, then a capture where the
     * line is not crowded, then a pre-selected one, then the smallest energy uncertainty (statistics ⊕ predicted pull).
     * Then [resolveConflicts].
     */
    fun merge(perSource: List<List<AssignedPeak>>): List<AssignedPeak> =
        resolveConflicts(
            perSource.flatten().groupBy { it.line.energyKeV }.map { (_, g) -> g.minWithOrNull(MERGE_ORDER) ?: g.first() }
                .sortedBy { it.line.energyKeV },
        )

    private val MERGE_ORDER: Comparator<AssignedPeak> = compareBy<AssignedPeak>(
        { if (it.manual) 0 else 1 },
        { if (it.channel != null && it.note != PeakNote.CROWDED) 0 else 1 },
        { if (it.enabled) 0 else 1 },
        { p -> energySigmaKeV(p) },
    )

    /** Rough 1σ energy uncertainty of a found peak (statistical ⊕ predicted pull), for choosing between captures. */
    private fun energySigmaKeV(p: AssignedPeak): Double {
        val ch = p.channel ?: return Double.MAX_VALUE
        val cs = p.channelSigma ?: return Double.MAX_VALUE
        if (ch <= 0 || !p.pullKeV.isFinite()) return Double.MAX_VALUE
        val stat = cs * p.line.energyKeV / ch
        return kotlin.math.sqrt(stat * stat + p.pullKeV * p.pullKeV)
    }

    /**
     * Two lines must not own the same peak, and peaks must come in the order of their energies. Of a pair that
     * breaks this (found peaks closer than one σ, or crossed), the one further from where the median gain
     * ratio of all found peaks predicts it is switched off ([PeakNote.CONFLICT]); manual placements win.
     */
    fun resolveConflicts(peaks: List<AssignedPeak>): List<AssignedPeak> {
        val found = peaks.filter { it.channel != null && it.expectedChannel != null && it.expectedChannel > 0 }
        if (found.size < 2) return peaks
        val ratios = found.map { it.channel!! / it.expectedChannel!! }.sorted()
        val ratio = ratios[ratios.size / 2]
        fun deviation(p: AssignedPeak) = if (p.manual) -1.0 else abs(p.channel!! - p.expectedChannel!! * ratio)
        val dropped = HashSet<AssignedPeak>()
        val ordered = found.sortedBy { it.line.energyKeV }
        for (i in ordered.indices) for (j in i + 1 until ordered.size) {
            val a = ordered[i]
            val b = ordered[j]
            if (a in dropped || b in dropped) continue
            val sigma = max(a.fit?.sigma ?: 1.0, b.fit?.sigma ?: 1.0)
            if (b.channel!! - a.channel!! < sigma) dropped += if (deviation(a) <= deviation(b)) b else a
        }
        return peaks.map { if (it in dropped) it.copy(enabled = false, note = PeakNote.CONFLICT) else it }
    }

    private fun assign(source: ReferenceSource?, line: ReferenceLine, expected: Double?, fit: PeakFitResult, fwhmCh: Double): AssignedPeak {
        val ratio = fit.fwhm / fwhmCh
        val threshold = if (line.weak) SELECT_SIGNIFICANCE_WEAK else SELECT_SIGNIFICANCE
        // Width judged against the resolution measured in this capture; a statistically uncertain width is not "odd".
        val oddWidth = (ratio < WIDTH_LOW || ratio > WIDTH_HIGH) &&
            abs(fit.sigma - fwhmCh / PeakFitResult.FWHM_PER_SIGMA) > 3 * fit.sigmaUncertainty
        val note = when {
            fit.significance < threshold -> PeakNote.WEAK
            oddWidth -> PeakNote.ODD_WIDTH
            else -> null
        }
        return AssignedPeak(source, line, expected, fit, fit.centroid, fit.centroidSigma, note == null, note)
    }

    private fun fitHalfWidth(fwhmCh: Double): Int = ceil(2.2 * fwhmCh).toInt().coerceIn(6, 80)

    /** Channel of the strongest smoothed excess over the straight line between the window ends, not within 2 channels of an end. */
    private fun strongestInterior(counts: DoubleArray, lo: Int, hi: Int, smoothHalf: Int, flank: Int, expected: Double, priorWidth: Double): Int? {
        fun smooth(i: Int): Double {
            var s = 0.0
            var c = 0
            for (k in max(0, i - smoothHalf)..min(counts.size - 1, i + smoothHalf)) { s += counts[k]; c++ }
            return s / c
        }
        val ends = max(2, smoothHalf)
        val bl = (lo until lo + ends).map { smooth(it) }.average()
        val br = (hi - ends + 1..hi).map { smooth(it) }.average()
        var best = -1
        var bestV = 0.0
        for (i in lo + 2..hi - 2) {
            val si = smooth(i)
            // A local maximum, not the flank of a neighbouring (stronger) line that happens to reach into the window.
            if (i - flank < 0 || i + flank >= counts.size || si <= smooth(i - flank) || si < smooth(i + flank)) continue
            // Mild preference for the peak nearest to where the old calibration expects the line.
            val z = (i - expected) / priorWidth
            val v = (si - (bl + (br - bl) * (i - lo) / (hi - lo).toDouble())) * kotlin.math.exp(-0.5 * z * z)
            if (v > bestV) { bestV = v; best = i }
        }
        return best.takeIf { it >= 0 }
    }
}
