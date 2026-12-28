package app.fieldtick.ui.map

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CompassHeadingSourceTest {
    @Test
    fun `Android azimuth is converted to clockwise heading`() {
        // SensorManager.getOrientation: east is +pi/2 and west is -pi/2.
        assertThat(CompassHeadingSource.headingFromAndroidAzimuth(Math.toRadians(0.0))).isEqualTo(0f)
        assertThat(CompassHeadingSource.headingFromAndroidAzimuth(Math.toRadians(90.0))).isEqualTo(90f)
        assertThat(CompassHeadingSource.headingFromAndroidAzimuth(Math.toRadians(180.0))).isEqualTo(180f)
        assertThat(CompassHeadingSource.headingFromAndroidAzimuth(Math.toRadians(-90.0))).isEqualTo(270f)
    }

    @Test
    fun `jitter is not a turn, a real turn is, also across north`() {
        assertThat(CompassHeadingSource.isTurn(100f, 101.5f)).isFalse()
        assertThat(CompassHeadingSource.isTurn(100f, 104f)).isTrue()
        assertThat(CompassHeadingSource.isTurn(359f, 1f)).isFalse()
        assertThat(CompassHeadingSource.isTurn(358f, 3f)).isTrue()
    }
}
