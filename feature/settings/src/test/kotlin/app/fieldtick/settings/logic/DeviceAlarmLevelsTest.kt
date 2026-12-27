package app.fieldtick.settings.logic

import app.fieldtick.settings.DeviceAlarmQuantity
import app.fieldtick.settings.DeviceAlarmRangeUi
import app.fieldtick.settings.DeviceControlsUi
import app.fieldtick.settings.DeviceCountUnitUi
import app.fieldtick.settings.DeviceDoseUnitUi
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Locale

class DeviceAlarmLevelsTest {
    private val dr = DeviceAlarmQuantity.DOSE_RATE
    private val ds = DeviceAlarmQuantity.DOSE
    private val cr = DeviceAlarmQuantity.COUNT_RATE

    @Test
    fun unitsFollowTheDetectorDisplay() {
        assertThat(DeviceAlarmLevels.toShown(dr, 0.4, DeviceDoseUnitUi.ROENTGEN, null)).isWithin(1e-9).of(40.0)
        assertThat(DeviceAlarmLevels.fromShown(ds, 150.0, DeviceDoseUnitUi.ROENTGEN, null)).isWithin(1e-9).of(1.5)
        assertThat(DeviceAlarmLevels.toShown(cr, 20.0, null, DeviceCountUnitUi.CPM)).isWithin(1e-9).of(1200.0)
        assertThat(DeviceAlarmLevels.unit(dr, DeviceDoseUnitUi.SIEVERT, null)).isEqualTo("\u03BCSv/h")
        assertThat(DeviceAlarmLevels.unit(cr, null, DeviceCountUnitUi.CPM)).isEqualTo("cpm")
        assertThat(DeviceAlarmLevels.label(ds, 9_999_999.99, DeviceDoseUnitUi.SIEVERT, null, Locale.US)).isEqualTo("10 Sv")
        assertThat(DeviceAlarmLevels.label(dr, 12.0, DeviceDoseUnitUi.ROENTGEN, null, Locale.US)).isEqualTo("1.2 mR/h")
        assertThat(DeviceAlarmLevels.label(dr, 0.4, DeviceDoseUnitUi.SIEVERT, null, Locale.US)).isEqualTo("0.4 \u03BCSv/h")
    }

    @Test
    fun validationUsesTheDeviceRangeAndTheOtherLevel() {
        val c = DeviceControlsUi(deviceAlarm1MicroSvH = 0.4, deviceAlarm2MicroSvH = 1.2)
        val range = DeviceAlarmRangeUi(0.01, 400.0, 0.01)
        assertThat(DeviceAlarmLevels.validate(dr, 1, 1.0, c, range)).isNull()
        assertThat(DeviceAlarmLevels.validate(dr, 1, 1.2, c, range)).isNull() // equal is allowed
        assertThat(DeviceAlarmLevels.validate(dr, 1, 2.0, c, range)).isEqualTo(DeviceAlarmLevels.Issue.ABOVE_LEVEL_2)
        assertThat(DeviceAlarmLevels.validate(dr, 2, 0.3, c, range)).isEqualTo(DeviceAlarmLevels.Issue.BELOW_LEVEL_1)
        assertThat(DeviceAlarmLevels.validate(dr, 2, 500.0, c, range)).isEqualTo(DeviceAlarmLevels.Issue.OUT_OF_RANGE)
        assertThat(DeviceAlarmLevels.validate(dr, 1, 0.001, c, range)).isEqualTo(DeviceAlarmLevels.Issue.OUT_OF_RANGE)
        assertThat(DeviceAlarmLevels.validate(dr, 1, 0.0, c, null)).isEqualTo(DeviceAlarmLevels.Issue.OUT_OF_RANGE)
        assertThat(DeviceAlarmLevels.validate(cr, 1, 5.0, DeviceControlsUi(), null)).isNull()
    }
}
