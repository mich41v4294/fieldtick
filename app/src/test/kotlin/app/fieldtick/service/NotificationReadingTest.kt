package app.fieldtick.service

import app.fieldtick.engine.DeviceInfo
import app.fieldtick.engine.RecordingInfo
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.HeroValue
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Locale

/** The ongoing notification / Live Update chip follows the display settings and the app locale. */
class NotificationReadingTest {
    private val cs = Locale.forLanguageTag("cs-CZ")

    @Test fun doseRateHeroInMicroSievertsEnglish() {
        val (title, chip) = notificationReading(0.214, 16.04, 0.52, DisplayConfig(), Locale.ROOT)
        assertThat(title).isEqualTo("0.21\u00A0\u03BCSv/h · 16.0\u00A0cps · ×0.5")
        assertThat(chip).isEqualTo("0.21")
    }

    @Test fun czechUsesDecimalComma() {
        val (title, chip) = notificationReading(0.214, 16.04, null, DisplayConfig(), cs)
        assertThat(title).isEqualTo("0,21\u00A0\u03BCSv/h · 16,0\u00A0cps")
        assertThat(chip).isEqualTo("0,21")
    }

    @Test fun followsUnitAndHeroChoice() {
        val nano = notificationReading(0.214, 16.04, null, DisplayConfig(doseRateUnit = DoseRateUnit.NANO_SV_H), Locale.ROOT)
        assertThat(nano.first).startsWith("214\u00A0nSv/h")
        assertThat(nano.second).isEqualTo("214")
        val cps = notificationReading(0.214, 160.4, 2.04, DisplayConfig(hero = HeroValue.CPS), Locale.ROOT)
        assertThat(cps.first).isEqualTo("160\u00A0cps · 0.21\u00A0\u03BCSv/h · ×2.0")
        assertThat(cps.second).isEqualTo("160")
    }

    @Test fun subtitleDoesNotExposeTheDetectorSerial() {
        val state = SurveyState(
            device = DeviceInfo(
                serial = "RC-110-001234",
                model = "RC-110",
                firmware = "4.15",
                firmwareBuild = "1",
                cpsPerMicroSvH = 77.0,
            ),
            recording = RecordingInfo(active = true),
        )
        val subtitle = notificationSubtitle(
            state,
            audioOffText = "Audio off",
            watchLostText = "Watch lost",
            watchGuardOffText = "Guard off",
            recordingText = "recording",
        )
        assertThat(subtitle).isEqualTo("recording")
        assertThat(subtitle).doesNotContain("RC-110-001234")
    }
}
