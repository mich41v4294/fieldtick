package app.fieldtick.model.chart

import kotlin.math.max
import kotlin.math.min

/**
 * The one set of smoothing helpers for chart and analysis series (pure Kotlin). The live meter's smoothing is
 * a different thing (`AdaptiveSmoother` in `core:signal`) and does not use this.
 */
object Series {
    /** How a centred window behaves within half a window of either end. */
    enum class Edge {
        /** The window is cut off at the array end, so it is lopsided there (the elevation profile's behaviour). */
        CLAMP,

        /** The window shrinks symmetrically so it stays centred on the sample (the spectrum plot's behaviour). */
        SHRINK,
    }

    /** Centred moving average with half-width [half] (window 2·half+1); [half] <= 0 returns a copy. O(n). */
    fun movingAverage(values: DoubleArray, half: Int, edge: Edge = Edge.CLAMP): DoubleArray =
        if (half <= 0) values.copyOf() else adaptiveMovingAverage(values, IntArray(values.size) { half }, edge)

    /** Moving average whose half-width varies per sample ([halfWidths], negative treated as 0). O(n) via prefix sums (finite input). */
    fun adaptiveMovingAverage(values: DoubleArray, halfWidths: IntArray, edge: Edge = Edge.SHRINK): DoubleArray {
        require(values.size == halfWidths.size) { "size mismatch" }
        val n = values.size
        // A NaN or infinity would poison every later prefix sum: such input is summed window by window instead.
        val finite = values.all { it.isFinite() }
        val prefix = DoubleArray(n + 1)
        if (finite) for (i in 0 until n) prefix[i + 1] = prefix[i] + values[i]
        return DoubleArray(n) { i ->
            val h = max(halfWidths[i], 0)
            val from: Int
            val to: Int
            if (edge == Edge.SHRINK) {
                val s = min(h, min(i, n - 1 - i))
                from = i - s; to = i + s
            } else {
                from = max(0, i - h); to = min(n - 1, i + h)
            }
            if (finite) {
                (prefix[to + 1] - prefix[from]) / (to - from + 1)
            } else {
                var sum = 0.0
                for (k in from..to) sum += values[k]
                sum / (to - from + 1)
            }
        }
    }

    /** Median of [values] (mean of the two middle ones for an even count); NaN when empty. */
    fun median(values: DoubleArray): Double {
        if (values.isEmpty()) return Double.NaN
        val s = values.sortedArray()
        val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2.0
    }

    /**
     * The upper median: the element at index size / 2 of the sorted values (for an even count the larger of the two
     * middle ones). Used where the result must be one of the inputs (a typical step in ms); NaN when empty.
     */
    fun upperMedian(values: DoubleArray): Double = if (values.isEmpty()) Double.NaN else values.sortedArray()[values.size / 2]

    /** The upper median of [values] (see the [DoubleArray] overload); 0 when empty. */
    fun upperMedian(values: LongArray): Long = if (values.isEmpty()) 0L else values.sortedArray()[values.size / 2]

    /** The [q] quantile (0..1) of [sorted] (ascending), linearly interpolated between neighbours; [sorted] must not be empty. */
    fun quantile(sorted: List<Double>, q: Double): Double {
        val pos = q * (sorted.size - 1)
        val lo = pos.toInt()
        val hi = minOf(lo + 1, sorted.size - 1)
        return sorted[lo] + (sorted[hi] - sorted[lo]) * (pos - lo)
    }

    /** Running median over a window of [window] samples (odd; clamped at the ends, so shorter there). */
    fun medianFilter(values: DoubleArray, window: Int): DoubleArray {
        val n = values.size
        val w = window.coerceAtLeast(1) or 1
        if (n == 0 || w == 1) return values.copyOf()
        val half = w / 2
        val out = DoubleArray(n)
        val buf = DoubleArray(w)
        for (i in 0 until n) {
            val from = max(0, i - half)
            val to = min(n - 1, i + half)
            val len = to - from + 1
            for (k in 0 until len) buf[k] = values[from + k]
            java.util.Arrays.sort(buf, 0, len)
            out[i] = if (len % 2 == 1) buf[len / 2] else (buf[len / 2 - 1] + buf[len / 2]) / 2.0
        }
        return out
    }
}
