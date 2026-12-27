package app.fieldtick.notify

import android.app.NotificationManager
import android.media.AudioManager
import app.fieldtick.model.AlarmLevel
import app.fieldtick.wearbridge.HapticPatterns
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AlarmVibrationTest {
    private fun may(
        importance: Int? = NotificationManager.IMPORTANCE_HIGH,
        vibrates: Boolean = true,
        blocked: Boolean = false,
        ringer: Int = AudioManager.RINGER_MODE_NORMAL,
        dnd: Int = NotificationManager.INTERRUPTION_FILTER_ALL,
        bypass: Boolean = false,
    ) = AlarmVibration.mayVibrate(importance, vibrates, blocked, ringer, dnd, bypass)

    @Test fun everyLevelHasItsOwnWaveformAndNoneHasNone() {
        assertThat(AlarmVibration.waveform(AlarmLevel.NONE)).isNull()
        val shapes = listOf(AlarmLevel.NOTICE, AlarmLevel.WARNING, AlarmLevel.DANGER, AlarmLevel.CONNECTION_LOST).map { level ->
            val w = AlarmVibration.waveform(level)!!
            assertThat(w.amplitudes.size).isEqualTo(w.timings.size)
            w.timings.toList()
        }
        assertThat(shapes.toSet()).hasSize(4)
    }

    @Test fun onlyTheHighAlarmIsRepeated() {
        val once = HapticPatterns.forLevel(AlarmLevel.DANGER).size
        assertThat(AlarmVibration.waveform(AlarmLevel.DANGER)!!.timings.size).isEqualTo(once * HapticPatterns.DANGER_REPEATS)
        for (level in listOf(AlarmLevel.NOTICE, AlarmLevel.WARNING, AlarmLevel.CONNECTION_LOST)) {
            assertThat(AlarmVibration.waveform(level)!!.timings.toList()).isEqualTo(HapticPatterns.forLevel(level).toList())
        }
    }

    @Test fun vibratesWhenEverythingAllowsIt() {
        assertThat(may()).isTrue()
        assertThat(may(importance = null)).isTrue() // channel not created yet
        assertThat(may(ringer = AudioManager.RINGER_MODE_VIBRATE)).isTrue()
    }

    @Test fun respectsTheUsersNotificationAndChannelSettings() {
        assertThat(may(blocked = true)).isFalse()
        assertThat(may(importance = NotificationManager.IMPORTANCE_NONE)).isFalse()
        assertThat(may(vibrates = false)).isFalse()
        assertThat(may(ringer = AudioManager.RINGER_MODE_SILENT)).isFalse()
    }

    @Test fun doNotDisturbBlocksOnlyTotalSilenceUnlessTheChannelBypasses() {
        assertThat(may(dnd = NotificationManager.INTERRUPTION_FILTER_NONE)).isFalse()
        assertThat(may(dnd = NotificationManager.INTERRUPTION_FILTER_NONE, bypass = true)).isTrue()
        assertThat(may(dnd = NotificationManager.INTERRUPTION_FILTER_ALARMS)).isTrue()
        assertThat(may(dnd = NotificationManager.INTERRUPTION_FILTER_PRIORITY)).isTrue()
    }
}
