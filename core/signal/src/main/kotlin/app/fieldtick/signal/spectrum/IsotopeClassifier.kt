package app.fieldtick.signal.spectrum

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/** What the spectrum most resembles. Always *indicative*, never a lab analysis. */
enum class SourceHint { NONE, POTASSIUM, URANIUM, THORIUM, URANIUM_THORIUM, CESIUM_137 }

enum class HintConfidence { INSUFFICIENT, LOW, MEDIUM, HIGH }

/** Fitted contribution of one source to the characteristic line signal. */
data class ComponentShare(
    val series: Series,
    /**
     * Fraction (0..1) of the fitted full-energy-peak signal *inside the classifier's analysis windows*
     * attributed to this source (lines outside every window, e.g. Th-234 63/93 keV, don't count).
     */
    val share: Double,
    val shareSigma: Double,
    /** Fitted amplitude (arbitrary units ∝ activity seen by the detector) and its 1σ (Birge-scaled for misfit). */
    val amplitude: Double,
    val amplitudeSigma: Double,
) {
    /** amplitude / σ. */
    val significance: Double get() = if (amplitudeSigma > 0) amplitude / amplitudeSigma else 0.0
}

/** Classic airborne-gamma style windows, continuum-subtracted. */
data class StandardWindows(
    /** K-40, 1370–1570 keV. */
    val potassium: RoiResult,
    /** U via Bi-214, 1660–1860 keV. */
    val uranium: RoiResult,
    /** Th via Tl-208, 2410–2810 keV. */
    val thorium: RoiResult,
) {
    /** U/Th window ratio when the Th window is significant (> 2σ), else null. */
    val uraniumToThorium: Double?
        get() = if (uranium.available && thorium.available && thorium.significance > 2.0) uranium.net / thorium.net else null
}

/** Result of [IsotopeClassifier.classify]. Indicative only. */
data class IsotopeHint(
    val hint: SourceHint,
    val confidence: HintConfidence,
    /** K, U, Th and Cs-137 contributions (shares sum to 1 when anything was found). */
    val components: List<ComponentShare>,
    val windows: StandardWindows,
    /** χ²/dof of the line fit (≫ 1: the model doesn't describe the spectrum well). */
    val reducedChiSquare: Double,
    /** Number of analysis windows inside the calibrated range. */
    val windowsUsed: Int,
) {
    fun component(series: Series): ComponentShare? = components.firstOrNull { it.series == series }

    companion object {
        const val DISCLAIMER = "Indicative only — a small detector's spectrum is not a laboratory analysis."
    }
}

