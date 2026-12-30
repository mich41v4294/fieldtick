package app.fieldtick.location

import com.google.common.truth.Truth.assertThat
import app.fieldtick.geo.Geo
import org.junit.Test

class GeoFixDistanceTest {
    @Test fun `one degree of latitude is about 111 km`() {
        assertThat(Geo.distanceM(50.0, 14.0, 51.0, 14.0)).isWithin(50.0).of(111_195.0)
    }

    @Test fun `zero distance for identical points`() {
        assertThat(Geo.distanceM(50.0, 14.0, 50.0, 14.0)).isEqualTo(0.0)
    }

    @Test fun `helper offsets are metric`() {
        assertThat(fixAt(0.0).distanceTo(fixAt(1.0, northM = 30.0, eastM = 40.0))).isWithin(0.05).of(50.0)
    }

    @Test fun `antipodal points do not produce NaN`() {
        assertThat(Geo.distanceM(0.0, 0.0, 0.0, 180.0)).isWithin(1.0).of(Math.PI * Geo.EARTH_RADIUS_M)
    }
}
