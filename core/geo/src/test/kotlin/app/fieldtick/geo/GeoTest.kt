package app.fieldtick.geo

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.PI

class GeoTest {
    @Test fun `constants derive from one radius`() {
        assertThat(Geo.EARTH_RADIUS_M).isEqualTo(6_371_008.8)
        assertThat(Geo.METERS_PER_DEG_LAT).isWithin(1e-6).of(111_195.080234)
        assertThat(Geo.METERS_PER_DEG_LAT).isEqualTo(6_371_008.8 * PI / 180.0)
    }

    @Test fun `metres per degree of longitude shrinks with latitude`() {
        assertThat(Geo.metersPerDegLon(0.0)).isEqualTo(Geo.METERS_PER_DEG_LAT)
        assertThat(Geo.metersPerDegLon(60.0)).isWithin(1e-6).of(Geo.METERS_PER_DEG_LAT / 2)
        assertThat(Geo.metersPerDegLon(90.0)).isGreaterThan(0.0)
        assertThat(Geo.metersPerDegLon(-60.0)).isWithin(1e-6).of(Geo.METERS_PER_DEG_LAT / 2)
    }

    @Test fun `known city pairs`() {
        // Prague - Vienna ~ 252 km, London - Paris ~ 343.5 km, New York - Los Angeles ~ 3936 km (spherical).
        assertThat(Geo.distanceM(50.0755, 14.4378, 48.2082, 16.3738)).isWithin(2_000.0).of(252_000.0)
        assertThat(Geo.distanceM(51.5074, -0.1278, 48.8566, 2.3522)).isWithin(1_500.0).of(343_500.0)
        assertThat(Geo.distanceM(40.7128, -74.0060, 34.0522, -118.2437)).isWithin(15_000.0).of(3_936_000.0)
    }

    @Test fun `one degree of latitude equals the constant`() {
        assertThat(Geo.distanceM(10.0, 20.0, 11.0, 20.0)).isWithin(1e-6).of(Geo.METERS_PER_DEG_LAT)
    }

    @Test fun `symmetric and zero for identical points`() {
        assertThat(Geo.distanceM(50.0, 14.0, 50.0, 14.0)).isEqualTo(0.0)
        assertThat(Geo.distanceM(50.0, 14.0, 49.0, 15.0)).isEqualTo(Geo.distanceM(49.0, 15.0, 50.0, 14.0))
    }

    @Test fun `antimeridian takes the short way round`() {
        val across = Geo.distanceM(0.0, 179.5, 0.0, -179.5)
        assertThat(across).isWithin(1e-6).of(Geo.METERS_PER_DEG_LAT)
        assertThat(Geo.distanceM(0.0, 180.0, 0.0, -180.0)).isWithin(1e-6).of(0.0)
    }

    @Test fun `poles and antipodes never give NaN`() {
        assertThat(Geo.distanceM(90.0, 0.0, -90.0, 0.0)).isWithin(1e-3).of(PI * Geo.EARTH_RADIUS_M)
        assertThat(Geo.distanceM(0.0, 0.0, 0.0, 180.0)).isWithin(1e-3).of(PI * Geo.EARTH_RADIUS_M)
        assertThat(Geo.distanceM(90.0, 0.0, 90.0, 123.0)).isWithin(1e-6).of(0.0)
        assertThat(Geo.distanceM(89.999999, 10.0, 89.999999, -170.0)).isWithin(0.5).of(0.2)
    }

    @Test fun `bearing quadrants`() {
        val o = GeoPoint(0.0, 0.0)
        assertThat(Geo.bearingDeg(o, GeoPoint(1.0, 0.0))).isWithin(1e-9).of(0.0)
        assertThat(Geo.bearingDeg(o, GeoPoint(0.0, 1.0))).isWithin(1e-9).of(90.0)
        assertThat(Geo.bearingDeg(o, GeoPoint(-1.0, 0.0))).isWithin(1e-9).of(180.0)
        assertThat(Geo.bearingDeg(o, GeoPoint(0.0, -1.0))).isWithin(1e-9).of(270.0)
        assertThat(Geo.bearingDeg(o, GeoPoint(1.0, 1.0))).isWithin(0.01).of(45.0)
        assertThat(Geo.bearingDeg(o, GeoPoint(-1.0, 1.0))).isWithin(0.01).of(135.0)
        assertThat(Geo.bearingDeg(o, GeoPoint(-1.0, -1.0))).isWithin(0.01).of(225.0)
        assertThat(Geo.bearingDeg(o, GeoPoint(1.0, -1.0))).isWithin(0.01).of(315.0)
    }

