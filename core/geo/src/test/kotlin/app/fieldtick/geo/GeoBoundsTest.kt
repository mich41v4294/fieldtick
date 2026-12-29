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