/**
 * Indicative K / U / Th (and Cs-137) attribution from a spectrum.
 *
 * Method: the spectrum (ideally background-subtracted, see [SpectrumData.subtractBackground]) is measured in
 * a set of windows around the strong lines — Pb-212 239, Pb-214 295/352 (+Ac-228 338), Tl-208 583 vs
 * Bi-214 609 vs Cs-137 662, Ac-228 911/969, Bi-214 1120, and the standard K 1370–1570, U 1660–1860 and
 * Th 2410–2810 keV windows — each with linear continuum subtraction from side bands. The same linear window
 * operator is applied to a line template per source (all library lines, equilibrium intensities, Gaussian
 * resolution model, power-law full-energy efficiency `(E/662)^efficiencyExponent`), and the source
 * amplitudes are found by non-negative weighted least squares (refitted once with a relative model
 * uncertainty, [classify]'s `modelSystematic`, added to every window). Overlapping lines (583/609/662, 338/352,
 * 911/969) are thus unmixed by their different neighbours rather than by guesswork.
 *
 * No detector-specific stripping ratios are used: the continuum is removed locally instead.
 *
 * ## Uncertainty model and confidence
 * Each window's variance = Poisson (gross + side bands) + `(continuumSystematic · continuum)²` for the error of
 * a straight-line continuum under a curved one + `(modelSystematic · predicted line signal)²` for template
 * error (efficiency curve, intensities, resolution). The continuum term is large (15 %) in the 195–410 keV group,
 * where backscatter bumps (~180–250 keV) and Compton edges make the scattered continuum strongly curved, and
 * 6 % around 583/609/662 keV (Compton edges of 609/662 near the 510–535 keV band); 3 % elsewhere. Shares are
 * fractions of the fitted line signal *inside the analysis windows*. If the fit is still worse than these
 * errors (χ²/dof > 1), the amplitude covariance is scaled by χ²/dof (Birge, at most ×4 in variance), so
 * significances and share σ include the misfit; beyond that a poor fit caps the confidence
 * (χ²/dof > 4 → at most MEDIUM, > 10 → LOW): a spectrum the K/U/Th/Cs model can't describe (e.g. an unmodelled
 * Co-60 source) never gets HIGH.
 *
 * On realistic synthetic RC-110 spectra (test `ClassifierCalibrationTest`): uraninite 10 min (~900 k counts)
 * χ²/dof ≈ 0.8–1.3 → URANIUM HIGH; monazite → THORIUM HIGH; Cs-137 check source χ²/dof ≈ 2–3 → HIGH; K-feldspar
 * 30 min at ~18 cps net → POTASSIUM, mostly LOW (a single high-energy line leaves U/Th, whose line signal is
 * mostly at low energy, poorly bounded *as a share*; that is real, not a χ² artefact). Caveat: these systematics
 * were chosen on the same synthetic generator the tests use (results are stable for 12–20 % in the low group),
 * so they are a starting point, not a calibration.
 *
 * **To verify on real RC-110 spectra** (log `IsotopeHint.reducedChiSquare` and per-window pulls
 * `(y − model)/σ`): for clean K-salt, thorium (mantle/monazite), uranium (uraninite/glass) and Cs-137 sources
 * measured ≥ 10 min with a background subtracted, χ²/dof should sit around 0.5–2. If the 195–410 keV windows
 * show systematic pulls beyond ±2 the continuum term there needs re-tuning; if 583–690 keV pulls are large the
 * resolution model (`EnergyResolution`, 8.4 % at 662 keV) or the efficiency exponent (−1.3) should be fitted to
 * the device first. The U-235 weight assumes natural uranium (activity ratio 0.046).
 */
object IsotopeClassifier {

    private val components = listOf(Series.K40, Series.U238, Series.TH232, Series.CS137)

    private class Group(val leftBand: ClosedFloatingPointRange<Double>, val rightBand: ClosedFloatingPointRange<Double>, val bins: List<ClosedFloatingPointRange<Double>>, val systematic: Double)

    private val groups = listOf(
        Group(195.0..212.0, 385.0..410.0, listOf(220.0..262.0, 275.0..318.0, 325.0..375.0), 0.15),
        Group(510.0..535.0, 700.0..730.0, listOf(555.0..595.0, 596.0..640.0, 645.0..690.0), 0.06),
        Group(830.0..860.0, 1010.0..1060.0, listOf(880.0..940.0, 941.0..1000.0), 0.03),
        Group(1040.0..1065.0, 1170.0..1200.0, listOf(1085.0..1160.0), 0.03),
        Group(1300.0..1360.0, 1580.0..1640.0, listOf(1370.0..1570.0), 0.03),
        Group(1600.0..1650.0, 1870.0..1950.0, listOf(1660.0..1860.0), 0.03),
        Group(2300.0..2400.0, 2820.0..2950.0, listOf(2410.0..2810.0), 0.03),
    )

    /** Relative full-energy-peak efficiency model (flat below 100 keV). */
    fun efficiency(energyKeV: Double, exponent: Double): Double = (max(energyKeV, 100.0) / 662.0).pow(exponent)

