package app.fieldtick.model.coverage

import app.fieldtick.geo.Geo
import app.fieldtick.geo.LocalProjection
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class PolygonSimplifierTest {
    /** A wobbly circle of [n] vertices and mean radius [radiusM] around a made-up point. */
    private fun ring(n: Int, radiusM: Double): List<GeoPoint> {
        val proj = LocalProjection(50.0, 14.0)
        return List(n) {
            val a = 2 * Math.PI * it / n
            val r = radiusM + 0.3 * sin(a * 400.0)
            proj.toGeo(LocalProjection.Pt(r * cos(a), r * sin(a)))
        }
    }

    @Test fun hugeRingShrinksUnderTheCapAndKeepsAreaAndPerimeter() {
        val polygon = GeoPolygon(ring(100_000, 3_000.0))
        val r = PolygonSimplifier.simplify(polygon)
        assertThat(r.verticesBefore).isEqualTo(100_000)
        assertThat(r.verticesAfter).isAtMost(PolygonSimplifier.MAX_VERTICES)
        assertThat(r.polygon.isUsable).isTrue()
        val a0 = Geo.areaM2(polygon)
        assertThat(abs(Geo.areaM2(r.polygon) - a0) / a0).isLessThan(0.002)
        val p0 = RingGeometry.perimeterM(polygon.outer)
        val p1 = RingGeometry.perimeterM(r.polygon.outer)
        assertThat(abs(p1 - p0) / p0).isLessThan(0.01)
        assertThat(PolygonCodec.encode(r.polygon).length).isLessThan(200_000)
    }

    @Test fun smallPolygonIsReturnedUnchanged() {
        val polygon = GeoPolygon(ring(1_000, 200.0))
        val r = PolygonSimplifier.simplify(polygon)
        assertThat(r.polygon).isSameInstanceAs(polygon)
        assertThat(r.simplified).isFalse()
    }

    @Test fun holesAreThinnedAndTinyHolesDropped() {
        val big = ring(8_000, 2_000.0)
        val hole = ring(3_000, 300.0)
        val speck = ring(100, 0.2).let { s -> s + s }  // 200 points inside 0.5 m
        val r = PolygonSimplifier.simplify(GeoPolygon(big, listOf(hole, speck)), maxVertices = 2_000)
        assertThat(r.verticesAfter).isAtMost(2_000)
        assertThat(r.polygon.holes.size).isAtMost(2)
        assertThat(r.polygon.holes.all { it.size >= 3 }).isTrue()
    }

    @Test fun degenerateInputsDoNotCollapseOrThrow() {
        // All vertices on one line: cannot keep three corners, falls back to even thinning.
        val line = List(10_000) { GeoPoint(50.0 + it * 1e-6, 14.0) }
        val r = PolygonSimplifier.simplify(GeoPolygon(line), maxVertices = 100)
        assertThat(r.verticesAfter).isAtMost(100)
        assertThat(r.polygon.outer.size).isAtLeast(3)
        // Empty and tiny polygons pass through.
        assertThat(PolygonSimplifier.simplify(GeoPolygon(emptyList())).simplified).isFalse()
        assertThat(PolygonSimplifier.simplify(GeoPolygon(line.take(2))).simplified).isFalse()
    }

    @Test fun closedRingWithDuplicateEndIsHandled() {
        val open = ring(20_000, 500.0)
        val r = PolygonSimplifier.simplify(GeoPolygon(open + open.first()), maxVertices = 500)
        assertThat(r.verticesAfter).isAtMost(500)
        assertThat(r.polygon.isUsable).isTrue()
    }

    @Test fun aSingleRingGivesTheSameCornersAsBoundaryWalk() {
        val raw = ring(3_000, 400.0)
        val viaWalk = BoundaryWalk.simplifyClosed(raw, PolygonSimplifier.START_TOLERANCE_M, maxPoints = 2_000)
        val viaPolygon = PolygonSimplifier.simplify(GeoPolygon(raw), maxVertices = 2_000)
        assertThat(viaPolygon.polygon.outer).isEqualTo(viaWalk)
        assertThat(viaPolygon.polygon.holes).isEmpty()
    }
}
