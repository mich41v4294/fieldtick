package app.fieldtick.signal.spectrum

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Quadratic energy calibration `E(ch) = a0 + a1·ch + a2·ch²` (keV), as reported by the RadiaCode.
 * Channel `i` is centred at `i`.
 */
data class EnergyCalibration(val a0: Double, val a1: Double, val a2: Double) {
    init {
        require(a0.isFinite() && a1.isFinite() && a2.isFinite()) { "non-finite calibration" }
    }

    /** Energy (keV) at a (fractional) channel. */
    fun energyKeV(channel: Double): Double = a0 + a1 * channel + a2 * channel * channel

    fun energyKeV(channel: Int): Double = energyKeV(channel.toDouble())

    /** keV per channel at [channel] (derivative). */
    fun keVPerChannel(channel: Double): Double = a1 + 2 * a2 * channel

    /**
     * Fractional channel for [energyKeV], on the increasing branch of the calibration, or null if the
     * calibration never reaches that energy (or is not increasing there).
     */
    fun channel(energyKeV: Double): Double? {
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

    companion object {
        /** Typical RC-110 calibration (≈ 3 keV/channel, ~3 MeV full scale), for tests/demo. */
        val TYPICAL = EnergyCalibration(-6.0, 2.95, 2.0e-5)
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
        /** From raw device counts (Poisson variance = counts). */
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
