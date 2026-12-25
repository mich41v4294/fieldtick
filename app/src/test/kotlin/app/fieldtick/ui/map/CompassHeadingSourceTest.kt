package app.fieldtick.ui.map

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CompassHeadingSourceTest {
    @Test
    fun `Android azimuth is converted to clockwise heading`() {
        // SensorManager azimuth is counter-clockwise positive: N=0, W=90, S=180, E=270.
        assertThat(CompassHeadingSource.headingFromAndroidAzimuth(Math.toRadians(0.0))).isEqualTo(0f)
        assertThat(CompassHeadingSource.headingFromAndroidAzimuth(Math.toRadians(90.0))).isEqualTo(270f)
        assertThat(CompassHeadingSource.headingFromAndroidAzimuth(Math.toRadians(180.0))).isEqualTo(180f)
        assertThat(CompassHeadingSource.headingFromAndroidAzimuth(Math.toRadians(270.0))).isEqualTo(90f)
    }
}
