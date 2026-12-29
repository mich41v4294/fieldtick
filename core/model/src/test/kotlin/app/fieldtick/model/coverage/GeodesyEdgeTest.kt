package app.fieldtick.model.coverage

import app.fieldtick.geo.Geo
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Distances, bearings and areas across the antimeridian, near the poles, and against closed-form references. */
class GeodesyEdgeTest {
    private val r = 6_371_008.8

    @Test fun distanceAcrossTheAntimeridianIsTheShortWay() {
        val a = GeoPoint(10.0, 179.9995)
        val b = GeoPoint(10.0, -179.9995)
        val expected = 0.001 * PI / 180 * r * cos(Math.toRadians(10.0))
        assertThat(Geo.distanceM(a, b)).isWithin(0.01).of(expected)
        assertThat(Geo.distanceM(b, a)).isWithin(0.01).of(expected)
        assertThat(Geo.bearingDeg(a, b)).isWithin(0.01).of(90.0)
        assertThat(Geo.bearingDeg(b, a)).isWithin(0.01).of(270.0)
    }

    @Test fun distanceIsSymmetricAndMatchesQuarterCircleAtThePoles() {
        assertThat(Geo.distanceM(GeoPoint(90.0, 0.0), GeoPoint(0.0, 123.0))).isWithin(1.0).of(r * PI / 2)
        assertThat(Geo.distanceM(GeoPoint(90.0, 10.0), GeoPoint(-90.0, -170.0))).isWithin(1.0).of(r * PI)
        assertThat(Geo.distanceM(GeoPoint(90.0, 10.0), GeoPoint(90.0, -170.0))).isWithin(1e-6).of(0.0)
        val rnd = Random(7)
        repeat(500) {
            val p = GeoPoint(rnd.nextDouble(-90.0, 90.0), rnd.nextDouble(-180.0, 180.0))
            val q = GeoPoint(rnd.nextDouble(-90.0, 90.0), rnd.nextDouble(-180.0, 180.0))
            val d = Geo.distanceM(p, q)
            assertThat(d.isFinite()).isTrue()
            assertThat(d).isAtLeast(0.0)
            assertThat(d).isAtMost(r * PI + 1.0)
            assertThat(Geo.distanceM(q, p)).isWithin(1e-6).of(d)
            val b = Geo.bearingDeg(p, q)
            assertThat(b).isAtLeast(0.0); assertThat(b).isLessThan(360.0)
        }
    }

    @Test fun destinationThenDistanceRoundTripsEverywhere() {
        val rnd = Random(11)
        repeat(500) {
            val p = GeoPoint(rnd.nextDouble(-85.0, 85.0), rnd.nextDouble(-180.0, 180.0))
            val brg = rnd.nextDouble(0.0, 360.0)
            val dist = rnd.nextDouble(1.0, 5_000.0)
            val q = Geo.destination(p, brg, dist)
            assertThat(q.isValid).isTrue()
            assertThat(Geo.distanceM(p, q)).isWithin(0.01).of(dist)
        }
    }

    @Test fun circleAreaOfASmallPolygonMatchesPiRSquaredAnywhere() {
        // A 128-gon of radius 100 m: area = n/2 r^2 sin(2pi/n), within a tenth of a percent of pi r^2.
        val n = 128
        val rad = 100.0
        val expected = n / 2.0 * rad * rad * sin(2 * PI / n)
        for ((lat, lon) in listOf(0.0 to 0.0, 50.37 to 12.9, -45.0 to 179.99997, 70.0 to -179.99997, 85.0 to 10.0, -33.0 to -0.00001)) {
            val ring = (0 until n).map { Geo.destination(GeoPoint(lat, lon), it * 360.0 / n, rad) }
            val area = Geo.areaM2(GeoPolygon(ring))
            assertThat(area).isWithin(expected * 0.003).of(expected)
            // Rings closed explicitly or not, and in either winding, give the same area.
            assertThat(Geo.areaM2(GeoPolygon(ring + ring.first()))).isWithin(1e-6).of(area)
            assertThat(Geo.areaM2(GeoPolygon(ring.reversed()))).isWithin(1e-6).of(area)
            assertThat(Geo.contains(GeoPolygon(ring), GeoPoint(lat, lon))).isTrue()
            assertThat(Geo.contains(GeoPolygon(ring), Geo.destination(GeoPoint(lat, lon), 17.0, rad * 1.5))).isFalse()
        }
    }

    @Test fun degeneratePolygonsHaveZeroAreaAndNoCrash() {
        assertThat(Geo.areaM2(GeoPolygon(emptyList()))).isEqualTo(0.0)
        assertThat(Geo.areaM2(GeoPolygon(listOf(GeoPoint(1.0, 1.0), GeoPoint(2.0, 2.0))))).isEqualTo(0.0)
        assertThat(Geo.areaM2(GeoPolygon(List(5) { GeoPoint(50.0, 14.0) }))).isEqualTo(0.0)
        assertThat(Geo.areaM2(GeoPolygon(listOf(GeoPoint(90.0, 0.0), GeoPoint(90.0, 90.0), GeoPoint(90.0, 180.0))))).isWithin(1e-3).of(0.0)
    }

    @Test fun longitudeWrappingNeverLeavesTheRange() {
        for (d in listOf(-1e9, -540.0, -360.0, -180.0, -179.999, 0.0, 179.999, 180.0, 360.0, 540.0, 1e9)) {
            val w = Geo.wrapLon(d)
            assertThat(w).isAtLeast(-180.0)
            assertThat(w).isLessThan(180.0)
            assertThat(sin(Math.toRadians(w))).isWithin(1e-6).of(sin(Math.toRadians(d % 360.0)))
        }
    }
}
