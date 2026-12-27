package app.fieldtick.signal.calibration

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OffsetShiftTest {
    @Test fun `a shift beyond both 5 keV and 2 sigma is large`() {
        assertThat(OffsetShift.isLargeShift(5.58, 17.6, 1.0)).isTrue()
        assertThat(OffsetShift.isLargeShift(5.58, 9.0, 0.5)).isFalse() // 3.4 keV: under the 5 keV floor
        assertThat(OffsetShift.isLargeShift(5.58, 12.0, 4.0)).isFalse() // 6.4 keV but within 2σ = 8
        assertThat(OffsetShift.isLargeShift(5.58, -7.0, 1.0)).isTrue() // downwards too
    }

    @Test fun `the two-peak refine from the field report is uncertain even though its shift is within 2 sigma`() {
        assertThat(OffsetShift.isLargeShift(5.58, 18.37, 6.88)).isFalse()
        assertThat(OffsetShift.isUncertain(6.88)).isTrue()
    }

    @Test fun `uncertainty is flagged above 5 keV only and unknown values never warn`() {
        assertThat(OffsetShift.isUncertain(5.0)).isFalse()
        assertThat(OffsetShift.isUncertain(5.01)).isTrue()
        assertThat(OffsetShift.isUncertain(Double.NaN)).isFalse()
        assertThat(OffsetShift.isLargeShift(Double.NaN, 3.0, 1.0)).isFalse()
        assertThat(OffsetShift.isLargeShift(5.58, 30.0, Double.NaN)).isTrue()
    }
}