    /**
     * Noise-free line template of [series] for [spectrum]'s calibration. The U-238 template includes U-235 at
     * natural abundance ([U235_ACTIVITY_RATIO]).
     */
    fun template(series: Series, spectrum: SpectrumData, resolution: EnergyResolution, efficiencyExponent: Double): DoubleArray {
        val out = DoubleArray(spectrum.channels)
        val cal = spectrum.calibration
        for ((line, weight) in templateLines(series)) {
            val mu = line.energyKeV
            val s = resolution.sigmaKeV(mu)
            val amp = weight * line.intensity * efficiency(mu, efficiencyExponent)
            val c0 = cal.channel(mu) ?: continue
            val kpc = cal.keVPerChannel(c0)
            if (kpc <= 0) continue
            val span = (5 * s / kpc).toInt() + 1
            for (ch in max(0, c0.toInt() - span)..minOf(spectrum.channels - 1, c0.toInt() + span)) {
                val e = cal.energyKeV(ch)
                val w = cal.keVPerChannel(ch.toDouble())
                val z = (e - mu) / s
                out[ch] += amp * w * exp(-0.5 * z * z) / (s * 2.5066282746310002)
            }
        }
        return out
    }

    /**
     * Lines (with a relative weight) a component's template is built from. Natural uranium always carries
     * U-235 at an activity ratio of [U235_ACTIVITY_RATIO]; its 185.7 keV line overlaps Ra-226 186 keV and leaks
     * into the 195–212 keV side band, so it belongs to the U template.
     */
    private fun templateLines(series: Series): List<Pair<GammaLine, Double>> {
        val own = IsotopeLibrary.linesOf(series).map { it to 1.0 }
        return if (series == Series.U238) own + IsotopeLibrary.linesOf(Series.U235).map { it to U235_ACTIVITY_RATIO } else own
    }

    /** Largest Birge variance factor; worse fits are handled by the χ² confidence cap instead. */
    private const val MAX_BIRGE = 4.0

    /** U-235 / U-238 activity ratio of natural uranium. */
    const val U235_ACTIVITY_RATIO = 0.046

    /** The standard K/U/Th windows with this classifier's side bands. */
    fun standardWindows(spectrum: SpectrumData): StandardWindows {
        fun w(g: Group) = RoiAnalysis.net(spectrum, RoiSpec(g.bins[0].start, g.bins[0].endInclusive, g.leftBand, g.rightBand), g.systematic)
        return StandardWindows(w(groups[4]), w(groups[5]), w(groups[6]))
    }

