package app.fieldtick.audio

import android.media.AudioManager
import app.fieldtick.audio.SpeechQueuePolicy.Action
import app.fieldtick.audio.SpeechQueuePolicy.InFlight
import app.fieldtick.model.AlarmLevel
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SpeechPoliciesTest {
    private val danger = AudioOutputs.severityOf(AudioAlert(AlertKind.DOSE_RATE, AlarmLevel.DANGER))
    private val notice = AudioOutputs.severityOf(AudioAlert(AlertKind.HOTSPOT, AlarmLevel.NOTICE))
    private val warning = AudioOutputs.severityOf(AudioAlert(AlertKind.RELATIVE, AlarmLevel.WARNING))
    private val lost = AudioOutputs.severityOf(AudioAlert(AlertKind.CONNECTION_LOST, AlarmLevel.CONNECTION_LOST))

    @Test
    fun aLowerAlertNeverCutsOffAHigherOne() {
        // Regression: every ALERT used QUEUE_FLUSH, so a hotspot NOTICE a second after a DANGER silenced the DANGER.
        val speaking = listOf(InFlight(SpeechPriority.ALERT, danger))
        assertThat(SpeechQueuePolicy.decide(SpeechPriority.ALERT, notice, speaking)).isEqualTo(Action.ADD)
        assertThat(SpeechQueuePolicy.decide(SpeechPriority.ALERT, danger, speaking)).isEqualTo(Action.ADD)
    }

    @Test
    fun aHigherAlertInterrupts() {
        val speaking = listOf(InFlight(SpeechPriority.ALERT, notice), InFlight(SpeechPriority.PERIODIC, 0))
        assertThat(SpeechQueuePolicy.decide(SpeechPriority.ALERT, danger, speaking)).isEqualTo(Action.FLUSH)
        assertThat(SpeechQueuePolicy.decide(SpeechPriority.ALERT, notice, listOf(InFlight(SpeechPriority.REQUESTED, 0)))).isEqualTo(Action.FLUSH)
        assertThat(SpeechQueuePolicy.decide(SpeechPriority.ALERT, notice, emptyList())).isEqualTo(Action.FLUSH)
    }

    @Test
    fun requestsWaitBehindAlertsAndReplaceTheRest() {
        assertThat(SpeechQueuePolicy.decide(SpeechPriority.REQUESTED, 0, listOf(InFlight(SpeechPriority.ALERT, notice)))).isEqualTo(Action.ADD)
        assertThat(SpeechQueuePolicy.decide(SpeechPriority.REQUESTED, 0, listOf(InFlight(SpeechPriority.PERIODIC, 0)))).isEqualTo(Action.FLUSH)
        assertThat(SpeechQueuePolicy.decide(SpeechPriority.REQUESTED, 0, emptyList())).isEqualTo(Action.FLUSH)
    }

    @Test
    fun periodicOnlyIntoSilence() {
        assertThat(SpeechQueuePolicy.decide(SpeechPriority.PERIODIC, 0, emptyList())).isEqualTo(Action.ADD)
        assertThat(SpeechQueuePolicy.decide(SpeechPriority.PERIODIC, 0, listOf(InFlight(SpeechPriority.PERIODIC, 0)))).isEqualTo(Action.REJECT)
    }

    @Test
    fun severityOrdersDangerAboveLinkLossAboveWarning() {
        assertThat(danger).isGreaterThan(lost)
        assertThat(lost).isGreaterThan(warning)
        assertThat(warning).isGreaterThan(notice)
        assertThat(notice).isGreaterThan(AudioOutputs.severityOf(AudioAlert(AlertKind.BACK_TO_NORMAL, AlarmLevel.NONE)))
    }

    @Test
    fun ttsRebindBacksOffAndIsCapped() {
        val delays = (0..6).map { TtsRetryPolicy.delayMs(it) }
        assertThat(delays).isInOrder()
        assertThat(delays.first()).isAtMost(5_000L)
        assertThat(delays.last()).isEqualTo(60_000L)
        assertThat(TtsRetryPolicy.INIT_TIMEOUT_MS).isAtLeast(5_000L)
    }

    @Test
    fun callModesHoldPeriodicSpeech() {
        assertThat(AudioOutputs.isCallMode(AudioManager.MODE_IN_CALL)).isTrue()
        assertThat(AudioOutputs.isCallMode(AudioManager.MODE_IN_COMMUNICATION)).isTrue()
        assertThat(AudioOutputs.isCallMode(AudioManager.MODE_NORMAL)).isFalse()
        assertThat(AudioOutputs.isCallMode(AudioManager.MODE_RINGTONE)).isFalse()
    }

    @Test
    fun phoneDefersToTheWatchOnlyOnItsOwnSpeaker() {
        val both = WatchCoverage(ticks = true, readings = true)
        assertThat(PhoneWatchAudioRules.phoneDefersTicks(OutputRoute.SPEAKER, both)).isTrue()
        assertThat(PhoneWatchAudioRules.phoneDefersReadings(OutputRoute.SPEAKER, both)).isTrue()
        // Earbuds on the phone: the phone keeps everything (the watch is capped at alarms then anyway).
        assertThat(PhoneWatchAudioRules.phoneDefersTicks(OutputRoute.BLUETOOTH, both)).isFalse()
        assertThat(PhoneWatchAudioRules.phoneDefersReadings(OutputRoute.BLUETOOTH, both)).isFalse()
        val readingsOnly = WatchCoverage(ticks = false, readings = true)
        assertThat(PhoneWatchAudioRules.phoneDefersTicks(OutputRoute.SPEAKER, readingsOnly)).isFalse()
        assertThat(PhoneWatchAudioRules.phoneDefersReadings(OutputRoute.SPEAKER, WatchCoverage.NONE)).isFalse()
    }
}
