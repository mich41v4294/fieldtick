package app.fieldtick.geo

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FixQualityTest {
    /** The presets replace literals that shipped; changing one is a behaviour change and must be deliberate. */
    @Test fun `presets keep the shipped values and their order`() {
        assertThat(FixQuality.TRACK_DISPLAY_M).isEqualTo(30f)
        assertThat(FixQuality.TRACK_RECORDING_AND_HEAT_M).isEqualTo(25f)
        assertThat(FixQuality.PEAK_AND_AREA_M).isEqualTo(15f)
        assertThat(FixQuality.DISTANCE_M).isEqualTo(50.0)
        assertThat(PathLength.MAX_WALKING_MPS).isEqualTo(40.0)
        assertThat(FixQuality.PEAK_AND_AREA_M).isLessThan(FixQuality.TRACK_RECORDING_AND_HEAT_M)
        assertThat(FixQuality.TRACK_RECORDING_AND_HEAT_M).isLessThan(FixQuality.TRACK_DISPLAY_M)
        assertThat(FixQuality.TRACK_DISPLAY_M.toDouble()).isLessThan(FixQuality.DISTANCE_M)
    }
}
