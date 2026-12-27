package app.fieldtick.signal.spectrum

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Standard three-window ("K/U/Th", IAEA TRS-323/-433 style) concentration estimate. INDICATIVE only: the results
 * are *equivalent* concentrations (eU, eTh assume secular equilibrium), valid only in the measurement geometry the
 * sensitivities were calibrated for, and a small scintillator needs long counting times.
 *
 * Windows are fixed and *gross* (no local continuum subtraction): K-40 1370–1570 keV, Bi-214 1660–1860 keV,
 * Tl-208 2410–2810 keV. Stripping ratios only mean something when calibration and estimation use the very same
 * windows, so both go through [KuthWindows.rates].
 */
object KuthWindows {
    val K = 1370.0..1570.0
    val U = 1660.0..1860.0
    val TH = 2410.0..2810.0

    /** Net window count rates (cps, order K, U, Th) of a measurement after live-time-scaled background. */
    class Rates(val cps: DoubleArray, val variance: DoubleArray) {
        init { require(cps.size == 3 && variance.size == 3) }
    }

    /**
     * Gross counts in the three windows of [spectrum] minus [background] (each divided by its own live time);
     * variance = Poisson of both. Null when the background is missing / incompatible or a window lies outside the
     * calibrated range — without a background the numbers would be meaningless.
     */
    fun rates(spectrum: SpectrumData, background: SpectrumData?): Rates? {
        if (background == null || background.channels != spectrum.channels) return null
        if (spectrum.isUncalibrated) return null // no energy scale, no K/U/Th windows
        if (spectrum.liveTimeS <= 0 || background.liveTimeS <= 0) return null
        val cps = DoubleArray(3)
        val v = DoubleArray(3)
        for ((i, w) in listOf(K, U, TH).withIndex()) {
            val r = spectrum.channelRange(w.start, w.endInclusive) ?: return null
            val rb = background.channelRange(w.start, w.endInclusive) ?: return null
            cps[i] = r.sumOf { spectrum.counts[it] } / spectrum.liveTimeS - rb.sumOf { background.counts[it] } / background.liveTimeS
            v[i] = r.sumOf { spectrum.variance[it] } / (spectrum.liveTimeS * spectrum.liveTimeS) +
                rb.sumOf { background.variance[it] } / (background.liveTimeS * background.liveTimeS)
        }
        return Rates(cps, v)
    }
}

/** Where a sensitivity matrix comes from. */
enum class KuthCalibrationKind { USER_REFERENCE, ROUGH_DEFAULT }

/** Measurement geometry a calibration is valid for (users pick the one they calibrated in). */
enum class KuthGeometry { GROUND_2PI, SAMPLE_CONTACT, SAMPLE_BOX }

/** One reference sample: window rates measured on it and its known concentrations. */
data class KuthReference(
    val rates: DoubleArray,
    val variance: DoubleArray,
    val kPercent: Double,
    val uPpm: Double,
    val thPpm: Double,
    val label: String = "",
) {
    /** Compact one-line form for preferences: `label|k|u|th|r0,r1,r2|v0,v1,v2`. */
    fun encode(): String = listOf(
        label.replace('|', ' ').replace('\n', ' '), kPercent, uPpm, thPpm,
        rates.joinToString(","), variance.joinToString(","),
    ).joinToString("|")

    companion object {
        fun decode(line: String): KuthReference? {
            val p = line.split('|')
            if (p.size != 6) return null
            val r = p[4].split(',').mapNotNull { it.toDoubleOrNull() }
            val v = p[5].split(',').mapNotNull { it.toDoubleOrNull() }
            val c = p.subList(1, 4).map { it.toDoubleOrNull() ?: return null }
            if (r.size != 3 || v.size != 3) return null
            return KuthReference(r.toDoubleArray(), v.toDoubleArray(), c[0], c[1], c[2], p[0])
        }

        fun encodeAll(refs: List<KuthReference>): String = refs.joinToString("\n") { it.encode() }
        fun decodeAll(text: String?): List<KuthReference> = text.orEmpty().lines().mapNotNull { if (it.isBlank()) null else decode(it) }
    }
}

