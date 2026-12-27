package app.fieldtick.engine.android

import app.fieldtick.model.AlarmLevel
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AlarmAlertGateTest {
    private val min = 60_000L

    @Test fun newAlarmIsNoisyAndRepeatsAtTheSameLevelAreQuiet() {
        val g = AlarmAlertGate()
        assertThat(g.noisy(AlarmLevel.WARNING, alert = true, nowMs = 0)).isTrue()
        // The engine re-announces every minute: only the same notification is updated, silently.
        for (i in 1..9) assertThat(g.noisy(AlarmLevel.WARNING, alert = true, nowMs = i * min)).isFalse()
    }

    @Test fun escalationIsNoisyAgain() {
        val g = AlarmAlertGate()
        assertThat(g.noisy(AlarmLevel.WARNING, true, 0)).isTrue()
        assertThat(g.noisy(AlarmLevel.DANGER, true, min)).isTrue()
        assertThat(g.noisy(AlarmLevel.WARNING, true, 2 * min)).isFalse() // de-escalation is not news
    }

    @Test fun reminderAfterTenMinutesAndNewEpisodeAfterCancel() {
        val g = AlarmAlertGate()
        assertThat(g.noisy(AlarmLevel.WARNING, true, 0)).isTrue()
        assertThat(g.noisy(AlarmLevel.WARNING, true, AlarmAlertGate.REMINDER_MS)).isTrue()
        g.reset()
        assertThat(g.noisy(AlarmLevel.WARNING, true, AlarmAlertGate.REMINDER_MS + 1)).isTrue()
    }

    @Test fun aQuietRequestNeverMakesNoise() {
        val g = AlarmAlertGate()
        assertThat(g.noisy(AlarmLevel.DANGER, alert = false, nowMs = 0)).isFalse()
        // ...and does not use up the first real alert.
        assertThat(g.noisy(AlarmLevel.DANGER, alert = true, nowMs = 1)).isTrue()
    }
}
