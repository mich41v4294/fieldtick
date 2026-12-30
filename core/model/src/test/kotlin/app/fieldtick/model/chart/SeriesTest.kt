package app.fieldtick.model.chart

import com.google.common.truth.Truth.assertThat
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random
import org.junit.Test

/** [Series] against plain definitional implementations (a window cut at the end, a window shrunk to stay centred). */
class SeriesTest {
    private fun naiveMedianFilter(values: DoubleArray, window: Int): DoubleArray {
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

    private fun naiveClampAverage(values: DoubleArray, window: Int): DoubleArray {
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

    private fun naiveShrinkAverage(values: DoubleArray, halfWidths: IntArray): DoubleArray {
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

    @Test fun `median filter matches the definition`() {
        for (v in inputs()) for (w in listOf(0, 1, 2, 3, 5, 8, 21)) same(Series.medianFilter(v, w), naiveMedianFilter(v, w))
    }

    @Test fun `clamped moving average matches the definition`() {
        for (v in inputs()) for (h in listOf(0, 1, 2, 4, 10, 40)) same(Series.movingAverage(v, h, Series.Edge.CLAMP), naiveClampAverage(v, 2 * h + 1))
    }

    @Test fun `shrinking moving average matches the definition`() {
        for (v in inputs().filter { v -> v.all { it.isFinite() } }) {
            for (h in listOf(1, 2, 5, 40)) same(Series.movingAverage(v, h, Series.Edge.SHRINK), naiveShrinkAverage(v, IntArray(v.size) { h }))
            val hw = IntArray(v.size) { (it % 4) - 1 }
            same(Series.adaptiveMovingAverage(v, hw), naiveShrinkAverage(v, hw))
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

    @Test fun `upper median is the element above the middle`() {
        assertThat(Series.upperMedian(doubleArrayOf(4.0, 1.0, 3.0, 2.0))).isEqualTo(3.0)
        assertThat(Series.upperMedian(doubleArrayOf(5.0, 1.0, 3.0))).isEqualTo(3.0)
        assertThat(Series.upperMedian(doubleArrayOf()).isNaN()).isTrue()
        assertThat(Series.upperMedian(longArrayOf(30_000, 10_000, 20_000, 40_000))).isEqualTo(30_000L)
        assertThat(Series.upperMedian(longArrayOf())).isEqualTo(0L)
    }

    @Test fun `quantile interpolates between neighbours`() {
        val sorted = listOf(10.0, 20.0, 30.0, 40.0, 50.0)
        assertThat(Series.quantile(sorted, 0.0)).isEqualTo(10.0)
        assertThat(Series.quantile(sorted, 0.5)).isEqualTo(30.0)
        assertThat(Series.quantile(sorted, 0.625)).isWithin(1e-9).of(35.0)
        assertThat(Series.quantile(sorted, 1.0)).isEqualTo(50.0)
        assertThat(Series.quantile(listOf(7.0), 0.9)).isEqualTo(7.0)
    }

    @Test fun `a shrinking average keeps a flat series and the area of a spike`() {
        val flat = DoubleArray(50) { 7.0 }
        assertThat(Series.movingAverage(flat, 3, Series.Edge.SHRINK).all { Math.abs(it - 7.0) < 1e-12 }).isTrue()
        val spike = DoubleArray(21).also { it[10] = 9.0 }
        val sm = Series.movingAverage(spike, 1, Series.Edge.SHRINK)
        for (i in 9..11) assertThat(sm[i]).isWithin(1e-12).of(3.0)
        assertThat(sm.sum()).isWithin(1e-9).of(9.0)
        // half = 0 is a copy, not the same array.
        val copy = Series.movingAverage(spike, 0, Series.Edge.SHRINK)
        assertThat(copy).isEqualTo(spike)
        assertThat(copy).isNotSameInstanceAs(spike)
    }

    @Test fun `a ramp stays exactly linear under a window that shrinks symmetrically at the edges`() {
        val ramp = DoubleArray(30) { it.toDouble() }
        val sm = Series.adaptiveMovingAverage(ramp, IntArray(30) { 5 }, Series.Edge.SHRINK)
        for (i in ramp.indices) assertThat(sm[i]).isWithin(1e-9).of(ramp[i])
    }

    @Test fun `a non-finite sample only spoils the windows that contain it`() {
        val v = doubleArrayOf(1.0, 2.0, Double.NaN, 4.0, 5.0, 6.0, 7.0)
        val sm = Series.movingAverage(v, 1, Series.Edge.CLAMP)
        assertThat(sm[0]).isEqualTo(1.5)
        assertThat(sm[1].isNaN()).isTrue()
        assertThat(sm[3].isNaN()).isTrue()
        assertThat(sm[5]).isEqualTo(6.0)
    }
}
