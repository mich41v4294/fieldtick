package app.fieldtick.map

import app.fieldtick.geo.LocalProjection
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrackSimplifierTest {
    private val m = 1.0 / 111_320.0

    @Test
    fun `straight line collapses to its endpoints`() {
        val lats = DoubleArray(100) { 50.0 + it * m }
        val lons = DoubleArray(100) { 14.0 }
        val keep = TrackSimplifier.douglasPeucker(lats, lons, 0.5)
        assertThat(keep.count { it }).isEqualTo(2)
        assertThat(keep.first()).isTrue()
        assertThat(keep.last()).isTrue()
    }

    @Test
    fun `corners beyond tolerance are kept`() {
        // An L: north 50 m then east 50 m.
        val lats = DoubleArray(101) { if (it <= 50) 50.0 + it * m else 50.0 + 50 * m }
        val lonStep = 1.0 / GeoMath.metersPerDegLon(50.0)
        val lons = DoubleArray(101) { if (it <= 50) 14.0 else 14.0 + (it - 50) * lonStep }
        val keep = TrackSimplifier.douglasPeucker(lats, lons, 1.0)
        assertThat(keep.count { it }).isEqualTo(3)
        assertThat(keep[50]).isTrue()
    }

    @Test
    fun `no dropped point deviates more than epsilon`() {
        val n = 2000
        val lats = DoubleArray(n) { 50.0 + it * m * 0.7 }
        val lons = DoubleArray(n) { 14.0 + Math.sin(it / 30.0) * 20 / GeoMath.metersPerDegLon(50.0) }
        val eps = 1.5
        val keep = TrackSimplifier.douglasPeucker(lats, lons, eps)
        val proj = LocalProjection(lats[0], lons[0])
        val kept = (0 until n).filter { keep[it] }
        for (w in kept.zipWithNext()) {
            val (a, b) = w
            for (i in a + 1 until b) {
                val d2 = app.fieldtick.geo.Simplify.segmentDistance2(proj.x(lons[i]), proj.y(lats[i]), proj.x(lons[a]), proj.y(lats[a]), proj.x(lons[b]), proj.y(lats[b]))
                assertThat(Math.sqrt(d2)).isAtMost(eps + 1e-9)
            }
        }
        assertThat(kept.size).isLessThan(n / 4)
    }

    @Test
    fun `distance gate thins and keeps forced indices`() {
        val lats = DoubleArray(100) { 50.0 + it * m * 0.25 } // 25 cm steps
        val lons = DoubleArray(100) { 14.0 }
        val idx = TrackSimplifier.distanceGate(lats, lons, 2.0) { it == 37 }
        assertThat(idx.first()).isEqualTo(0)
        assertThat(idx.last()).isEqualTo(99)
        assertThat(idx.toList()).contains(37)
        assertThat(idx.size).isLessThan(20)
        assertThat(idx.toList()).isInOrder()
    }

    @Test
    fun `degenerate inputs`() {
        assertThat(TrackSimplifier.douglasPeucker(DoubleArray(0), DoubleArray(0), 1.0)).isEmpty()
        assertThat(TrackSimplifier.douglasPeucker(doubleArrayOf(50.0), doubleArrayOf(14.0), 1.0).toList()).containsExactly(true)
        assertThat(TrackSimplifier.distanceGate(doubleArrayOf(50.0, 50.0), doubleArrayOf(14.0, 14.0), 5.0).toList()).containsExactly(0, 1)
        // Duplicate points (standing still) are fine.
        val lats = DoubleArray(10) { 50.0 }
        val lons = DoubleArray(10) { 14.0 }
        assertThat(TrackSimplifier.douglasPeucker(lats, lons, 1.0).count { it }).isEqualTo(2)
    }

    @Test
    fun `budget simplification respects max points`() {
        val n = 5000
        val lats = DoubleArray(n) { 50.0 + it * m }
        val lons = DoubleArray(n) { 14.0 + (if (it % 2 == 0) 3.0 else -3.0) / GeoMath.metersPerDegLon(50.0) }
        val keep = TrackSimplifier.simplifyToBudget(lats, lons, 0.5, 100)
        assertThat(keep.count { it }).isAtMost(100)
    }
}
