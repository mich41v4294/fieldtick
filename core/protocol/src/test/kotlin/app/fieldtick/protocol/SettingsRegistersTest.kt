package app.fieldtick.protocol

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SettingsRegistersTest {
    private fun fixture(name: String) = DeviceConfig.parse(javaClass.getResource("/fixtures/$name")!!.readText())

    @Test
    fun autoOffChoicesParseBothFirmwareFormats() {
        assertThat(RcSettings.parseAutoOff("\"5 s;10 s;15 s;30 s;2 min;5 min\"")).containsExactly(5, 10, 15, 30, 120, 300).inOrder()
        assertThat(RcSettings.parseAutoOff("5 s|5 с;10 s|10 с;15 s|15 с;30 s|30 с;2 min|2 мин;5 min|5 мин")).containsExactly(5, 10, 15, 30, 120, 300).inOrder()
        assertThat(RcSettings.parseAutoOff(fixture("config-rc110-4.15.txt").param("VSFR_DISP_OFF_TIME"))).containsExactly(5, 10, 15, 30, 120, 300).inOrder()
        assertThat(RcSettings.parseAutoOff("5 s;forever")).isNull()
        assertThat(RcSettings.parseAutoOff(null)).isNull()
        assertThat(RcSettings.parseRange("0-9")).isEqualTo(0..9)
        assertThat(RcSettings.parseRange("9-0")).isNull()
    }

    @Test
    fun alarmLimitsInRegisterUnits() {
        val l = RcSettings.alarmLimits(fixture("config-rc110-4.15.txt"))
        assertThat(l.getValue(RcSettings.Quantity.DOSE_RATE)).isEqualTo(RcSettings.RegisterLimits(1, 40_000, listOf(40, 120)))
        assertThat(l.getValue(RcSettings.Quantity.DOSE)).isEqualTo(RcSettings.RegisterLimits(1, 1_000_000_000, listOf(999_999_999, 999_999_999)))
        assertThat(l.getValue(RcSettings.Quantity.COUNT_RATE)).isEqualTo(RcSettings.RegisterLimits(1, 500_000, listOf(200, 600)))
        // a configuration without limits falls back to the bundled 4.15 values
        assertThat(RcSettings.alarmLimits(DeviceConfig.parse("[DeviceParams]\nSpecFormatVersion=1\n"))).isEqualTo(l)
        assertThat(RcSettings.alarmLimits(null)).isEqualTo(l)
    }
}
