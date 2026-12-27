package app.fieldtick.signal.calibration

import app.fieldtick.signal.spectrum.EnergyCalibration
import app.fieldtick.signal.spectrum.EnergyResolution
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** A confirmed peak: where it sits in the spectrum and which energy it is. */
data class CalibrationPoint(
    val channel: Double,
    /** 1σ of [channel] from the peak fit. */
    val channelSigma: Double,
    val energyKeV: Double,
    val label: String = "",
    /** Extra 1σ energy uncertainty of this point, keV (predicted pull of unresolved neighbours). */
    val systematicKeV: Double = 0.0,
)

enum class FitDegree(val degree: Int) { LINEAR(1), QUADRATIC(2) }

/**
 * Which terms of the current (base) calibration a fit leaves untouched, because the peaks cannot determine them.
 * A detector's curvature (a2, a3) is a property of its scintillator and electronics, not of today's temperature:
 * two peaks fix a line, so refitting a2 as well would let a two-point fit invent a curve (about −44 keV at channel 0
 * for a quadratic detector).
 */
enum class FitKept {
    /** Every fitted term is free. */
    NOTHING,
    /** a2 (and a3) of the base calibration are kept; a0 and a1 are fitted (two or more peaks, linear fit). */
    CURVATURE,
    /** One peak: only the gain is fitted. a0 is kept and the rest of the base curve is scaled by the gain. */
    GAIN_ONLY,
}

enum class FitWarning {
    /** No redundancy (points ≤ parameters + 0): the fit cannot be checked against anything. */
    FEW_POINTS,
    /**
     * The peaks cover less than 30 % of the energy range, or outside them the fitted axis is uncertain by more than
     * [CalibrationFitter.EXTRAPOLATION_FRACTION] of the energy (1σ, propagated from the coefficient covariance).
     */
    NARROW_RANGE,
    /** A peak is more than 0.5 % of its energy (or 4σ) away from the fit: wrong line or bad peak position. */
    LARGE_RESIDUAL,
    /** χ² per degree of freedom above 5. */
    HIGH_CHI2,
    /** The fitted energy axis decreases somewhere between channel 0 and the last channel. */
    NOT_MONOTONIC,
    /**
     * The fitted axis puts channel 0 (stored a0, lower edge) below [CalibrationFitter.MIN_PLAUSIBLE_A0_KEV] or above
     * [CalibrationFitter.MAX_PLAUSIBLE_A0_KEV]: a scintillator's offset is a few keV, so the peaks are wrong or two
     * peaks were asked to fit a curve (counts then appear at negative energies).
     */
    IMPLAUSIBLE_OFFSET,
}

data class PointResidual(
    val point: CalibrationPoint,
    val fittedKeV: Double,
    /** Reference minus fitted, keV. */
    val residualKeV: Double,
    /** Residual over the point's energy uncertainty. */
    val residualSigmas: Double,
    /** The point's energy uncertainty used as weight, keV (peak position and systematic part). */
    val energySigmaKeV: Double,
)

