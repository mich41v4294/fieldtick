package app.fieldtick.geo

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GeoBoundsTest {
    @Test fun `of collects the extent`() {
        val b = GeoBounds.of(listOf(GeoPoint(1.0, 2.0), GeoPoint(-3.0, 8.0), GeoPoint(0.0, -4.0)))!!
        assertThat(b).isEqualTo(GeoBounds(-3.0, -4.0, 1.0, 8.0))
        assertThat(b.center).isEqualTo(GeoPoint(-1.0, 2.0))
        assertThat(b.isValid).isTrue()
        assertThat(GeoPoint(0.0, 0.0) in b).isTrue()
        assertThat(GeoPoint(2.0, 0.0) in b).isFalse()
    }

    @Test fun `empty has no bounds`() {
        assertThat(GeoBounds.of(emptyList())).isNull()
    }

    @Test fun `validity`() {
        assertThat(GeoBounds(10.0, 0.0, 5.0, 1.0).isValid).isFalse()
        assertThat(GeoBounds(0.0, 0.0, 91.0, 1.0).isValid).isFalse()
        assertThat(GeoBounds(0.0, Double.NaN, 1.0, 1.0).isValid).isFalse()
        assertThat(GeoPoint(91.0, 0.0).isValid).isFalse()
        assertThat(GeoPoint(Double.NaN, 0.0).isValid).isFalse()
        assertThat(GeoPoint(-90.0, 180.0).isValid).isTrue()
    }
}

class GeoBoundsMapApiTest {
    @Test fun `of skips invalid points`() {
        val b = GeoBounds.of(listOf(GeoPoint(50.0, 14.0), GeoPoint(50.1, 14.2), GeoPoint(Double.NaN, 0.0), GeoPoint(95.0, 0.0)))!!
        assertThat(b).isEqualTo(GeoBounds(50.0, 14.0, 50.1, 14.2))
        assertThat(GeoBounds.of(listOf(GeoPoint(Double.NaN, 0.0)))).isNull()
    }

    @Test fun `set operations`() {
        val a = GeoBounds(0.0, 0.0, 2.0, 2.0)
        val b = GeoBounds(1.0, 1.0, 3.0, 3.0)
        assertThat(a.intersects(b)).isTrue()
        assertThat(a.intersect(b)).isEqualTo(GeoBounds(1.0, 1.0, 2.0, 2.0))
        assertThat(a.intersect(GeoBounds(5.0, 5.0, 6.0, 6.0))).isNull()
        assertThat(a.union(b)).isEqualTo(GeoBounds(0.0, 0.0, 3.0, 3.0))
        assertThat(a.including(GeoPoint(-1.0, 5.0))).isEqualTo(GeoBounds(-1.0, 0.0, 2.0, 5.0))
    }

    @Test fun `expandedBy grows by metres and clamps`() {
        val a = GeoBounds(50.0, 14.0, 50.1, 14.1).expandedBy(1000.0)
        assertThat(a.south).isWithin(1e-6).of(50.0 - 1000.0 / Geo.METERS_PER_DEG_LAT)
        assertThat(GeoBounds(84.9, 179.9, 85.0, 180.0).expandedBy(1e7).north).isEqualTo(85.0511)
        assertThat(a.widthMeters).isGreaterThan(7000.0)
    }
}

class CoordinatesTest {
    @Test fun `valid is range plus finite and keeps the null island`() {
        assertThat(Coordinates.isValid(0.0, 0.0)).isTrue()
        assertThat(Coordinates.isValid(90.0, -180.0)).isTrue()
        assertThat(Coordinates.isValid(90.1, 0.0)).isFalse()
        assertThat(Coordinates.isValid(0.0, 180.1)).isFalse()
        assertThat(Coordinates.isValid(Double.NaN, 0.0)).isFalse()
        assertThat(Coordinates.isValid(0.0, Double.POSITIVE_INFINITY)).isFalse()
    }

    @Test fun `usable additionally rejects exactly the null island`() {
        assertThat(Coordinates.isUsable(0.0, 0.0)).isFalse()
        assertThat(Coordinates.isUsable(-0.0, 0.0)).isFalse()
        assertThat(Coordinates.isUsable(0.0, 0.0001)).isTrue()
        assertThat(Coordinates.isUsable(50.0, 14.0)).isTrue()
        assertThat(Coordinates.isUsable(100.0, 14.0)).isFalse()
        assertThat(GeoPoint(0.0, 0.0).isUsable).isFalse()
        assertThat(GeoPoint(0.0, 0.0).isValid).isTrue()
    }
}
