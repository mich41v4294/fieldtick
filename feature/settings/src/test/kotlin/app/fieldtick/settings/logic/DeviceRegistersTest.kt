package app.fieldtick.settings.logic

import app.fieldtick.settings.LogLevel
import app.fieldtick.settings.LogLine
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DeviceRegistersTest {
    @Test fun masksMatchProtocolBits() {
        // Mirrors :core:protocol CtrlBits.
        assertThat(DeviceSignal.BUTTONS.mask).isEqualTo(1)
        assertThat(DeviceSignal.CLICKS.mask).isEqualTo(2)
        assertThat(DeviceSignal.DOSE_OUT_OF_SCALE.mask).isEqualTo(128)
        assertThat(DeviceSignal.toMask(DeviceSignal.ALARMS_ONLY)).isEqualTo(0b1111_1100)
    }

    @Test fun maskRoundTrip() {
        for (mask in 0..255) assertThat(DeviceSignal.toMask(DeviceSignal.fromMask(mask))).isEqualTo(mask)
        assertThat(DeviceSignal.fromMask(0)).isEmpty()
        assertThat(DeviceSignal.fromMask(0x100)).isEmpty() // unknown bits ignored
    }

    @Test fun alarmsOnly() {
        assertThat(DeviceSignal.isAlarmsOnly(0b1111_1100)).isTrue()
        assertThat(DeviceSignal.isAlarmsOnly(0b1111_1110)).isFalse() // clicks on
        assertThat(DeviceSignal.isAlarmsOnly(0b0111_1100)).isFalse()
        assertThat(DeviceSignal.ALARMS_ONLY).doesNotContain(DeviceSignal.CLICKS)
    }

    @Test fun displayOffTime() {
        assertThat(DisplayOffTime.choicesSeconds.map(DisplayOffTime::toRegister)).containsExactly(0, 1, 2, 3).inOrder()
        assertThat(DisplayOffTime.fromRegister(3)).isEqualTo(30)
        assertThat(DisplayOffTime.fromRegister(7)).isNull()
    }

    @Test(expected = IllegalArgumentException::class)
    fun displayOffRejectsUnsupported() {
        DisplayOffTime.toRegister(20)
    }

    @Test fun signalQuality() {
        assertThat(SignalQuality.of(-50)).isEqualTo(SignalQuality.EXCELLENT)
        assertThat(SignalQuality.of(-60)).isEqualTo(SignalQuality.EXCELLENT)
        assertThat(SignalQuality.of(-65)).isEqualTo(SignalQuality.GOOD)
        assertThat(SignalQuality.of(-80)).isEqualTo(SignalQuality.FAIR)
        assertThat(SignalQuality.of(-95)).isEqualTo(SignalQuality.WEAK)
        assertThat(SignalQuality.WEAK.bars).isEqualTo(1)
        assertThat(SignalQuality.EXCELLENT.bars).isEqualTo(4)
    }

    @Test fun logFilter() {
        val lines = listOf(
            LogLine(1_000, LogLevel.DEBUG, "gatt", "write ok"),
            LogLine(2_000, LogLevel.INFO, "session", "Connected to RC-110"),
            LogLine(3_000, LogLevel.WARN, "watchdog", "no data for 5 s"),
            LogLine(4_000, LogLevel.ERROR, "gatt", "status 133, reconnecting"),
        )
        assertThat(LogFilter.apply(lines, "", LogLevel.DEBUG).map { it.wallMs }).containsExactly(4_000L, 3_000L, 2_000L, 1_000L).inOrder()
        assertThat(LogFilter.apply(lines, "", LogLevel.WARN).map { it.wallMs }).containsExactly(4_000L, 3_000L).inOrder()
        assertThat(LogFilter.apply(lines, "GATT", LogLevel.DEBUG).map { it.wallMs }).containsExactly(4_000L, 1_000L).inOrder()
        assertThat(LogFilter.apply(lines, "gatt 133", LogLevel.DEBUG).map { it.wallMs }).containsExactly(4_000L)
        assertThat(LogFilter.apply(lines, "rc-110", LogLevel.DEBUG, newestFirst = false).single().tag).isEqualTo("session")
        assertThat(LogFilter.toText(lines.reversed()).lines().first()).isEqualTo("1970-01-01T00:00:01.000Z D gatt: write ok")
    }
}
