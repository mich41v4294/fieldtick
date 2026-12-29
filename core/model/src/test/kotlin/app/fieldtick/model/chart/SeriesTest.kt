package app.fieldtick.model.chart

import com.google.common.truth.Truth.assertThat
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random
import org.junit.Test

/** Characterization: the verbatim old implementations (elevation profile, spectrum plot, peak assigner) against [Series]. */
class SeriesTest {
    private fun legacyMedian(values: DoubleArray, window: Int): DoubleArray {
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

    private fun legacyClampAverage(values: DoubleArray, window: Int): DoubleArray {
        val n = values.size
        val w = window.coerceAtLeast(1) or 1
        if (n == 0 || w == 1) return values.copyOf()
        val half = w / 2
        return DoubleArray(n) { i ->
            val from = max(0, i - half)
            val to = min(n - 1, i + half)
            var sum = 0.0
            for (k in from..to) sum += values[k]
            sum / (to - from + 1)
        }
    }

    private fun legacyShrinkAverage(values: DoubleArray, halfWidths: IntArray): DoubleArray {
        val n = values.size
        val prefix = DoubleArray(n + 1)
        for (i in 0 until n) prefix[i + 1] = prefix[i] + values[i]
        return DoubleArray(n) { i ->
            val h = minOf(max(halfWidths[i], 0), i, n - 1 - i)
            (prefix[i + h + 1] - prefix[i - h]) / (2 * h + 1)
        }
    }

    private fun inputs(): List<DoubleArray> {
        val r = Random(7)
        return listOf(0, 1, 2, 3, 10, 57).map { n -> DoubleArray(n) { Math.round(r.nextDouble() * 400.0).toDouble() } } +
            listOf(doubleArrayOf(1.5, Double.NaN, 3.0, 4.0, 9.0), doubleArrayOf(1.0, 2.0, Double.POSITIVE_INFINITY, 3.0))
    }

    private fun same(a: DoubleArray, b: DoubleArray) {
        assertThat(a.size).isEqualTo(b.size)
        for (i in a.indices) {
            if (a[i].isNaN() || b[i].isNaN()) assertThat(a[i].isNaN() && b[i].isNaN()).isTrue()
            else if (a[i] == b[i]) Unit
            else assertThat(a[i]).isWithin(1e-9 * max(1.0, Math.abs(b[i]))).of(b[i])
        }
    }

    @Test fun `median filter matches the elevation profile's old one`() {
        for (v in inputs()) for (w in listOf(0, 1, 2, 3, 5, 8, 21)) same(Series.medianFilter(v, w), legacyMedian(v, w))
    }

    @Test fun `window moving average matches the elevation profile's old one`() {
        for (v in inputs()) for (w in listOf(0, 1, 2, 3, 5, 8, 21)) same(Series.movingAverageWindow(v, w), legacyClampAverage(v, w))
    }

    @Test fun `shrinking moving average matches the spectrum plot's old one`() {
        for (v in inputs().filter { v -> v.all { it.isFinite() } }) {
            for (h in listOf(1, 2, 5, 40)) same(Series.movingAverage(v, h, Series.Edge.SHRINK), legacyShrinkAverage(v, IntArray(v.size) { h }))
            val hw = IntArray(v.size) { (it % 4) - 1 }
            same(Series.adaptiveMovingAverage(v, hw), legacyShrinkAverage(v, hw))
        }
    }

    @Test fun `clamped and shrunk windows differ only near the ends`() {
        val v = doubleArrayOf(0.0, 3.0, 6.0, 9.0, 12.0)
        assertThat(Series.movingAverage(v, 1, Series.Edge.CLAMP).toList()).containsExactly(1.5, 3.0, 6.0, 9.0, 10.5).inOrder()
        assertThat(Series.movingAverage(v, 1, Series.Edge.SHRINK).toList()).containsExactly(0.0, 3.0, 6.0, 9.0, 12.0).inOrder()
        assertThat(Series.movingAverage(v, 0).toList()).isEqualTo(v.toList())
    }

    @Test fun `median of an array`() {
        assertThat(Series.median(doubleArrayOf()).isNaN()).isTrue()
        assertThat(Series.median(doubleArrayOf(5.0, 1.0, 3.0))).isEqualTo(3.0)
        assertThat(Series.median(doubleArrayOf(4.0, 1.0, 3.0, 2.0))).isEqualTo(2.5)
        assertThat(Series.medianFilter(doubleArrayOf(1.0, 100.0, 2.0), 3).toList()).containsExactly(50.5, 2.0, 51.0).inOrder()
    }
}
