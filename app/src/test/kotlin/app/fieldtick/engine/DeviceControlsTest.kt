package app.fieldtick.engine

import app.fieldtick.model.AlarmConfig
import app.fieldtick.protocol.CtrlBits
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DeviceControlsTest {
    @Test
    fun backupTargetClicksOffAlarmsOn() {
        val t = DeviceControls.backupTarget(AlarmConfig(doseRateNotice = 1.0, doseRateWarning = 10.0, doseRateDanger = 100.0))
        assertThat(t.soundCtrl.toInt() and CtrlBits.CLICKS).isEqualTo(0)
        assertThat(t.vibroCtrl.toInt() and CtrlBits.CLICKS).isEqualTo(0)
        assertThat(t.soundCtrl.toInt() and CtrlBits.DOSE_RATE_ALARM_1).isNotEqualTo(0)
        assertThat(t.soundCtrl.toInt() and CtrlBits.BUTTONS).isEqualTo(0)
        assertThat(t.soundOn).isEqualTo(1)
        assertThat(t.vibroOn).isEqualTo(1)
        // Device ALARM1/ALARM2 are mirrored as WARNING/DANGER: they get the WARNING/DANGER thresholds.
        assertThat(t.doseRateLevel1MicroRH).isEqualTo(1_000)
        assertThat(t.doseRateLevel2MicroRH).isEqualTo(10_000)
    }

    @Test
    fun levelsAreClamped() {
        val t = DeviceControls.backupTarget(AlarmConfig(doseRateWarning = 0.0, doseRateDanger = Double.MAX_VALUE))
        assertThat(t.doseRateLevel1MicroRH).isEqualTo(1)
        assertThat(t.doseRateLevel2MicroRH).isEqualTo(1_000_000)
    }
}