    fun classify(
        spectrum: SpectrumData,
        resolution: EnergyResolution = EnergyResolution(),
        efficiencyExponent: Double = -1.3,
        modelSystematic: Double = 0.10,
    ): IsotopeHint {
        if (spectrum.isUncalibrated) {
            // Channel numbers are not energies: no hint at all (INSUFFICIENT, no windows analysed).
            return IsotopeHint(SourceHint.NONE, HintConfidence.INSUFFICIENT, components.map { ComponentShare(it, 0.0, 0.0, 0.0, 0.0) }, standardWindows(spectrum), 0.0, 0)
        }
        val templates = components.map { template(it, spectrum, resolution, efficiencyExponent) }
        val y = ArrayList<Double>()
        val v = ArrayList<Double>()
        val m = ArrayList<DoubleArray>()
        val usedBins = ArrayList<IntRange>()
        for (g in groups) {
            for (b in g.bins) {
                val spec = RoiSpec(b.start, b.endInclusive, g.leftBand, g.rightBand)
                val r = RoiAnalysis.net(spectrum, spec, g.systematic)
                if (!r.available) continue
                val bin = spectrum.channelRange(spec.loKeV, spec.hiKeV)!!
                val left = spectrum.channelRange(g.leftBand.start, g.leftBand.endInclusive)
                val right = spectrum.channelRange(g.rightBand.start, g.rightBand.endInclusive)
                val op = RoiAnalysis.Operator(bin, left, right)
                usedBins += bin
                y += r.net
                v += max(r.netSigma * r.netSigma, 1.0)
                m += DoubleArray(components.size) { op.net(templates[it]) }
            }
        }
        val windows = standardWindows(spectrum)
        val k = components.size
        if (y.size < 2) {
            return IsotopeHint(SourceHint.NONE, HintConfidence.INSUFFICIENT, components.map { ComponentShare(it, 0.0, 0.0, 0.0, 0.0) }, windows, 0.0, y.size)
        }
        // Two passes: the second adds a relative model uncertainty (efficiency curve, intensities, resolution)
        // to each window so that high-statistics spectra aren't judged on model imperfections alone.
        val first = nnls(m, y, v, k)
        val v2 = v.indices.map { r ->
            val pred = (0 until k).sumOf { m[r][it] * first.a[it] }
            v[r] + (modelSystematic * pred).let { it * it }
        }
        val fit = nnls(m, y, v2, k)
        // Share normalisation: each source's line signal *inside the analysis windows* (what the fit actually
        // sees), not its total emission — lines outside every window (Th-234 63/93 keV …) would otherwise weigh
        // with an extrapolated low-energy efficiency the data never test.
        val totals = templates.map { t -> usedBins.sumOf { b -> b.sumOf { t[it] } } }
        val dof = max(y.size - fit.active, 1)
        val redChi2 = fit.chi2 / dof
        // Birge scaling: when the (systematics-inflated) fit is still worse than its errors say, scale the
        // amplitude covariance by χ²/dof, so significances and share uncertainties carry the misfit honestly
        // instead of a hard χ² cut throwing away high-statistics spectra.
        val birge = redChi2.coerceIn(1.0, MAX_BIRGE)
        for (row in fit.cov) for (j in row.indices) row[j] *= birge
        val contrib = DoubleArray(k) { fit.a[it] * totals[it] }
        val sum = contrib.sum()
        val shares = DoubleArray(k) { if (sum > 0) contrib[it] / sum else 0.0 }
        // Share uncertainty via the Jacobian of c_i/Σc with the amplitude covariance.
        val shareSigma = DoubleArray(k) { i ->
            if (sum <= 0) return@DoubleArray 0.0
            var varS = 0.0
            for (a in 0 until k) for (b in 0 until k) {
                val ja = totals[a] * ((if (a == i) sum else 0.0) - contrib[i]) / (sum * sum)
                val jb = totals[b] * ((if (b == i) sum else 0.0) - contrib[i]) / (sum * sum)
                varS += ja * jb * fit.cov[a][b]
            }
            sqrt(max(varS, 0.0))
        }
        val shareList = components.mapIndexed { i, s -> ComponentShare(s, shares[i], shareSigma[i], fit.a[i], sqrt(max(fit.cov[i][i], 0.0))) }
        val (hint, confidence) = decide(shareList, redChi2)
        return IsotopeHint(hint, confidence, shareList, windows, redChi2, y.size)
    }

    private fun decide(shares: List<ComponentShare>, redChi2: Double): Pair<SourceHint, HintConfidence> {
        val significant = shares.filter { it.amplitude > 0 && it.significance >= 3.0 }
        if (significant.isEmpty()) return SourceHint.NONE to HintConfidence.INSUFFICIENT
        val u = shares.first { it.series == Series.U238 }
        val th = shares.first { it.series == Series.TH232 }
        val lead = significant.maxBy { it.share }
        val mixed = lead.series != Series.CS137 && u.significance >= 3 && th.significance >= 3 && u.share >= 0.3 && th.share >= 0.3
        val hint = when {
            mixed -> SourceHint.URANIUM_THORIUM
            lead.series == Series.CS137 -> SourceHint.CESIUM_137
            lead.series == Series.U238 -> SourceHint.URANIUM
            lead.series == Series.TH232 -> SourceHint.THORIUM
            else -> SourceHint.POTASSIUM
        }
        val sig = if (mixed) minOf(u.significance, th.significance) else lead.significance
        val share = if (mixed) u.share + th.share else lead.share
        val shareSigma = if (mixed) max(u.shareSigma, th.shareSigma) else lead.shareSigma
        var confidence = when {
            sig >= 6 && share >= 0.7 && shareSigma <= 0.1 -> HintConfidence.HIGH
            sig >= 4 && share >= 0.5 && shareSigma <= 0.2 -> HintConfidence.MEDIUM
            else -> HintConfidence.LOW
        }
        // A poor fit caps confidence.
        if (redChi2 > 4 && confidence == HintConfidence.HIGH) confidence = HintConfidence.MEDIUM
        if (redChi2 > 10) confidence = HintConfidence.LOW
        return hint to confidence
    }