/** Weighted least-squares energy calibration `E(ch) = a0 + a1·ch (+ a2·ch²)` from [points]. */
data class CalibrationFit(
    val degree: FitDegree,
    val calibration: EnergyCalibration,
    /** 1σ of a0, a1, a2 (covariance scaled by √(χ²/ndf) when above 1). a2 is 0 for a linear fit. */
    val coefficientSigma: List<Double>,
    val residuals: List<PointResidual>,
    /**
     * Coefficient of determination, kept for the record only: for calibration lines it is ≈ 1 even when a peak is
     * several keV off, so the checks use residuals (keV and σ) and χ² instead.
     */
    val rSquared: Double,
    val chi2: Double,
    /** Points − parameters; 0 = exactly determined. */
    val ndf: Int,
    val rmsResidualKeV: Double,
    val warnings: Set<FitWarning>,
    /** Covariance of the coefficients (row-major, size [degree]+1 squared), scaled like [coefficientSigma]. */
    val covariance: List<Double> = emptyList(),
    val kept: FitKept = FitKept.NOTHING,
) {
    /** 1σ uncertainty of the fitted energy at [channel], keV, with the coefficient correlations. */
    fun energySigmaKeV(channel: Double): Double {
        val m = degree.degree + 1
        if (covariance.size != m * m) return Double.NaN
        val j = DoubleArray(m).also { var p = 1.0; for (k in 0 until m) { it[k] = p; p *= channel } }
        var v = 0.0
        for (a in 0 until m) for (b in 0 until m) v += j[a] * covariance[a * m + b] * j[b]
        return sqrt(max(v, 0.0))
    }

    val coefficients: List<Double> get() = when {
        calibration.a3 != 0.0 -> calibration.coefficients
        degree == FitDegree.QUADRATIC || calibration.a2 != 0.0 -> listOf(calibration.a0, calibration.a1, calibration.a2)
        else -> listOf(calibration.a0, calibration.a1)
    }

    /**
     * [coefficients] in the stored lower-edge convention (what the detector, the database and every export use, see
     * [EnergyCalibration.toStored]); two values for a linear fit, like [coefficients].
     */
    val storedCoefficients: List<Double> get() = EnergyCalibration.shift(coefficients, -0.5)

    /**
     * 1σ of a0, a1, a2 in the stored convention (like [coefficientSigma], a2 = 0 for a linear fit), propagated with
     * the full covariance (the shift is linear: `Σ' = M·Σ·Mᵀ`).
     */
    val storedCoefficientSigma: List<Double> get() {
        val m = degree.degree + 1
        if (covariance.size != m * m) return coefficientSigma
        val t = EnergyCalibration.shiftMatrix(m, -0.5)
        return (0 until 3).map { j ->
            if (j >= m) 0.0 else {
                var v = 0.0
                for (a in 0 until m) for (b in 0 until m) v += t[j][a] * covariance[a * m + b] * t[j][b]
                sqrt(max(v, 0.0))
            }
        }
    }
    val reducedChi2: Double get() = if (ndf > 0) chi2 / ndf else Double.NaN

    /** True when nothing in [warnings] questions the fit. */
    val good: Boolean get() = warnings.isEmpty()
}

/**
 * Weighted least squares with the *effective variance* method: each point's energy uncertainty is
 * `σE² = (dE/dch · σch)² + σsys²` where `dE/dch` is the local slope of the current fit, iterated; `σsys` covers
 * the reference-energy accuracy and peak-shape asymmetry that the Gaussian fit does not see
 * ([SYSTEMATIC_KEV] + 0.03 % of the energy).
 */
object CalibrationFitter {
    const val SYSTEMATIC_KEV = 0.5
    const val SYSTEMATIC_FRACTION = 0.0003

    /**
     * Scintillator non-proportionality: below ~200 keV the light yield per keV of CsI(Tl)/NaI(Tl) differs by
     * several % from that at 662 keV (Dorenbos et al., IEEE TNS 42 (1995) 2190), which no polynomial in the
     * channel follows. Modelled as an extra 1σ of `NONPROPORTIONAL_FRACTION · E · exp(−(E/150 keV)²)`:
     * ≈ 2 keV at 59.5, 1.6 keV at 186, 0.8 keV at 239, negligible above 350 keV.
     */
    const val NONPROPORTIONAL_FRACTION = 0.04

    const val MIN_PLAUSIBLE_A0_KEV = -20.0
    const val MAX_PLAUSIBLE_A0_KEV = 40.0

    /** Energy at the lower edge of channel 0 (the stored a0) is a believable offset. */
    fun plausibleOffset(cal: EnergyCalibration): Boolean = cal.energyKeV(-0.5) in MIN_PLAUSIBLE_A0_KEV..MAX_PLAUSIBLE_A0_KEV

    /** Outside the peaks, a propagated 1σ above this fraction of the energy (and above 2 keV) warns. */
    const val EXTRAPOLATION_FRACTION = 0.01

    /** Systematic 1σ of a point at [energyKeV] beyond its peak-position uncertainty, keV. */
    fun systematicKeV(energyKeV: Double, extraKeV: Double = 0.0): Double {
        val base = SYSTEMATIC_KEV + SYSTEMATIC_FRACTION * energyKeV
        val x = energyKeV / 150.0
        val np = NONPROPORTIONAL_FRACTION * energyKeV * kotlin.math.exp(-x * x)
        return sqrt(base * base + np * np + extraKeV * extraKeV)
    }

