package app.fieldtick.geo

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.sin
import kotlin.math.sqrt

class SimplifyTest {
    @Test fun `ends kept and collinear points dropped`() {
        val xs = DoubleArray(10) { it.toDouble() }
        val ys = DoubleArray(10) { 0.0 }
        assertThat(Simplify.indices(xs, ys, 0.0)).containsExactly(0, 9).inOrder()
    }

    @Test fun `negative tolerance and tiny inputs keep everything`() {
        assertThat(Simplify.mask(doubleArrayOf(0.0, 1.0, 2.0), doubleArrayOf(0.0, 5.0, 0.0), -1.0).all { it }).isTrue()
        assertThat(Simplify.mask(DoubleArray(0), DoubleArray(0), 1.0)).isEmpty()
        assertThat(Simplify.mask(doubleArrayOf(0.0, 1.0), doubleArrayOf(0.0, 1.0), 5.0).all { it }).isTrue()
    }

    @Test fun `no dropped point lies farther than tolerance`() {
        val n = 3000
        val xs = DoubleArray(n) { it * 0.7 }
        val ys = DoubleArray(n) { sin(it / 30.0) * 20 }
        val tol = 1.5
        val kept = Simplify.indices(xs, ys, tol)
        assertThat(kept.size).isLessThan(n / 4)
        for ((a, b) in kept.zipWithNext()) for (i in a + 1 until b) {
            assertThat(sqrt(Simplify.segmentDistance2(xs[i], ys[i], xs[a], ys[a], xs[b], ys[b]))).isAtMost(tol + 1e-9)
        }
    }
}
