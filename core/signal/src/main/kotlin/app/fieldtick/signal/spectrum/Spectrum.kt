package app.fieldtick.signal.spectrum

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Energy calibration `E(x) = a0 + a1·x + a2·x² + a3·x³` (keV) in FieldTick's **internal** convention: channel `i`'s
 * counts are centred at `x = i` (so a peak's centroid from [PeakFit] goes straight in). `a3` is 0 for the quadratic
 * calibrations of most detectors (the KC761 reports a cubic).
 *
 * Coefficients as detectors report them, as they are stored (Room `spectra`, `energy-calibration.json`) and as every
 * export writes them follow the **lower-edge** convention of ANSI N42.42 (`C` the channel position, "the first channel
 * starts at 0.0"), which SpecUtils/InterSpec and radiacode-tools also apply to RadiaCode coefficients: there channel `i`
 * spans `[i, i+1)` and its centre is at `i + ½`. Convert with [fromStored] / [toStored] at those boundaries, never
 * with the raw constructor. See docs/design/SPECTRUM_ANALYSIS.md, "Channel convention".
 */
data class EnergyCalibration(val a0: Double, val a1: Double, val a2: Double, val a3: Double = 0.0) {
    init {
        require(a0.isFinite() && a1.isFinite() && a2.isFinite() && a3.isFinite()) { "non-finite calibration" }
    }

    /** Energy (keV) at a (fractional) channel. */
    fun energyKeV(channel: Double): Double = a0 + channel * (a1 + channel * (a2 + channel * a3))

    fun energyKeV(channel: Int): Double = energyKeV(channel.toDouble())

    /** keV per channel at [channel] (derivative). */
    fun keVPerChannel(channel: Double): Double = a1 + channel * (2 * a2 + 3 * a3 * channel)

    /**
     * True for the "uncalibrated" marker the audio-input driver reports: stored coefficients `[0, 1]`, "energy = channel
     * number" (here `a0 = ½` in the channel-centre convention). Such a spectrum has no keV axis; nothing may treat its
     * numbers as energies (no isotope hints, no keV labels, no keV in exports) until the Energy calibration is run.
     */
    val isChannelScale: Boolean get() = a3 == 0.0 && a2 == 0.0 && abs(a1 - 1.0) < 1e-9 && abs(a0 - 0.5) < 1e-9

    /** Polynomial degree that is actually used (3 only with a non-zero a3). */
    val degree: Int get() = if (a3 != 0.0) 3 else if (a2 != 0.0) 2 else 1

    /** Coefficients a0..a3 in this (internal, channel-centre) convention; a3 only when non-zero. */
    val coefficients: List<Double> get() = if (a3 != 0.0) listOf(a0, a1, a2, a3) else listOf(a0, a1, a2)

    /**
     * Whether `E` strictly increases over channels `0..channels-1`: the derivative is positive at both ends and,
     * for a cubic, at its own extremum `x = −a2 / (3·a3)` when that lies inside.
     */
    fun isIncreasing(channels: Int): Boolean {
        val last = (channels - 1).toDouble().coerceAtLeast(0.0)
        if (keVPerChannel(0.0) <= 0.0 || keVPerChannel(last) <= 0.0) return false
        if (a3 != 0.0) {
            val x = -a2 / (3 * a3)
            if (x > 0.0 && x < last && keVPerChannel(x) <= 0.0) return false
        }
        return true
    }

    /**
     * Fractional channel for [energyKeV], on the increasing branch of the calibration, or null if the
     * calibration never reaches that energy (or is not increasing there).
     */
    fun channel(energyKeV: Double): Double? {
        if (a3 != 0.0) return cubicChannel(energyKeV)
        val c = a0 - energyKeV
        if (abs(a2) < 1e-12) {
            if (a1 <= 0.0) return null
            return -c / a1
        }
        val disc = a1 * a1 - 4 * a2 * c
        if (disc < 0) return null
        val sq = sqrt(disc)
        // Numerically stable roots.
        val q = -0.5 * (a1 + if (a1 >= 0) sq else -sq)
        val r1 = q / a2
        val r2 = if (q != 0.0) c / q else r1
        // Keep the root where the calibration is increasing.
        return listOf(r1, r2).filter { keVPerChannel(it) > 0 }.minByOrNull { abs(it) }
    }

    /** Cubic: bisection on each increasing stretch between the derivative's roots; the root nearest channel 0. */
    private fun cubicChannel(energyKeV: Double): Double? {
        // dE/dx = a1 + 2·a2·x + 3·a3·x² = 0
        val qa = 3 * a3
        val qb = 2 * a2
        val disc = qb * qb - 4 * qa * a1
        val stationary = if (disc <= 0) emptyList() else {
            val sq = sqrt(disc)
            listOf((-qb - sq) / (2 * qa), (-qb + sq) / (2 * qa)).sorted()
        }
        val bounds = listOf(-CUBIC_SEARCH) + stationary.filter { it > -CUBIC_SEARCH && it < CUBIC_SEARCH } + listOf(CUBIC_SEARCH)
        val roots = ArrayList<Double>(2)
        for (k in 0 until bounds.size - 1) {
            var lo = bounds[k]
            var hi = bounds[k + 1]
            if (keVPerChannel((lo + hi) / 2) <= 0.0) continue
            if (energyKeV(lo) > energyKeV || energyKeV(hi) < energyKeV) continue
            for (iteration in 0 until 200) {
                val mid = (lo + hi) / 2
                if (energyKeV(mid) < energyKeV) lo = mid else hi = mid
                if (hi - lo <= 1e-10 * max(1.0, abs(mid))) break
            }
            roots += (lo + hi) / 2
        }
        return roots.minByOrNull { abs(it) }
    }

    /**
     * These internal (channel-centre) coefficients in the stored lower-edge convention: `e(x) = c(x − ½)`. Three
     * values for a quadratic or linear calibration, four with a non-zero a3.
     */
    fun toStored(): List<Double> = shift(coefficients, -0.5)

    companion object {
        /** Typical RC-110 calibration (≈ 3 keV/channel, ~3 MeV full scale), for tests/demo. */
        val TYPICAL = EnergyCalibration(-6.0, 2.95, 2.0e-5)

        /** Searched channel range of the cubic inverse (far beyond any real spectrum). */
        private const val CUBIC_SEARCH = 1.0e7

        /**
         * The internal (channel-centre) calibration for coefficients a0, a1, a2 (, a3) in the stored lower-edge
         * convention (detector, database, exports): `c(x) = e(x + ½)`. Missing terms are 0.
         */
        fun fromStored(coefficients: List<Double>): EnergyCalibration {
            val c = shift(coefficients.take(4), 0.5)
            return EnergyCalibration(c.getOrElse(0) { 0.0 }, c.getOrElse(1) { 0.0 }, c.getOrElse(2) { 0.0 }, c.getOrElse(3) { 0.0 })
        }

        fun fromStored(a0: Double, a1: Double, a2: Double, a3: Double = 0.0): EnergyCalibration =
            fromStored(listOf(a0, a1, a2, a3))

        /**
         * Coefficients of `p(x + h)` for `p(x) = Σ cᵢ·xⁱ` (exact for any degree, binomial expansion). Trailing zero
         * terms above x² are dropped, so a quadratic stays three values.
         */
        fun shift(coefficients: List<Double>, h: Double): List<Double> {
            val n = coefficients.size
            val out = DoubleArray(n)
            for (k in 0 until n) {
                // c_k contributes c_k · C(k, j) · h^(k−j) to x^j.
                var binom = 1.0
                for (j in k downTo 0) {
                    out[j] += coefficients[k] * binom * Math.pow(h, (k - j).toDouble())
                    binom = binom * j / (k - j + 1)
                }
            }
            val list = out.toList()
            return if (list.size > 3 && list.drop(3).all { it == 0.0 }) list.take(3) else list
        }

        /**
         * The linear map of [shift] as a matrix `M` (row j = new coefficient j, column k = old coefficient k), for
         * propagating a coefficient covariance: `Σ' = M·Σ·Mᵀ`.
         */
        fun shiftMatrix(size: Int, h: Double): Array<DoubleArray> = Array(size) { j ->
            DoubleArray(size) { k -> if (k < j) 0.0 else binomial(k, j) * Math.pow(h, (k - j).toDouble()) }
        }

        private fun binomial(n: Int, k: Int): Double {
            var r = 1.0
            for (i in 1..k) r = r * (n - k + i) / i
            return r
        }
    }
}

/**
 * Energy resolution model: absolute FWHM grows as √E, i.e. `FWHM(E) = r·662·√(E/662)` keV with
 * `r = fwhmAt662` (8.4 % for the RC-110's CsI(Tl)). Relative resolution therefore falls as 1/√E.
 */
data class EnergyResolution(val fwhmAt662: Double = 0.084) {
    fun fwhmKeV(energyKeV: Double): Double = fwhmAt662 * 662.0 * sqrt(max(energyKeV, 1.0) / 662.0)

    fun sigmaKeV(energyKeV: Double): Double = fwhmKeV(energyKeV) / 2.3548
}

/**
 * A spectrum ready for analysis: per-channel counts with their variances (so background-subtracted
 * spectra keep correct uncertainties), the live time and the calibration.
 */
class SpectrumData(
    val counts: DoubleArray,
    val variance: DoubleArray,
    val liveTimeS: Double,
    val calibration: EnergyCalibration,
) {
    init {
        require(counts.size == variance.size) { "counts/variance size mismatch" }
        require(counts.isNotEmpty()) { "empty spectrum" }
    }

    val channels: Int get() = counts.size
    val minEnergyKeV: Double get() = calibration.energyKeV(0)
    val maxEnergyKeV: Double get() = calibration.energyKeV(channels - 1)
    val totalCounts: Double get() = counts.sum()

    /** The calibration is the "energy = channel number" marker: this spectrum has no energy scale (see [EnergyCalibration.isChannelScale]). */
    val isUncalibrated: Boolean get() = calibration.isChannelScale

    /** Range of channels whose centres lie in `[loKeV, hiKeV]`, or null if empty / outside the spectrum. */
    fun channelRange(loKeV: Double, hiKeV: Double): IntRange? {
        if (loKeV < minEnergyKeV || hiKeV > maxEnergyKeV || hiKeV <= loKeV) return null
        val lo = calibration.channel(loKeV) ?: return null
        val hi = calibration.channel(hiKeV) ?: return null
        val a = ceil(lo).toInt().coerceAtLeast(0)
        val b = floor(hi).toInt().coerceAtMost(channels - 1)
        return if (b >= a) a..b else null
    }

    /**
     * This spectrum minus [background] scaled by live time (`liveTime / background.liveTime`). Channel
     * variances add (`var + scale²·var_bg`). Both spectra must have the same channel count; the
     * calibration of this spectrum is kept (differences in calibration are ignored).
     */
    fun subtractBackground(background: SpectrumData): SpectrumData {
        require(background.channels == channels) { "channel count mismatch" }
        require(background.liveTimeS > 0 && liveTimeS > 0) { "live time must be > 0" }
        val k = liveTimeS / background.liveTimeS
        return SpectrumData(
            DoubleArray(channels) { counts[it] - k * background.counts[it] },
            DoubleArray(channels) { variance[it] + k * k * background.variance[it] },
            liveTimeS,
            calibration,
        )
    }

    companion object {
        /**
         * From raw counts (Poisson variance = counts) with a calibration in the *internal* channel-centre convention.
         * For detector or stored coefficients use [EnergyCalibration.fromStored].
         */
        fun fromCounts(counts: LongArray, liveTimeS: Double, a0: Double, a1: Double, a2: Double): SpectrumData =
            fromCounts(counts, liveTimeS, EnergyCalibration(a0, a1, a2))

        fun fromCounts(counts: LongArray, liveTimeS: Double, calibration: EnergyCalibration): SpectrumData =
            SpectrumData(
                DoubleArray(counts.size) { counts[it].toDouble() },
                DoubleArray(counts.size) { max(counts[it], 0L).toDouble() },
                liveTimeS,
                calibration,
            )
    }
}