    /**
     * @param channels number of channels of the spectrum (for the monotonic and range checks).
     * @param base the calibration in effect before this fit. With a [FitDegree.LINEAR] fit its curvature (a2, a3) is
     *   kept ([FitKept.CURVATURE]) instead of being dropped, so only a0 and a1 are fitted.
     * @return null when there are fewer points than parameters, or the points do not determine a fit (all on one channel).
     */
    fun fit(points: List<CalibrationPoint>, degree: FitDegree, channels: Int, base: EnergyCalibration? = null): CalibrationFit? {
        val m = degree.degree + 1
        val keep = degree == FitDegree.LINEAR && base != null && (base.a2 != 0.0 || base.a3 != 0.0)
        val k2 = if (keep) base!!.a2 else 0.0
        val k3 = if (keep) base!!.a3 else 0.0
        val fixedAt = { ch: Double -> ch * ch * (k2 + k3 * ch) }
        val fixedSlope = { ch: Double -> ch * (2 * k2 + 3 * k3 * ch) }
        val y = DoubleArray(points.size) { points[it].energyKeV - fixedAt(points[it].channel) }
        if (points.any { !it.channel.isFinite() || !it.channelSigma.isFinite() || !it.energyKeV.isFinite() || !it.systematicKeV.isFinite() }) return null
        if (points.size < m || channels < 2) return null
        if (points.map { it.channel }.distinct().size < m) return null
        val coef = DoubleArray(m)
        // Start from the unweighted fit.
        var weights = DoubleArray(points.size) { 1.0 }
        repeat(4) {
            val (c, _) = weightedPoly(points, y, weights, m) ?: return null
            for (i in 0 until m) coef[i] = c[i]
            weights = DoubleArray(points.size) { i ->
                val p = points[i]
                var slope = fixedSlope(p.channel)
                var pw = 1.0
                for (k in 1 until m) { slope += k * coef[k] * pw; pw *= p.channel }
                val s = abs(slope * p.channelSigma)
                val sys = systematicKeV(p.energyKeV, p.systematicKeV)
                1.0 / (s * s + sys * sys)
            }
        }
        val (finalCoef, finalCov) = weightedPoly(points, y, weights, m) ?: return null
        for (i in 0 until m) coef[i] = finalCoef[i]
        if (coef.any { !it.isFinite() } || finalCov.any { !it.isFinite() }) return null
        val cal = EnergyCalibration(coef[0], coef[1], if (m > 2) coef[2] else k2, k3)

        val residuals = points.mapIndexed { i, p ->
            val fitted = cal.energyKeV(p.channel)
            val r = p.energyKeV - fitted
            PointResidual(p, fitted, r, r * sqrt(weights[i]), 1.0 / sqrt(weights[i]))
        }
        val chi2 = residuals.sumOf { it.residualSigmas * it.residualSigmas }
        val ndf = points.size - m
        val scale = if (ndf > 0) max(1.0, chi2 / ndf) else 1.0
        val sigma = (0 until 3).map { i -> if (i < m) sqrt(max(finalCov[i * m + i], 0.0) * scale) else 0.0 }
        val mean = points.map { it.energyKeV }.average()
        val ssTot = points.sumOf { (it.energyKeV - mean) * (it.energyKeV - mean) }
        val ssRes = residuals.sumOf { it.residualKeV * it.residualKeV }
        val r2 = if (ssTot > 0) 1 - ssRes / ssTot else 1.0
        val rms = sqrt(ssRes / points.size)

        val cov = List(m * m) { finalCov[it] * scale }
        val result = CalibrationFit(degree, cal, sigma, residuals, r2, chi2, ndf, rms, emptySet(), cov, if (keep) FitKept.CURVATURE else FitKept.NOTHING)

        val warnings = LinkedHashSet<FitWarning>()
        if (ndf < 1) warnings += FitWarning.FEW_POINTS
        val fullScale = cal.energyKeV(channels - 1.0) - cal.energyKeV(0.0)
        val span = points.maxOf { it.energyKeV } - points.minOf { it.energyKeV }
        if (fullScale > 0 && span < 0.3 * fullScale) warnings += FitWarning.NARROW_RANGE
        if (extrapolationUncertain(result, points, channels)) warnings += FitWarning.NARROW_RANGE
        // A badly placed marker has a wide position error, which would excuse its own residual: 3 % off at 150 keV
        // or more is wrong whatever the stated uncertainty.
        if (residuals.any {
                abs(it.residualKeV) > max(4 * it.energySigmaKeV, 0.005 * it.point.energyKeV) ||
                    (it.point.energyKeV >= 150.0 && abs(it.residualKeV) > 0.03 * it.point.energyKeV)
            }
        ) {
            warnings += FitWarning.LARGE_RESIDUAL
        }
        if (ndf >= 1 && chi2 / ndf > 5) warnings += FitWarning.HIGH_CHI2
        if (!isIncreasing(cal, channels)) warnings += FitWarning.NOT_MONOTONIC
        if (!plausibleOffset(cal)) warnings += FitWarning.IMPLAUSIBLE_OFFSET
        return result.copy(warnings = warnings)
    }

