package app.fieldtick.alarms

import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.AlarmLevel
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DeviceAlarmLevelsLadderTest {
    private fun of(l1: Double?, l2: Double?, cfg: AlarmConfig) = DeviceAlarmLevels.forDoseRateRegisters(l1, l2, cfg)

    @Test fun `registers map onto the shared ladder with 1 percent slack and a NOTICE floor`() {
        val cfg = AlarmConfig()
        assertThat(of(0.5, 9.95, cfg)[DeviceAlarmKind.DOSE_RATE_ALARM1]).isEqualTo(AlarmLevel.NOTICE)
        assertThat(of(0.5, 9.95, cfg)[DeviceAlarmKind.DOSE_RATE_ALARM2]).isEqualTo(AlarmLevel.WARNING)
        assertThat(of(99.5, 200.0, cfg)[DeviceAlarmKind.DOSE_RATE_ALARM1]).isEqualTo(AlarmLevel.DANGER)
    }

    @Test fun `disabled rungs of the app ladder are skipped`() {
        val cfg = AlarmConfig(doseRateWarning = 0.0, doseRateDanger = 0.0)
        assertThat(of(50.0, 500.0, cfg)[DeviceAlarmKind.DOSE_RATE_ALARM2]).isEqualTo(AlarmLevel.NOTICE)
        assertThat(of(null, Double.NaN, cfg)[DeviceAlarmKind.DOSE_RATE_ALARM1]).isEqualTo(AlarmLevel.NOTICE)
    }
}
