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
 * drawn between the window edges, and measures the FWHM (interpolated half-maximum crossings) and
 * the centroid over ±1 FWHM.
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
        val from = max(lo, (m - fwhm).toInt())
        val to = min(hi, (m + fwhm).toInt() + 1)
        var w = 0.0
        var sum = 0.0
        for (i in from..to) {
            val net = counts[i] - bg(i.toDouble())
            if (net > 0) { w += net * (i + 0.5); sum += net }
        }
        if (sum <= 0) return null
        return SpectrumPeak(w / sum, fwhm, sum)
    }
}