    /**
     * One peak: the gain is the only free parameter. `E(ch) = a0 + g·(a1·ch + a2·ch² + a3·ch³)` with the base
     * calibration's coefficients, i.e. a pure gain change (temperature, high voltage) that keeps the offset and the shape
     * of the curve. Returns null when the peak is at channel 0 or below, or the base calibration does not predict a
     * positive energy there.
     */
    fun fitGainOnly(point: CalibrationPoint, base: EnergyCalibration, channels: Int): CalibrationFit? {
        if (!point.channel.isFinite() || !point.channelSigma.isFinite() || !point.energyKeV.isFinite() || !point.systematicKeV.isFinite() || channels < 2) return null
        val ch = point.channel
        val scalable = base.energyKeV(ch) - base.a0
        if (ch <= 0.0 || scalable <= 0.0) return null
        val gain = (point.energyKeV - base.a0) / scalable
        if (!gain.isFinite() || gain <= 0.0) return null
        val cal = EnergyCalibration(base.a0, base.a1 * gain, base.a2 * gain, base.a3 * gain)
        val sigmaE = sqrt((cal.keVPerChannel(ch) * point.channelSigma).let { it * it } + systematicKeV(point.energyKeV, point.systematicKeV).let { it * it })
        val sigmaGain = sigmaE / scalable
        val curved = base.a2 != 0.0 || base.a3 != 0.0
        val degree = if (curved) FitDegree.QUADRATIC else FitDegree.LINEAR
        val m = degree.degree + 1
        // Every fitted coefficient moves with the one gain: perfectly correlated, σᵢ = |cᵢ|·σ_g (a3 of a cubic is not carried here).
        val v = listOf(0.0, base.a1, base.a2).take(m)
        val cov = List(m * m) { v[it / m] * v[it % m] * sigmaGain * sigmaGain }
        val sigma = (0 until 3).map { if (it < m) abs(v[it]) * sigmaGain else 0.0 }
        val residual = PointResidual(point, cal.energyKeV(ch), point.energyKeV - cal.energyKeV(ch), 0.0, sigmaE)
        val result = CalibrationFit(degree, cal, sigma, listOf(residual), 1.0, 0.0, 0, 0.0, emptySet(), cov, FitKept.GAIN_ONLY)
        val warnings = linkedSetOf(FitWarning.FEW_POINTS, FitWarning.NARROW_RANGE)
        if (!isIncreasing(cal, channels)) warnings += FitWarning.NOT_MONOTONIC
        if (!plausibleOffset(cal)) warnings += FitWarning.IMPLAUSIBLE_OFFSET
        return result.copy(warnings = warnings)
    }

    /**
     * Whether, between the spectrum's first usable channel (≥ 30 keV, below that a scintillator's threshold) and
     * its last channel but outside the peaks, the propagated 1σ of the energy exceeds
     * max(2 keV, [EXTRAPOLATION_FRACTION] · E).
     */
    private fun extrapolationUncertain(fit: CalibrationFit, points: List<CalibrationPoint>, channels: Int): Boolean {
        val cal = fit.calibration
        val lowCh = points.minOf { it.channel }
        val highCh = points.maxOf { it.channel }
        val start = (cal.channel(30.0) ?: 0.0).coerceIn(0.0, channels - 1.0)
        val probes = listOf(start, (start + lowCh) / 2, (highCh + channels - 1.0) / 2, channels - 1.0)
            .filter { it < lowCh || it > highCh }
        return probes.any { ch ->
            val e = cal.energyKeV(ch)
            val s = fit.energySigmaKeV(ch)
            s.isFinite() && e > 0 && s > max(2.0, EXTRAPOLATION_FRACTION * e)
        }
    }

