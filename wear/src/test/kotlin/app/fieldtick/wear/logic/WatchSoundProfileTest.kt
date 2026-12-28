package app.fieldtick.wear.logic

import app.fieldtick.model.AlarmSounds
import app.fieldtick.model.WatchSpeakerMode
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** What the phone's sound profile and mute allow on the watch speaker. */
class WatchSoundProfileTest {
    private fun env(
        ticks: Boolean = true, voice: Boolean = true, alarms: AlarmSounds = AlarmSounds.ALL, muted: Boolean = false,
    ) = SpeakerEnv(
        WatchSpeakerMode.EVERYTHING, phoneAudioOnHeadset = false, sessionLive = true,
        phoneMuted = muted, ticksAllowed = ticks, voiceAllowed = voice, alarms = alarms,
    )

    @Test fun `everything plays when the profile allows everything`() {
        val e = env()
        assertThat(WatchSpeakerRules.soundsAlarms(e)).isTrue()
        assertThat(WatchSpeakerRules.speaksReadings(e, ttsReady = true)).isTrue()
        assertThat(WatchSpeakerRules.playsTicks(e)).isTrue()
    }

    @Test fun `each part follows its own profile flag`() {
        assertThat(WatchSpeakerRules.playsTicks(env(ticks = false))).isFalse()
        assertThat(WatchSpeakerRules.speaksReadings(env(ticks = false), ttsReady = true)).isTrue()
        assertThat(WatchSpeakerRules.speaksReadings(env(voice = false), ttsReady = true)).isFalse()
        assertThat(WatchSpeakerRules.soundsAlarms(env(alarms = AlarmSounds.OFF))).isFalse()
        assertThat(WatchSpeakerRules.soundsAlarms(env(alarms = AlarmSounds.CRITICAL))).isTrue()
    }

    @Test fun `phone mute silences ticks, readings and alarms on the watch`() {
        val e = env(muted = true)
        assertThat(WatchSpeakerRules.soundsAlarms(e)).isFalse()
        assertThat(WatchSpeakerRules.speaksReadings(e, ttsReady = true)).isFalse()
        assertThat(WatchSpeakerRules.playsTicks(e)).isFalse()
    }
}
