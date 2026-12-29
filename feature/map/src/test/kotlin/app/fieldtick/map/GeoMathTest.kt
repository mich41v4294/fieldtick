package app.fieldtick.map

import app.fieldtick.geo.LocalProjection
import app.fieldtick.geo.WebMercator
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GeoMathTest {
    @Test
    fun `haversine distance matches known city pair`() {
        // Prague (50.0755, 14.4378) → Brno (49.1951, 16.6068): ≈ 185 km great-circle.
        val d = GeoMath.distanceMeters(50.0755, 14.4378, 49.1951, 16.6068)
        assertThat(d).isWithin(1_500.0).of(185_000.0)
    }

    @Test
    fun `short distances are metre accurate`() {
        val d = GeoMath.distanceMeters(50.0, 14.0, 50.0 + 10.0 / 111_195.0, 14.0)
        assertThat(d).isWithin(0.05).of(10.0)
        assertThat(GeoMath.distanceMeters(50.0, 14.0, 50.0, 14.0)).isEqualTo(0.0)
    }

    @Test
    fun `bearing cardinal directions`() {
        assertThat(GeoMath.bearingDeg(50.0, 14.0, 50.01, 14.0)).isWithin(1e-6).of(0.0)
        assertThat(GeoMath.bearingDeg(50.0, 14.0, 50.0, 14.01)).isWithin(0.01).of(90.0)
        assertThat(GeoMath.bearingDeg(50.0, 14.0, 49.99, 14.0)).isWithin(1e-6).of(180.0)
        assertThat(GeoMath.bearingDeg(50.0, 14.0, 50.0, 13.99)).isWithin(0.01).of(270.0)
    }

    @Test
    fun `normalize and relative angles fold correctly`() {
        assertThat(GeoMath.normalizeDeg(-10.0)).isWithin(1e-9).of(350.0)
        assertThat(GeoMath.normalizeDeg(720.0)).isWithin(1e-9).of(0.0)
        assertThat(GeoMath.normalizeDeg(Double.NaN)).isEqualTo(0.0)
        assertThat(GeoMath.relativeDeg(10.0, 350.0)).isWithin(1e-9).of(20.0)
        assertThat(GeoMath.relativeDeg(350.0, 10.0)).isWithin(1e-9).of(-20.0)
        assertThat(GeoMath.relativeDeg(180.0, 0.0)).isWithin(1e-9).of(180.0)
        assertThat(GeoMath.relativeDeg(0.0, 180.0)).isWithin(1e-9).of(180.0)
    }

    @Test
    fun `cardinal names`() {
        assertThat(GeoMath.cardinal(0.0)).isEqualTo("N")
        assertThat(GeoMath.cardinal(359.0)).isEqualTo("N")
        assertThat(GeoMath.cardinal(44.0)).isEqualTo("NE")
        assertThat(GeoMath.cardinal(90.0)).isEqualTo("E")
        assertThat(GeoMath.cardinal(200.0)).isEqualTo("S")
        assertThat(GeoMath.cardinal(-90.0)).isEqualTo("W")
    }

    @Test
    fun `distance formatting`() {
        assertThat(GeoMath.formatDistance(7.4)).isEqualTo("7\u00A0m")
        assertThat(GeoMath.formatDistance(87.0)).isEqualTo("87\u00A0m")
        assertThat(GeoMath.formatDistance(123.0)).isEqualTo("120\u00A0m")
        assertThat(GeoMath.formatDistance(996.0)).isEqualTo("1.0\u00A0km")
        assertThat(GeoMath.formatDistance(1_240.0)).isEqualTo("1.2\u00A0km")
        assertThat(GeoMath.formatDistance(12_600.0)).isEqualTo("13\u00A0km")
        assertThat(GeoMath.formatDistance(Double.NaN)).isEqualTo("–")
    }

    @Test
    fun `destination round trips with distance and bearing`() {
        val p = GeoMath.destination(49.5, 18.0, 37.0, 250.0)
        assertThat(GeoMath.distanceMeters(49.5, 18.0, p.lat, p.lon)).isWithin(0.01).of(250.0)
        assertThat(GeoMath.bearingDeg(49.5, 18.0, p.lat, p.lon)).isWithin(0.01).of(37.0)
    }

    @Test
    fun `slippy tile maths round trips`() {
        val z = 14
        val x = WebMercator.lonToTileX(14.4378, z)
        val y = WebMercator.latToTileY(50.0755, z)
        assertThat(x.toInt()).isEqualTo(8849)
        assertThat(y.toInt()).isEqualTo(5551)
        assertThat(WebMercator.tileXToLon(x, z)).isWithin(1e-9).of(14.4378)
        assertThat(WebMercator.tileYToLat(y, z)).isWithin(1e-9).of(50.0755)
        val b = WebMercator.tileBounds(z, 8849, 5551)
        assertThat(LatLon(50.0755, 14.4378) in b).isTrue()
        assertThat(b.north).isGreaterThan(b.south)
    }

    @Test
    fun `local projection is metric and circle has the right radius`() {
        val proj = LocalProjection(50.0, 14.0)
        assertThat(proj.y(50.0 + 1.0 / app.fieldtick.geo.Geo.METERS_PER_DEG_LAT)).isWithin(1e-6).of(1.0)
        assertThat(proj.lat(proj.y(50.123))).isWithin(1e-12).of(50.123)
        assertThat(proj.lon(proj.x(14.456))).isWithin(1e-12).of(14.456)
        val ring = proj.circle(50.0, 14.0, 20.0, 36)
        assertThat(ring).hasSize(37)
        assertThat(ring.first()).isEqualTo(ring.last())
        for (p in ring) assertThat(GeoMath.distanceMeters(50.0, 14.0, p.lat, p.lon)).isWithin(0.2).of(20.0)
    }

    @Test
    fun `bounds helpers`() {
        val b = GeoBounds.of(listOf(LatLon(50.0, 14.0), LatLon(50.1, 14.2), LatLon(Double.NaN, 0.0)))!!
        assertThat(b).isEqualTo(GeoBounds(50.0, 14.0, 50.1, 14.2))
        assertThat(GeoBounds.of(emptyList())).isNull()
        assertThat(b.intersect(GeoBounds(50.05, 14.1, 51.0, 15.0))).isEqualTo(GeoBounds(50.05, 14.1, 50.1, 14.2))
        assertThat(b.intersect(GeoBounds(51.0, 14.0, 52.0, 15.0))).isNull()
        val e = b.expandedBy(100.0)
        assertThat(GeoMath.distanceMeters(e.south, 14.1, b.south, 14.1)).isWithin(0.5).of(100.0)
        assertThat(b.heightMeters).isWithin(50.0).of(11_120.0)
        assertThat(b.including(LatLon(49.0, 14.1)).south).isEqualTo(49.0)
    }
}
