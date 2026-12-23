package app.fieldtick.audiopulse

import kotlin.math.max
import kotlin.math.min

/** A peak in a histogram: centroid and FWHM in channels, net counts above a linear background. */
data class SpectrumPeak(val centroid: Double, val fwhm: Double, val netCounts: Double) {
    /** FWHM relative to the centroid (resolution, e.g. 0.075 = 7.5 %). */
    val resolution: Double get() = fwhm / centroid
}

/**
 * Refines a peak the user pointed at (two-point energy calibration) or a test expects: finds the
 * maximum of the 3-channel-smoothed spectrum near [approxChannel], subtracts a straight background
 * drawn between the window edges, and measures centroid and FWHM (2.355 σ) from truncation-corrected
 * moments over ±1.2 FWHM, starting from the half-maximum width.
 */
object PeakFinder {
    fun refine(counts: LongArray, approxChannel: Double, halfWindow: Int): SpectrumPeak? {
        val n = counts.size
        val lo = max(1, approxChannel.toInt() - halfWindow)
        val hi = min(n - 2, approxChannel.toInt() + halfWindow)
        if (hi - lo < 6) return null
        val smooth = DoubleArray(n) { i -> if (i == 0 || i == n - 1) counts[i].toDouble() else (counts[i - 1] + counts[i] + counts[i + 1]) / 3.0 }
        val edge = 3
        val bl = (lo until lo + edge).map { smooth[it] }.average()
        val br = (hi - edge + 1..hi).map { smooth[it] }.average()
        fun bg(i: Double) = bl + (br - bl) * (i - lo) / (hi - lo)
        var m = lo
        for (i in lo..hi) if (smooth[i] - bg(i.toDouble()) > smooth[m] - bg(m.toDouble())) m = i
        val top = smooth[m] - bg(m.toDouble())
        if (top <= 0) return null
        val half = top / 2
        var l = m
        while (l > lo && smooth[l] - bg(l.toDouble()) > half) l--
        var r = m
        while (r < hi && smooth[r] - bg(r.toDouble()) > half) r++
        fun cross(a: Int, b: Int): Double {
            val ya = smooth[a] - bg(a.toDouble())
            val yb = smooth[b] - bg(b.toDouble())
            return if (yb == ya) a.toDouble() else a + (half - ya) / (yb - ya) * (b - a)
        }
        val left = cross(l, l + 1)
        val right = cross(r, r - 1)
        val fwhm = right - left
        if (fwhm <= 0) return null
        // Refine centroid and σ from the moments over ±1.2 FWHM, corrected for the truncation of a
        // Gaussian at that window, iterated from the half-maximum estimate. Robust against the noisy
        // top that biases the half-maximum width of a peak with few counts, without reaching far
        // into a non-linear background.
        var c = m + 0.5
        var sigma = fwhm / 2.3548
        var sum = 0.0
        repeat(3) {
            val h = 1.2 * 2.3548 * sigma
            val from = max(lo, (c - h).toInt())
            val to = min(hi, (c + h).toInt())
            var w = 0.0
            var s0 = 0.0
            for (i in from..to) { val net = counts[i] - bg(i + 0.5); w += net * (i + 0.5); s0 += net }
            if (s0 <= 0) return null
            val cNew = w / s0
            var v = 0.0
            for (i in from..to) v += (counts[i] - bg(i + 0.5)) * (i + 0.5 - cNew) * (i + 0.5 - cNew)
            val k = h / sigma
            val phi = kotlin.math.exp(-k * k / 2) / kotlin.math.sqrt(2 * kotlin.math.PI)
            val inside = erf(k / kotlin.math.sqrt(2.0))
            val truncation = 1 - 2 * k * phi / inside
            val s = kotlin.math.sqrt(((v / s0 - 1.0 / 12) / truncation).coerceAtLeast(1e-6))
            c = cNew; sigma = s; sum = s0 / inside
        }
        return SpectrumPeak(c, 2.3548 * sigma, sum)
    }
}

/** Error function (Abramowitz & Stegun 7.1.26, |error| < 1.5e-7). */
internal fun erf(x: Double): Double {
    val t = 1 / (1 + 0.3275911 * kotlin.math.abs(x))
    val y = 1 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * kotlin.math.exp(-x * x)
    return if (x >= 0) y else -y
}
