package app.fieldtick.signal

import app.fieldtick.model.chart.Series
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class StatsTest {
    @Test
    fun effectiveTimeFromDeviceError() {
        // 5 % error → 400 counts; at 20 cps that is 20 s.
        assertThat(Stats.effectiveTimeS(20.0, 5.0, 2.0, 0.5, 120.0)).isWithin(1e-9).of(20.0)
        // Missing error → fallback.
        assertThat(Stats.effectiveTimeS(20.0, 0.0, 2.0, 0.5, 120.0)).isEqualTo(2.0)
        assertThat(Stats.effectiveTimeS(20.0, Double.NaN, 2.0, 0.5, 120.0)).isEqualTo(2.0)
        assertThat(Stats.effectiveTimeS(0.0, 5.0, 2.0, 0.5, 120.0)).isEqualTo(2.0)
        // Clamped.
        assertThat(Stats.effectiveTimeS(1.0, 1.0, 2.0, 0.5, 120.0)).isEqualTo(120.0)
        assertThat(Stats.effectiveTimeS(10_000.0, 50.0, 2.0, 0.5, 120.0)).isEqualTo(0.5)
    }

    @Test
    fun combinedTimeOfBoxcars() {
        assertThat(Stats.combinedTimeS(2.0, 0.0)).isWithin(1e-12).of(2.0)
        assertThat(Stats.combinedTimeS(0.0, 3.0)).isWithin(1e-12).of(3.0)
        // Two equal boxcars → triangle: 1.5 T.
        assertThat(Stats.combinedTimeS(1.0, 1.0)).isWithin(1e-12).of(1.5)
        // Symmetric.
        assertThat(Stats.combinedTimeS(5.0, 2.0)).isWithin(1e-12).of(Stats.combinedTimeS(2.0, 5.0))
        // Never below the longer, never above the sum.
        assertThat(Stats.combinedTimeS(5.0, 2.0)).isAtLeast(5.0)
        assertThat(Stats.combinedTimeS(5.0, 2.0)).isAtMost(7.0)
    }

    @Test
    fun poissonZMatchesGaussianAtHighCountsAndIsSignedAndMonotonic() {
        val mu = 10_000.0
        assertThat(Stats.poissonSignedZ(mu + 400, mu)).isWithin(0.05).of(4.0)
        assertThat(Stats.poissonSignedZ(mu - 400, mu)).isWithin(0.05).of(-4.0)
        assertThat(Stats.poissonSignedZ(mu, mu)).isWithin(1e-9).of(0.0)
        var prev = Double.NEGATIVE_INFINITY
        for (n in 0..100) {
            val z = Stats.poissonSignedZ(n.toDouble(), 20.0)
            assertThat(z).isGreaterThan(prev)
            prev = z
        }
        // Low-count upper tail is less significant than the Gaussian approximation claims.
        val gauss = (40 - 20) / kotlin.math.sqrt(20.0)
        assertThat(Stats.poissonSignedZ(40.0, 20.0)).isLessThan(gauss)
        assertThat(Stats.poissonSignedZ(0.0, 20.0)).isLessThan(-5.0)
    }

    @Test
    fun significanceAccountsForBackgroundUncertainty() {
        val precise = Stats.significance(30.0, 10.0, 20.0, 0.0)
        val vague = Stats.significance(30.0, 10.0, 20.0, 1.0)
        assertThat(vague).isLessThan(precise)
        assertThat(Stats.significance(30.0, 10.0, 20.0, 0.0, inflation = 2.0)).isWithin(1e-9).of(precise / 2)
        assertThat(Stats.significance(Double.NaN, 10.0, 20.0, 0.0)).isEqualTo(0.0)
    }

    @Test
    fun medianAndMad() {
        assertThat(Series.median(doubleArrayOf(3.0, 1.0, 2.0))).isEqualTo(2.0)
        assertThat(Series.median(doubleArrayOf(4.0, 1.0, 2.0, 3.0))).isEqualTo(2.5)
        assertThat(Series.median(DoubleArray(0)).isNaN()).isTrue()
        assertThat(Stats.madSigma(doubleArrayOf(1.0, 1.0, 1.0, 100.0))).isEqualTo(0.0)
        assertThat(Stats.madSigma(doubleArrayOf(1.0))).isEqualTo(0.0)
    }
}
