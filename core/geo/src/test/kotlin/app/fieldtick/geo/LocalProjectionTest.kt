package app.fieldtick.geo

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.random.Random

class LocalProjectionTest {
    @Test fun `origin maps to zero`() {
        val p = LocalProjection(50.0, 14.0)
        val xy = p.toXY(GeoPoint(50.0, 14.0))
        assertThat(xy.x).isEqualTo(0.0)
        assertThat(xy.y).isEqualTo(0.0)
    }

    @Test fun `axes are east and north in metres`() {
        val p = LocalProjection(0.0, 0.0)
        assertThat(p.y(1.0)).isWithin(1e-6).of(Geo.METERS_PER_DEG_LAT)
        assertThat(p.x(1.0)).isWithin(1e-6).of(Geo.METERS_PER_DEG_LAT)
        assertThat(p.y(-1.0)).isLessThan(0.0)
        assertThat(p.x(-1.0)).isLessThan(0.0)
    }

    @Test fun `round trip error is far below a millimetre`() {
        val rnd = Random(7)
        for (lat0 in listOf(-80.0, -45.0, 0.0, 50.0, 80.0)) {
            val p = LocalProjection(lat0, 14.0)
            repeat(200) {
                val g = GeoPoint(lat0 + rnd.nextDouble(-0.05, 0.05), 14.0 + rnd.nextDouble(-0.05, 0.05))
                val back = p.toGeo(p.toXY(g))
                assertThat(Geo.distanceM(g, back)).isLessThan(1e-3)
            }
        }
    }

    @Test fun `local distances agree with haversine within 0_1 percent up to 5 km`() {
        val rnd = Random(11)
        for (lat0 in listOf(0.0, 50.0, 65.0)) {
            val p = LocalProjection(lat0, 14.0)
            repeat(200) {
                val a = GeoPoint(lat0 + rnd.nextDouble(-0.02, 0.02), 14.0 + rnd.nextDouble(-0.03, 0.03))
                val b = GeoPoint(lat0 + rnd.nextDouble(-0.02, 0.02), 14.0 + rnd.nextDouble(-0.03, 0.03))
                val pa = p.toXY(a)
                val pb = p.toXY(b)
                val planar = kotlin.math.hypot(pa.x - pb.x, pa.y - pb.y)
                val sphere = Geo.distanceM(a, b)
                assertThat(planar).isWithin(0.001 * sphere + 0.01).of(sphere)
            }
        }
    }

    @Test fun `antimeridian stays contiguous`() {
        val p = LocalProjection(10.0, 179.99)
        val east = p.toXY(GeoPoint(10.0, -179.99))
        assertThat(east.x).isWithin(1e-6).of(0.02 * Geo.metersPerDegLon(10.0))
        assertThat(p.toGeo(east).lon).isWithin(1e-9).of(-179.99)
    }

    @Test fun `poles are finite`() {
        val p = LocalProjection(90.0, 0.0)
        assertThat(p.x(10.0).isFinite()).isTrue()
        assertThat(p.lat(1e12)).isEqualTo(90.0)
        assertThat(p.lat(-1e12)).isAtLeast(-90.0)
    }

    @Test fun `around centres on the bounding box across the antimeridian`() {
        val p = LocalProjection.around(listOf(GeoPoint(10.0, 179.0), GeoPoint(12.0, -179.0)))
        assertThat(p.originLat).isEqualTo(11.0)
        assertThat(Geo.wrapLonDelta(p.originLon - 180.0)).isWithin(1e-9).of(0.0)
    }
}
