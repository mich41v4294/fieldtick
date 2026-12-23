package app.fieldtick.engine

import app.fieldtick.audio.OutputRoute
import app.fieldtick.model.AnnounceItem
import app.fieldtick.model.AppSettings
import app.fieldtick.model.AudioConfig
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.WatchConfig
import app.fieldtick.model.WatchSpeakerMode
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchSpeakerLinkTest {
    @Test
    fun settingsMessageCarriesModeAnnounceAndUnit() {
        val s = AppSettings(
            audio = AudioConfig(announceIntervalS = 120, announceMinChangePct = 10, announceItems = setOf(AnnounceItem.CPS)),
            display = DisplayConfig(doseRateUnit = DoseRateUnit.MICRO_R_H),
            watch = WatchConfig(speaker = WatchSpeakerMode.EVERYTHING, speakerChangedAtMs = 99),
        )
        val m = watchSettingsMessage(s)
        assertThat(m.speaker).isEqualTo(WatchSpeakerMode.EVERYTHING)
        assertThat(m.speakerChangedAtMs).isEqualTo(99)
        assertThat(m.announceIntervalS).isEqualTo(120)
        assertThat(m.announceMinChangePct).isEqualTo(10)
        assertThat(m.announceItems).containsExactly(AnnounceItem.CPS)
        assertThat(m.unit).isEqualTo(DoseRateUnit.MICRO_R_H)
    }

    @Test
    fun announcementsOffMeansIntervalZero() {
        val m = watchSettingsMessage(AppSettings(audio = AudioConfig(announceEnabled = false)))
        assertThat(m.announceIntervalS).isEqualTo(0)
    }

    @Test
    fun unrelatedSettingsDontChangeTheMessage() {
        val a = AppSettings()
        val b = a.copy(audio = a.audio.copy(volume = 0.1f), watch = a.watch.copy(hapticGeiger = true))
        assertThat(watchSettingsMessage(a)).isEqualTo(watchSettingsMessage(b))
    }

    @Test
    fun headsetRoutes() {
        for (r in listOf(OutputRoute.BLUETOOTH, OutputRoute.BLE_AUDIO, OutputRoute.WIRED, OutputRoute.USB, OutputRoute.HEARING_AID)) {
            assertThat(isHeadsetRoute(r.name)).isTrue()
        }
        for (r in listOf(OutputRoute.SPEAKER, OutputRoute.NONE, OutputRoute.OTHER)) assertThat(isHeadsetRoute(r.name)).isFalse()
        assertThat(isHeadsetRoute("garbage")).isFalse()
    }
}
