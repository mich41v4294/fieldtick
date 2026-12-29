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

    @Test fun `closed ring keeps its shape instead of collapsing to a segment`() {
        // A 4 m x 4 m square sampled every metre, no closing duplicate.
        val ring = buildList {
            for (i in 0 until 4) add(i.toDouble() to 0.0)
            for (i in 0 until 4) add(4.0 to i.toDouble())
            for (i in 0 until 4) add((4 - i).toDouble() to 4.0)
            for (i in 0 until 4) add(0.0 to (4 - i).toDouble())
        }
        val keep = Simplify.closedMask(DoubleArray(ring.size) { ring[it].first }, DoubleArray(ring.size) { ring[it].second }, 0.1)
        val kept = ring.filterIndexed { i, _ -> keep[i] }
        assertThat(kept).containsAtLeast(0.0 to 0.0, 4.0 to 0.0, 4.0 to 4.0, 0.0 to 4.0)
        assertThat(kept.size).isLessThan(ring.size)
        assertThat(Simplify.closedMask(doubleArrayOf(0.0, 1.0, 2.0), doubleArrayOf(0.0, 5.0, 0.0), 100.0).all { it }).isTrue()
    }

    @Test fun `fitIndices grows the tolerance until the budget is met`() {
        val n = 500
        val xs = DoubleArray(n) { it.toDouble() }
        val ys = DoubleArray(n) { sin(it / 10.0) * 10 }
        val seen = mutableListOf<Double>()
        val kept = Simplify.fitIndices(0.0, 1.5, 40) { tol -> seen += tol; Simplify.indices(xs, ys, tol) }
        assertThat(kept.size).isAtMost(40)
        assertThat(seen.first()).isEqualTo(0.0)
        assertThat(seen[1]).isEqualTo(Simplify.ZERO_START_STEP_M)
        assertThat(seen[2]).isWithin(1e-12).of(0.75)
        // Already within budget: simplified exactly once.
        var calls = 0
        Simplify.fitIndices(1.0, 1.5, 1000) { calls++; Simplify.indices(xs, ys, it) }
        assertThat(calls).isEqualTo(1)
    }
}
