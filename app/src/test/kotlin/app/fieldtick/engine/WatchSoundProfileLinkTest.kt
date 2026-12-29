package app.fieldtick.engine

import app.fieldtick.model.AlarmSounds
import app.fieldtick.model.AppSettings
import app.fieldtick.model.SoundProfileIds
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchSoundProfileLinkTest {
    private fun settings(profile: String) = AppSettings().let { it.copy(audio = it.audio.copy(soundProfile = profile)) }

    @Test fun `default profile lets the watch play everything`() {
        val m = watchSettingsMessage(AppSettings())
        assertThat(m.ticks).isTrue()
        assertThat(m.voice).isTrue()
        assertThat(m.alarms).isEqualTo(AlarmSounds.ALL)
    }

    @Test fun `silent profile keeps only high alarms on the watch`() {
        val m = watchSettingsMessage(settings(SoundProfileIds.SILENT))
        assertThat(m.ticks).isFalse()
        assertThat(m.voice).isFalse()
        assertThat(m.alarms).isEqualTo(AlarmSounds.CRITICAL)
    }

    @Test fun `mute silences the watch completely and changes the message`() {
        val s = AppSettings()
        val muted = watchSettingsMessage(s, muted = true)
        assertThat(muted.ticks).isFalse()
        assertThat(muted.voice).isFalse()
        assertThat(muted.alarms).isEqualTo(AlarmSounds.OFF)
        assertThat(muted).isNotEqualTo(watchSettingsMessage(s, muted = false))
    }
}