/** Estimated concentrations with 1σ and covariance (order K %, eU ppm, eTh ppm). */
data class KuthResult(
    val kPercent: Double,
    val uPpm: Double,
    val thPpm: Double,
    val kSigma: Double,
    val uSigma: Double,
    val thSigma: Double,
    /** Full 3×3 covariance of (K, eU, eTh). */
    val covariance: Array<DoubleArray>,
    val calibration: KuthCalibrationKind,
    val geometry: KuthGeometry,
) {
    /** eU/eTh when eTh is positive at ≥ 2σ, else null. */
    val uToTh: Double? get() = if (thPpm > 2 * thSigma && thPpm > 0) uPpm / thPpm else null

    /** 1σ of eU/eTh including the U–Th covariance (first-order propagation); null when eU ≤ 0 or no ratio. */
    val uToThSigma: Double?
        get() {
            val r = uToTh ?: return null
            if (uPpm <= 0) return null
            val rel = covariance[1][1] / (uPpm * uPpm) + covariance[2][2] / (thPpm * thPpm) - 2 * covariance[1][2] / (uPpm * thPpm)
            return abs(r) * sqrt(max(rel, 0.0))
        }

    /** True when the value is at least 2σ above zero. */
    fun significant(value: Double, sigma: Double): Boolean = value > 2 * sigma

    /** Upper limit (95 %, one-sided, 1.645σ above the estimate floored at 0) for a non-significant value. */
    fun upperLimit(value: Double, sigma: Double): Double = max(value, 0.0) + Currie.K * sigma
}

/**
 * Sensitivity matrix `M` (3×3): window count rate (cps) = `M · (K %, eU ppm, eTh ppm)`. Row order K, U, Th window;
 * column order K, U, Th source. The classic stripping ratios are ratios of its entries ([alpha], [beta], [gamma]).
 *
 * Solving `c = M⁻¹ n` with `Cov(c) = M⁻¹ Σₙ M⁻ᵀ` carries only the *counting* uncertainty of the sample; the
 * uncertainty of `M` itself (reference-sample statistics, geometry mismatch) is not included — which is why
 * results are labelled indicative.
 */
