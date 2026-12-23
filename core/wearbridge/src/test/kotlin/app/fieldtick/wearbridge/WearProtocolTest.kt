package app.fieldtick.wearbridge

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WearProtocolTest {
    @Test
    fun liveFrameRoundTrips() {
        val f = LiveFrame(1_766_000_000_000, 0.42f, 33.5f, 4.2f, 1.7f, LinkState.CONNECTED, AlarmLevel.WARNING, 87, true)
        assertThat(LiveFrame.decode(f.encode())).isEqualTo(f)
    }

    @Test
    fun liveFrameRejectsWrongVersionAndShortInput() {
        val bytes = LiveFrame(0, 0f, 0f, 0f, 0f, LinkState.NO_DATA, AlarmLevel.NONE, -1, false).encode()
        assertThat(LiveFrame.decode(bytes.copyOf(5))).isNull()
        bytes[0] = 99
        assertThat(LiveFrame.decode(bytes)).isNull()
    }

    @Test
    fun alarmRoundTripsUnicode() {
        val a = AlarmMessage(AlarmLevel.DANGER, "Nebezpečí: 12 µSv/h")
        assertThat(AlarmMessage.decode(a.encode())).isEqualTo(a)
    }

    @Test
    fun everyAlarmLevelHasADistinctPattern() {
        val patterns = AlarmLevel.entries.filter { it != AlarmLevel.NONE }.map { HapticPatterns.forLevel(it).toList() }
        assertThat(patterns.toSet()).hasSize(patterns.size)
    }
}