    /** Whether `E(ch)` strictly increases over `0..channels-1` (cubic terms included, see [EnergyCalibration.isIncreasing]). */
    fun isIncreasing(cal: EnergyCalibration, channels: Int): Boolean = cal.isIncreasing(channels)

    /** `E = Σ cᵢ chⁱ` by weighted normal equations; returns coefficients and the covariance matrix `(XᵀWX)⁻¹` (row-major m×m). */
    private fun weightedPoly(points: List<CalibrationPoint>, y: DoubleArray, w: DoubleArray, m: Int): Pair<DoubleArray, DoubleArray>? {
        // Centre and scale the channel to keep the normal matrix well conditioned, then map back.
        val c0 = points.map { it.channel }.average()
        val sc = max(points.maxOf { abs(it.channel - c0) }, 1.0)
        val a = DoubleArray(m * m)
        val b = DoubleArray(m)
        for ((idx, p) in points.withIndex()) {
            val t = (p.channel - c0) / sc
            val basis = DoubleArray(m).also { var pw = 1.0; for (k in 0 until m) { it[k] = pw; pw *= t } }
            for (i in 0 until m) {
                b[i] += w[idx] * basis[i] * y[idx]
                for (j in 0 until m) a[i * m + j] += w[idx] * basis[i] * basis[j]
            }
        }
        val inv = invert(a, m) ?: return null
        val d = DoubleArray(m) { i -> (0 until m).sumOf { j -> inv[i * m + j] * b[j] } } // coefficients in t
        // t = (ch − c0)/sc → polynomial in ch. Transformation matrix T: ch^i coefficient from t^k terms.
        val tm = DoubleArray(m * m) // c = T·d  (c_i = Σ_k T[i][k] d_k)
        for (k in 0 until m) {
            // (ch − c0)^k / sc^k expanded: Σ_i binom(k,i) ch^i (−c0)^(k−i) / sc^k
            for (i in 0..k) tm[i * m + k] += binom(k, i) * pow(-c0, k - i) / pow(sc, k)
        }
        val coef = DoubleArray(m) { i -> (0 until m).sumOf { k -> tm[i * m + k] * d[k] } }
        // cov_c = T·inv·Tᵀ
        val tmp = DoubleArray(m * m)
        for (i in 0 until m) for (j in 0 until m) tmp[i * m + j] = (0 until m).sumOf { k -> tm[i * m + k] * inv[k * m + j] }
        val cov = DoubleArray(m * m)
        for (i in 0 until m) for (j in 0 until m) cov[i * m + j] = (0 until m).sumOf { k -> tmp[i * m + k] * tm[j * m + k] }
        return coef to cov
    }

    private fun pow(x: Double, n: Int): Double { var r = 1.0; repeat(n) { r *= x }; return r }
    private fun binom(n: Int, k: Int): Double = when { k == 0 || k == n -> 1.0; n == 2 && k == 1 -> 2.0; else -> 1.0 }

    private fun invert(a: DoubleArray, m: Int): DoubleArray? {
        val aug = Array(m) { r -> DoubleArray(2 * m) { c -> if (c < m) a[r * m + c] else if (c - m == r) 1.0 else 0.0 } }
        for (c in 0 until m) {
            var piv = c
            for (r in c + 1 until m) if (abs(aug[r][c]) > abs(aug[piv][c])) piv = r
            if (abs(aug[piv][c]) < 1e-14) return null
            val t = aug[c]; aug[c] = aug[piv]; aug[piv] = t
            val d = aug[c][c]
            for (k in 0 until 2 * m) aug[c][k] /= d
            for (r in 0 until m) if (r != c) {
                val f = aug[r][c]
                if (f != 0.0) for (k in 0 until 2 * m) aug[r][k] -= f * aug[c][k]
            }
        }
        return DoubleArray(m * m) { aug[it / m][m + it % m] }
    }
}

/** Resolution helper for UI: FWHM of the model at [energyKeV]. */
fun EnergyResolution.fwhmChannels(cal: EnergyCalibration, energyKeV: Double): Double? {
    val ch = cal.channel(energyKeV) ?: return null
    val k = cal.keVPerChannel(ch)
    return if (k > 0) fwhmKeV(energyKeV) / k else null
}
