package app.fieldtick.wearbridge

import app.fieldtick.model.AlarmSounds
import app.fieldtick.model.WatchSpeakerMode
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchSettingsSoundsTest {
    private val base = WatchSettingsMessage(WatchSpeakerMode.ALARMS, 1_700_000_000_000L)

    @Test fun `profile permissions round trip`() {
        for (ticks in listOf(true, false)) for (voice in listOf(true, false)) for (a in AlarmSounds.entries) {
            val m = base.copy(ticks = ticks, voice = voice, alarms = a)
            assertThat(WatchSettingsMessage.decode(m.encode())).isEqualTo(m)
        }
    }

    @Test fun `a message from an older phone allows everything`() {
        val old = base.encode().copyOf(15)
        val d = WatchSettingsMessage.decode(old)!!
        assertThat(d.ticks).isTrue()
        assertThat(d.voice).isTrue()
        assertThat(d.alarms).isEqualTo(AlarmSounds.ALL)
    }

    @Test fun `the first 15 bytes keep the original layout for older watches`() {
        val m = base.copy(ticks = false, voice = false, alarms = AlarmSounds.OFF).encode()
        assertThat(m.size).isEqualTo(WatchSettingsMessage.SIZE)
        assertThat(m.copyOf(15)).isEqualTo(base.encode().copyOf(15))
    }
}
