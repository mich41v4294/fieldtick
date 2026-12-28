package app.fieldtick.audio

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AlarmSounds
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Which alarms the active quick sound profile lets sound (safety rule). */
class AlarmSoundsRuleTest {
    private fun alert(kind: AlertKind, level: AlarmLevel) = AudioAlert(kind, level)

    @Test fun `all alarms pass under the normal profiles`() {
        for (k in AlertKind.entries) assertThat(AudioOutputs.alarmAllowed(AlarmSounds.ALL, alert(k, AlarmLevel.NOTICE))).isTrue()
    }

    @Test fun `silent lets high alarms and link problems through but not lower levels`() {
        assertThat(AudioOutputs.alarmAllowed(AlarmSounds.CRITICAL, alert(AlertKind.DOSE_RATE, AlarmLevel.DANGER))).isTrue()
        assertThat(AudioOutputs.alarmAllowed(AlarmSounds.CRITICAL, alert(AlertKind.CONNECTION_LOST, AlarmLevel.CONNECTION_LOST))).isTrue()
        assertThat(AudioOutputs.alarmAllowed(AlarmSounds.CRITICAL, alert(AlertKind.NO_DATA, AlarmLevel.WARNING))).isTrue()
        assertThat(AudioOutputs.alarmAllowed(AlarmSounds.CRITICAL, alert(AlertKind.DOSE_RATE, AlarmLevel.WARNING))).isFalse()
        assertThat(AudioOutputs.alarmAllowed(AlarmSounds.CRITICAL, alert(AlertKind.HOTSPOT, AlarmLevel.NOTICE))).isFalse()
    }

    @Test fun `only an explicit no-alarm-sounds profile silences everything`() {
        for (k in AlertKind.entries) assertThat(AudioOutputs.alarmAllowed(AlarmSounds.OFF, alert(k, AlarmLevel.DANGER))).isFalse()
    }
}
