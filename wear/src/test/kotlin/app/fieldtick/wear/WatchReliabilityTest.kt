package app.fieldtick.wear

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState
import app.fieldtick.wearbridge.LiveFrame
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test

class WatchReliabilityTest {
    @Before fun resetStore() {
        LiveStore.resetForTest()
    }

    private fun frame(epoch: Long, link: LinkState = LinkState.CONNECTED) = LiveFrame(
        timestampMs = 0,
        doseRateMicroSvH = Float.NaN,
        cps = Float.NaN,
        cpsErrPct = Float.NaN,
        backgroundRatio = Float.NaN,
        link = link,
        alarm = AlarmLevel.NONE,
        deviceBatteryPct = -1,
        muted = false,
        surveyEpoch = epoch,
    )

    @Test fun staleFinalFrameCannotEndANewerSurvey() {
        val first = frame(1)
        assertThat(LiveStore.update(first, nowElapsed = 0)).isTrue()
        val second = frame(2)
        assertThat(LiveStore.update(second, nowElapsed = 1)).isTrue() // a new epoch starts a new session

        assertThat(LiveStore.update(first.copy(link = LinkState.DISCONNECTED), nowElapsed = 2)).isFalse()
        assertThat(LiveStore.frame).isEqualTo(second)
        assertThat(LiveStore.currentSurveyEpoch).isEqualTo(2L)
    }

    @Test fun legacyFramesWithoutEpochRemainAccepted() {
        val legacy = frame(1).copy(surveyEpoch = null)
        assertThat(LiveStore.update(legacy, nowElapsed = 0)).isTrue()
        assertThat(LiveStore.frame).isEqualTo(legacy)
    }

    @Test fun testAlarmIsSuppressedOnlyByAnUnacknowledgedAlarm() {
        val active = ActiveAlarm(AlarmLevel.WARNING, "warning", 0, local = false, acked = false)
        assertThat(AlarmCenter.testAlarmSuppressed(active)).isTrue()
        assertThat(AlarmCenter.testAlarmSuppressed(active.copy(acked = true))).isFalse()
        assertThat(AlarmCenter.testAlarmSuppressed(null)).isFalse()
    }

    @Test fun guardStoppedPatternIsOneShot() {
        assertThat(Haptics.GUARD_STOPPED_REPEAT).isEqualTo(-1) // -1 = no repeat; 0 would repeat forever
    }
}