    internal class Fit(val a: DoubleArray, val cov: Array<DoubleArray>, val chi2: Double, val active: Int)

    /** Non-negative weighted least squares by exhaustive active-set enumeration (k ≤ 4). */
    internal fun nnls(m: List<DoubleArray>, y: List<Double>, v: List<Double>, k: Int): Fit {
        val nObs = y.size
        var best: Fit? = null
        for (mask in 0 until (1 shl k)) {
            val idx = (0 until k).filter { mask and (1 shl it) != 0 }
            val p = idx.size
            val a = DoubleArray(k)
            var cov = Array(k) { DoubleArray(k) }
            if (p > 0) {
                val n = Array(p) { DoubleArray(p) }
                val b = DoubleArray(p)
                for (r in 0 until nObs) {
                    val w = 1.0 / v[r]
                    for (i in 0 until p) {
                        b[i] += w * m[r][idx[i]] * y[r]
                        for (j in 0 until p) n[i][j] += w * m[r][idx[i]] * m[r][idx[j]]
                    }
                }
                val inv = invert(n) ?: continue
                val sol = DoubleArray(p) { i -> (0 until p).sumOf { j -> inv[i][j] * b[j] } }
                if (sol.any { it < 0 }) continue
                for (i in 0 until p) a[idx[i]] = sol[i]
                cov = Array(k) { DoubleArray(k) }
                for (i in 0 until p) for (j in 0 until p) cov[idx[i]][idx[j]] = inv[i][j]
            }
            var chi2 = 0.0
            for (r in 0 until nObs) {
                var pred = 0.0
                for (c in 0 until k) pred += m[r][c] * a[c]
                val d = y[r] - pred
                chi2 += d * d / v[r]
            }
            if (best == null || chi2 < best.chi2 - 1e-9) best = Fit(a, cov, chi2, p)
        }
        val fit = best!!
        // Components not in the active set: report the σ they would have if fitted alone (an upper-bound scale).
        for (c in 0 until k) {
            if (fit.cov[c][c] == 0.0) {
                var info = 0.0
                for (r in 0 until nObs) info += m[r][c] * m[r][c] / v[r]
                if (info > 0) fit.cov[c][c] = 1.0 / info
            }
        }
        return fit
    }

    /** Gauss–Jordan inverse with partial pivoting; null if (near) singular. */
    internal fun invert(a: Array<DoubleArray>): Array<DoubleArray>? {
        val n = a.size
        val m = Array(n) { i -> DoubleArray(2 * n) { j -> if (j < n) a[i][j] else if (j - n == i) 1.0 else 0.0 } }
        val scale = a.maxOf { row -> row.maxOf { abs(it) } }.takeIf { it > 0 } ?: return null
        for (col in 0 until n) {
            val piv = (col until n).maxBy { abs(m[it][col]) }
            if (abs(m[piv][col]) < 1e-12 * scale) return null
            val tmp = m[piv]; m[piv] = m[col]; m[col] = tmp
            val d = m[col][col]
            for (j in 0 until 2 * n) m[col][j] /= d
            for (r in 0 until n) {
                if (r == col) continue
                val f = m[r][col]
                if (f != 0.0) for (j in 0 until 2 * n) m[r][j] -= f * m[col][j]
            }
        }
        return Array(n) { i -> DoubleArray(n) { j -> m[i][j + n] } }
    }
}