class KuthSensitivity(
    val m: Array<DoubleArray>,
    val kind: KuthCalibrationKind,
    val geometry: KuthGeometry,
    /** Number of reference samples (0 for defaults). */
    val references: Int = 0,
) {
    init {
        require(m.size == 3 && m.all { it.size == 3 && it.all(Double::isFinite) }) { "3x3 matrix required" }
    }

    /** Th→U window ratio: U-window rate per Th-window rate of a pure thorium source. */
    val alpha: Double get() = m[1][2] / m[2][2]

    /** Th→K window ratio. */
    val beta: Double get() = m[0][2] / m[2][2]

    /** U→K window ratio. */
    val gamma: Double get() = m[0][1] / m[1][1]

    /** Concentrations for [rates]; null when `M` is singular. */
    fun solve(rates: KuthWindows.Rates): KuthResult? {
        val inv = IsotopeClassifier.invert(m) ?: return null
        val c = DoubleArray(3) { i -> (0 until 3).sumOf { j -> inv[i][j] * rates.cps[j] } }
        val cov = Array(3) { i -> DoubleArray(3) { j -> (0 until 3).sumOf { l -> inv[i][l] * rates.variance[l] * inv[j][l] } } }
        return KuthResult(c[0], c[1], c[2], sqrt(cov[0][0]), sqrt(cov[1][1]), sqrt(cov[2][2]), cov, kind, geometry)
    }

    companion object {
        /**
         * From sensitivities (cps per unit) and stripping ratios: `M = [[S_K, γ·S_U, β·S_Th], [0, S_U, α·S_Th],
         * [0, a·S_U, S_Th]]` (`a` = U→Th "reverse" stripping; K and Th sources do not feed the windows above them).
         */
        fun fromStripping(
            sK: Double, sU: Double, sTh: Double,
            alpha: Double, beta: Double, gamma: Double, a: Double = 0.0,
            kind: KuthCalibrationKind = KuthCalibrationKind.USER_REFERENCE,
            geometry: KuthGeometry = KuthGeometry.GROUND_2PI,
        ) = KuthSensitivity(
            arrayOf(
                doubleArrayOf(sK, gamma * sU, beta * sTh),
                doubleArrayOf(0.0, sU, alpha * sTh),
                doubleArrayOf(0.0, a * sU, sTh),
            ),
            kind, geometry,
        )

        /**
         * Least-squares `M` from reference samples (needs ≥ 3 with independent compositions, e.g. a K pad, a U pad
         * and a Th pad, which each give one column): `M = N Cᵀ (C Cᵀ)⁻¹` with `N` the 3×s rates and `C` the 3×s
         * concentrations. Weights are equal (samples should be counted long enough that Poisson noise is small).
         * Null when the references don't determine `M` or the result isn't invertible.
         */
        fun fromReferences(refs: List<KuthReference>, geometry: KuthGeometry = KuthGeometry.GROUND_2PI): KuthSensitivity? {
            if (refs.size < 3) return null
            val cct = Array(3) { DoubleArray(3) }
            val nct = Array(3) { DoubleArray(3) }
            for (r in refs) {
                val c = doubleArrayOf(r.kPercent, r.uPpm, r.thPpm)
                for (i in 0 until 3) for (j in 0 until 3) {
                    cct[i][j] += c[i] * c[j]
                    nct[i][j] += r.rates[i] * c[j]
                }
            }
            val inv = IsotopeClassifier.invert(cct) ?: return null
            val mm = Array(3) { i -> DoubleArray(3) { j -> (0 until 3).sumOf { l -> nct[i][l] * inv[l][j] } } }
            val sens = KuthSensitivity(mm, KuthCalibrationKind.USER_REFERENCE, geometry, refs.size)
            return if (IsotopeClassifier.invert(mm) == null) null else sens
        }
    }
}

/**
 * Rough built-in sensitivities used until the user calibrates on reference samples. **Rough**: an
 * order-of-magnitude estimate (factor 2 or worse) for ground geometry (2π, detector ~1 m above flat ground).
 *
 * Origin of the numbers: IAEA TRS-323 dose-rate conversion (13.0 nGy/h per %K, 5.7 nGy/h per ppm eU, 2.5 nGy/h per
 * ppm eTh) times the RC-110 family's nominal total sensitivity of ~30 cps per µSv/h times the fraction of the count
 * rate expected in each window (≈ 6 %, 2.5 %, 4 % for pure K, U, Th ground) gives S_K ≈ 0.023 cps/%K, S_U ≈ 0.004
 * cps/ppm, S_Th ≈ 0.003 cps/ppm; stripping ratios α = 0.30, β = 0.40, γ = 0.75, a = 0.05 are typical orders for
 * scintillation gamma spectrometers. Nothing here is measured on a specific unit.
 */
object KuthDefaults {
    /** Only the RC-110 / RC-103 crystal class (≈ 3 cm³ CsI(Tl)) has a default; null otherwise. */
    fun forModel(model: String?): KuthSensitivity? {
        val m = model?.uppercase().orEmpty()
        if (!(m.contains("110") || m.contains("103"))) return null
        return roughGround()
    }

    fun roughGround(): KuthSensitivity = KuthSensitivity.fromStripping(
        sK = 0.023, sU = 0.0040, sTh = 0.0030,
        alpha = 0.30, beta = 0.40, gamma = 0.75, a = 0.05,
        kind = KuthCalibrationKind.ROUGH_DEFAULT, geometry = KuthGeometry.GROUND_2PI,
    )
}