    @Test fun `bearing across the antimeridian points east`() {
        assertThat(Geo.bearingDeg(GeoPoint(0.0, 179.5), GeoPoint(0.0, -179.5))).isWithin(1e-9).of(90.0)
        assertThat(Geo.bearingDeg(GeoPoint(0.0, -179.5), GeoPoint(0.0, 179.5))).isWithin(1e-9).of(270.0)
    }

    @Test fun `bearing from the pole stays in range`() {
        val b = Geo.bearingDeg(GeoPoint(90.0, 0.0), GeoPoint(80.0, 30.0))
        assertThat(b).isAtLeast(0.0)
        assertThat(b).isLessThan(360.0)
    }

    @Test fun `destination inverts distance and bearing`() {
        val a = GeoPoint(50.1, 14.4)
        for (bearing in listOf(0.0, 33.0, 90.0, 181.0, 270.0, 359.0)) {
            val b = Geo.destination(a, bearing, 12_345.0)
            assertThat(Geo.distanceM(a, b)).isWithin(0.01).of(12_345.0)
            assertThat(Geo.bearingDeg(a, b)).isWithin(0.01).of(bearing)
        }
    }

    @Test fun `destination wraps across the antimeridian`() {
        val b = Geo.destination(GeoPoint(0.0, 179.9), 90.0, 50_000.0)
        assertThat(b.lon).isLessThan(0.0)
        assertThat(b.lon).isAtLeast(-180.0)
        assertThat(b.lon).isWithin(1e-6).of(179.9 + 50_000.0 / Geo.METERS_PER_DEG_LAT - 360.0)
    }

    @Test fun `longitude wrapping`() {
        assertThat(Geo.wrapLon(190.0)).isEqualTo(-170.0)
        assertThat(Geo.wrapLon(-190.0)).isEqualTo(170.0)
        assertThat(Geo.wrapLon(180.0)).isEqualTo(-180.0)
        assertThat(Geo.wrapLon(-180.0)).isEqualTo(-180.0)
        assertThat(Geo.wrapLon(540.0)).isEqualTo(-180.0)
        assertThat(Geo.wrapLonDelta(10.0)).isEqualTo(10.0)
    }

    @Test fun `angle normalisation folds into 0-360`() {
        assertThat(Geo.normalizeDeg(-10.0)).isWithin(1e-9).of(350.0)
        assertThat(Geo.normalizeDeg(720.0)).isWithin(1e-9).of(0.0)
        assertThat(Geo.normalizeDeg(360.0)).isWithin(1e-9).of(0.0)
        assertThat(Geo.normalizeDeg(Double.NaN)).isEqualTo(0.0)
        assertThat(Geo.normalizeDeg(Double.POSITIVE_INFINITY)).isEqualTo(0.0)
    }

    @Test fun `compass index rounds to the nearest of the eight points`() {
        assertThat(Geo.compassIndex(0.0)).isEqualTo(0)
        assertThat(Geo.compassIndex(359.9)).isEqualTo(0) // wraps to N
        assertThat(Geo.compassIndex(22.4)).isEqualTo(0)
        assertThat(Geo.compassIndex(22.5)).isEqualTo(1) // boundary rounds up, as the previous roundToInt forms did
        assertThat(Geo.compassIndex(90.0)).isEqualTo(2)
        assertThat(Geo.compassIndex(180.0)).isEqualTo(4)
        assertThat(Geo.compassIndex(270.0)).isEqualTo(6)
        assertThat(Geo.compassIndex(337.4)).isEqualTo(7)
        assertThat(Geo.compassIndex(337.6)).isEqualTo(0) // past the 337.5 boundary: N again
        assertThat(Geo.compassIndex(-90.0)).isEqualTo(6)
        assertThat(Geo.compassIndex(Double.NaN)).isEqualTo(0)
    }

    @Test fun `the local projection exposes its longitude scale`() {
        val p = LocalProjection(50.0, 14.0)
        assertThat(p.metersPerLonDeg).isWithin(1e-9).of(Geo.METERS_PER_DEG_LAT * Math.cos(Math.toRadians(50.0)))
        // The same projection round-trips through the scale it exposes.
        assertThat(p.lon(p.x(14.5))).isWithin(1e-9).of(14.5)
    }

    @Test fun `a non-finite bearing difference folds to zero instead of NaN`() {
        assertThat(Geo.relativeDeg(Double.NaN, 10.0)).isEqualTo(0.0)
        assertThat(Geo.relativeDeg(10.0, Double.POSITIVE_INFINITY)).isEqualTo(0.0)
        assertThat(Geo.relativeDeg(350.0, 10.0)).isEqualTo(-20.0)
    }
}
