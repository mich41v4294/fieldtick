package app.fieldtick.model.chart

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BucketStatsTest {
    @Test fun `a value on a bucket edge belongs to the later bucket`() {
        assertThat(bucket(0.0, 0.0, 250.0)).isEqualTo(0L)
        assertThat(bucket(249.0, 0.0, 250.0)).isEqualTo(0L)
        assertThat(bucket(250.0, 0.0, 250.0)).isEqualTo(1L)
        assertThat(bucket(1_000.0, 0.0, 250.0)).isEqualTo(4L)
        assertThat(bucket(-1.0, 0.0, 250.0)).isEqualTo(-1L)
        assertThat(bucket(1_250.0, 1_000.0, 250.0)).isEqualTo(1L)
    }

    @Test fun `statistics of plain samples`() {
        val s = BucketStats()
        assertThat(s.isEmpty).isTrue()
        assertThat(s.mean.isNaN()).isTrue()
        s.add(3.0, t = 100.0, tag = 0)
        s.add(9.0, t = 200.0, tag = 1)
        s.add(9.0, t = 300.0, tag = 2)
        s.add(1.0, t = 400.0, tag = 3)
        assertThat(s.n).isEqualTo(4)
        assertThat(s.mean).isEqualTo(5.5)
        assertThat(s.lo).isEqualTo(1.0)
        assertThat(s.hi).isEqualTo(9.0)
        assertThat(s.peak).isEqualTo(9.0)
        assertThat(s.peakTag).isEqualTo(1) // the first of the equal peaks
        assertThat(s.meanTime).isEqualTo(250.0)
        assertThat(s.firstTime).isEqualTo(100.0)
    }

    @Test fun `edges and weights are separate from the value`() {
        val s = BucketStats()
        // Two pre-averaged columns of 1 and 3 samples with their own min..max.
        s.add(2.0, weight = 1, lo = 1.0, hi = 3.0)
        s.add(4.0, weight = 3, lo = 0.5, hi = 9.0)
        assertThat(s.n).isEqualTo(4)
        assertThat(s.mean).isEqualTo((2.0 * 1 + 4.0 * 3) / 4)
        assertThat(s.lo).isEqualTo(0.5)
        assertThat(s.hi).isEqualTo(9.0)
        assertThat(s.peak).isEqualTo(4.0)
    }

    @Test fun `non-finite samples are ignored and clear starts over`() {
        val s = BucketStats()
        s.add(Double.NaN, t = 1.0)
        s.add(Double.POSITIVE_INFINITY, t = 2.0)
        assertThat(s.isEmpty).isTrue()
        s.add(2.0, t = 5.0)
        s.add(Double.NaN)
        assertThat(s.n).isEqualTo(1)
        assertThat(s.meanTime).isEqualTo(5.0)
        s.clear()
        assertThat(s.isEmpty).isTrue()
        assertThat(s.peak).isEqualTo(Double.NEGATIVE_INFINITY)
        assertThat(s.firstTime.isNaN()).isTrue()
    }
}
