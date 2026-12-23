package app.fieldtick.signal.spectrum

import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Net counts in an energy window after linear continuum subtraction. */
data class RoiResult(
    val loKeV: Double,
    val hiKeV: Double,
    /** False when the window (or both side bands) lies outside the calibrated range; all numbers are then 0. */
    val available: Boolean,
    val gross: Double,
    val continuum: Double,
    val net: Double,
    val netSigma: Double,
) {
    /** net / σ, 0 when unavailable. */
    val significance: Double get() = if (available && netSigma > 0) net / netSigma else 0.0

    /** Net count rate, using the spectrum live time. */
    fun netCps(liveTimeS: Double): Double = if (liveTimeS > 0) net / liveTimeS else 0.0

    companion object {
        fun unavailable(lo: Double, hi: Double) = RoiResult(lo, hi, false, 0.0, 0.0, 0.0, 0.0)
    }
}

/** An energy window with the side bands used to estimate the continuum below it. */
data class RoiSpec(
    val loKeV: Double,
    val hiKeV: Double,
    val leftBand: ClosedFloatingPointRange<Double>?,
    val rightBand: ClosedFloatingPointRange<Double>?,
)

/** Region-of-interest maths. */
object RoiAnalysis {

    /**
     * Net counts in `[loKeV, hiKeV]`. The continuum is the straight line through the mean counts/channel of
     * the two side bands (or flat, if only one band is inside the spectrum). Default side bands are adjacent
     * and as wide as half the FWHM at the window edge (≥ 3 channels).
     *
     * [systematicFraction] adds `(f·continuum)²` to the variance for continuum-shape error (curved continua).
     */
    fun net(
        spectrum: SpectrumData,
        loKeV: Double,
        hiKeV: Double,
        resolution: EnergyResolution = EnergyResolution(),
        systematicFraction: Double = 0.0,
    ): RoiResult = net(spectrum, defaultSpec(spectrum, loKeV, hiKeV, resolution), systematicFraction)

    /** Net counts for an explicit [spec]. */
    fun net(spectrum: SpectrumData, spec: RoiSpec, systematicFraction: Double = 0.0): RoiResult {
        val bin = spectrum.channelRange(spec.loKeV, spec.hiKeV) ?: return RoiResult.unavailable(spec.loKeV, spec.hiKeV)
        val left = spec.leftBand?.let { spectrum.channelRange(it.start, it.endInclusive) }
        val right = spec.rightBand?.let { spectrum.channelRange(it.start, it.endInclusive) }
        if (left == null && right == null) return RoiResult.unavailable(spec.loKeV, spec.hiKeV)
        val op = Operator(bin, left, right)
        val gross = bin.sumOf { spectrum.counts[it] }
        val grossVar = bin.sumOf { spectrum.variance[it] }
        val (cont, contVar) = op.continuum(spectrum.counts, spectrum.variance)
        val sys = systematicFraction * cont
        val variance = max(grossVar + contVar + sys * sys, 0.0)
        return RoiResult(spec.loKeV, spec.hiKeV, true, gross, cont, gross - cont, sqrt(variance))
    }

    internal fun defaultSpec(spectrum: SpectrumData, loKeV: Double, hiKeV: Double, resolution: EnergyResolution): RoiSpec {
        val minBand = 3 * spectrum.calibration.keVPerChannel(spectrum.calibration.channel(loKeV) ?: 0.0)
        val wl = max(resolution.fwhmKeV(loKeV) / 2, minBand)
        val wr = max(resolution.fwhmKeV(hiKeV) / 2, minBand)
        return RoiSpec(loKeV, hiKeV, (loKeV - wl)..(loKeV - 1e-6), (hiKeV + 1e-6)..(hiKeV + wr))
    }

    /** Linear ROI operator: net = Σ_bin x − continuum(x). Also applied to model templates. */
    internal class Operator(val bin: IntRange, val left: IntRange?, val right: IntRange?) {
        private val cl = left?.let { (it.first + it.last) / 2.0 }
        private val cr = right?.let { (it.first + it.last) / 2.0 }

        /** Continuum sum under the bin and its variance. */
        fun continuum(x: DoubleArray, v: DoubleArray?): Pair<Double, Double> {
            val ml = left?.let { r -> r.sumOf { x[it] } / r.count() }
            val mr = right?.let { r -> r.sumOf { x[it] } / r.count() }
            val vl = if (v != null && left != null) left.sumOf { v[it] } / (left.count().toDouble() * left.count()) else 0.0
            val vr = if (v != null && right != null) right.sumOf { v[it] } / (right.count().toDouble() * right.count()) else 0.0
            return if (ml != null && mr != null) {
                // Σ_ch [ml·(1−f) + mr·f], f = (ch − cl)/(cr − cl)
                var alpha = 0.0
                var beta = 0.0
                for (ch in bin) {
                    val f = (ch - cl!!) / (cr!! - cl)
                    alpha += 1 - f
                    beta += f
                }
                Pair(alpha * ml + beta * mr, alpha * alpha * vl + beta * beta * vr)
            } else {
                val m = ml ?: mr!!
                val vm = if (ml != null) vl else vr
                val n = bin.count().toDouble()
                Pair(n * m, n * n * vm)
            }
        }

        fun net(x: DoubleArray): Double = bin.sumOf { x[it] } - continuum(x, null).first
    }

    /** Round helper for channel half-widths. */
    internal fun halfWidthChannels(spectrum: SpectrumData, energyKeV: Double, fwhmKeV: Double): Int {
        val ch = spectrum.calibration.channel(energyKeV) ?: return 1
        val kpc = spectrum.calibration.keVPerChannel(ch)
        return max(1, (0.6 * fwhmKeV / kpc).roundToInt())
    }
}
