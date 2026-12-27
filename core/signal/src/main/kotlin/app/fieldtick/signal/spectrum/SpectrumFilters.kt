package app.fieldtick.signal.spectrum

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Resolution-adaptive smoothing of a spectrum. */
object SpectrumSmoothing {
    /** Smoothed counts and the variance of each smoothed value. */
    class Smoothed(val values: DoubleArray, val variance: DoubleArray)

    /**
     * Gaussian smoothing whose kernel σ is [fraction] × the model FWHM at each channel (in channels, at least
     * half a channel). With the default 0.35 a peak of FWHM `F` is only broadened by ~30 %. Edges are handled by
     * renormalising the truncated kernel. [variance] (per channel) is propagated: `Σ w² var`.
     */
    fun adaptive(
        counts: DoubleArray,
        variance: DoubleArray,
        cal: EnergyCalibration,
        res: EnergyResolution = EnergyResolution(),
        fraction: Double = 0.35,
    ): Smoothed {
        val n = counts.size
        val out = DoubleArray(n)
        val outVar = DoubleArray(n)
        for (i in 0 until n) {
            val kpc = cal.keVPerChannel(i.toDouble())
            val sigma = if (kpc > 0) max(0.5, fraction * res.fwhmKeV(cal.energyKeV(i)) / kpc) else 0.5
            val r = (3 * sigma).toInt() + 1
            var sw = 0.0
            var sx = 0.0
            var sv = 0.0
            for (d in -r..r) {
                val k = i + d
                if (k < 0 || k >= n) continue
                val w = exp(-0.5 * d * d / (sigma * sigma))
                sw += w
                sx += w * counts[k]
                sv += w * w * variance[k]
            }
            out[i] = sx / sw
            outVar[i] = sv / (sw * sw)
        }
        return Smoothed(out, outVar)
    }
}

/**
 * SNIP (Statistics-sensitive Non-linear Iterative Peak-clipping, Morháč et al. 1997) baseline with the LLS
 * transform `v = ln(ln(√(y+1)+1)+1)`, with a per-channel clipping half-width (so it follows the √E resolution).
 */
object Snip {
    /**
     * @param halfWidth clipping half-width per channel, in channels (typically ≈ 1 × the FWHM in channels).
     * @return baseline ≥ 0, same length as [counts] (negative inputs are treated as 0).
     */
    fun baseline(counts: DoubleArray, halfWidth: IntArray): DoubleArray {
        val n = counts.size
        require(halfWidth.size == n) { "halfWidth size mismatch" }
        var v = DoubleArray(n) { ln(ln(sqrt(max(counts[it], 0.0) + 1.0) + 1.0) + 1.0) }
        val maxM = halfWidth.maxOrNull() ?: 0
        for (p in maxM downTo 1) {
            val next = v.copyOf()
            for (i in p until n - p) {
                if (p > halfWidth[i]) continue
                next[i] = min(v[i], 0.5 * (v[i - p] + v[i + p]))
            }
            v = next
        }
        return DoubleArray(n) {
            val t = exp(v[it]) - 1.0
            val u = exp(t) - 1.0
            max(u * u - 1.0, 0.0)
        }
    }

    /** Clipping half-widths: [factor] × FWHM in channels at each channel (≥ 2). */
    fun halfWidths(n: Int, cal: EnergyCalibration, res: EnergyResolution, factor: Double = 1.0): IntArray =
        IntArray(n) { i ->
            val kpc = cal.keVPerChannel(i.toDouble())
            if (kpc > 0) max(2, (factor * res.fwhmKeV(cal.energyKeV(i)) / kpc).roundToInt()) else 2
        }
}

/**
 * Currie (1968) decision threshold and detection limit for a net count, with the usual α = β = 0.05
 * (k = 1.645). [sigma0] is the standard deviation of the net count when the true net is zero.
 *
 *  - critical level `L_C = k·σ₀` — a net above it is "detected";
 *  - detection limit `L_D = k² + 2·L_C` — the true net that is detected with 95 % probability. (For equal
 *    background and sample counting times, σ₀ = √(2B) and this is the textbook `2.71 + 4.65·√B`.)
 *
 * An undetected line is therefore reported as "< L_D", never as 0.
 */
object Currie {
    const val K = 1.645

    fun criticalLevel(sigma0: Double, k: Double = K): Double = k * sigma0

    fun detectionLimit(sigma0: Double, k: Double = K): Double = k * k + 2 * criticalLevel(sigma0, k)
}
