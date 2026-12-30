package app.fieldtick.model.sim

import com.google.common.truth.Truth.assertThat
import kotlin.random.Random
import org.junit.Test

class SimRandomTest {
    private fun meanAndVariance(mean: Double, n: Int = 20_000): Pair<Double, Double> {
        val r = Random(11)
        val xs = DoubleArray(n) { SimRandom.poisson(r, mean).toDouble() }
        val m = xs.average()
        return m to xs.sumOf { (it - m) * (it - m) } / n
    }

    @Test fun `small and large means have the right mean and variance`() {
        for (mean in listOf(0.3, 4.0, 40.0, 120.0, 900.0, 5000.0)) {
            val (m, v) = meanAndVariance(mean)
            assertThat(m).isWithin(mean * 0.03 + 0.02).of(mean)
            assertThat(v).isWithin(mean * 0.1 + 0.05).of(mean)
        }
    }

    @Test fun `no count below zero and none for a bad mean`() {
        val r = Random(3)
        assertThat(SimRandom.poisson(r, 0.0)).isEqualTo(0L)
        assertThat(SimRandom.poisson(r, -4.0)).isEqualTo(0L)
        assertThat(SimRandom.poisson(r, Double.NaN)).isEqualTo(0L)
        assertThat(SimRandom.poisson(r, Double.POSITIVE_INFINITY)).isEqualTo(0L)
        repeat(1000) { assertThat(SimRandom.poisson(r, 60.0)).isAtLeast(0L) }
    }

    @Test fun `a huge mean does not collapse to the old 9999 cap`() {
        // The plain Knuth loop gave 9 999 here (exp(-1000) underflows); the normal branch stays near the mean.
        assertThat(SimRandom.poisson(Random(5), 1000.0)).isWithin(200).of(1000L)
    }

    @Test fun `the same seed gives the same counts below the normal threshold`() {
        val a = Random(9); val b = Random(9)
        repeat(50) { assertThat(SimRandom.poisson(a, 12.5)).isEqualTo(SimRandom.poisson(b, 12.5)) }
    }
}
