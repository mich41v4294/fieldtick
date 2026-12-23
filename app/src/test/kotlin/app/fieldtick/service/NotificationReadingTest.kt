package app.fieldtick.service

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
        assertThat(title).isEqualTo("0.21 µSv/h · 16.0 cps · ×0.5")
        assertThat(chip).isEqualTo("0.21")
    }

    @Test fun czechUsesDecimalComma() {
        val (title, chip) = notificationReading(0.214, 16.04, null, DisplayConfig(), cs)
        assertThat(title).isEqualTo("0,21 µSv/h · 16,0 cps")
        assertThat(chip).isEqualTo("0,21")
    }

    @Test fun followsUnitAndHeroChoice() {
        val nano = notificationReading(0.214, 16.04, null, DisplayConfig(doseRateUnit = DoseRateUnit.NANO_SV_H), Locale.ROOT)
        assertThat(nano.first).startsWith("214 nSv/h")
        assertThat(nano.second).isEqualTo("214")
        val cps = notificationReading(0.214, 160.4, 2.04, DisplayConfig(hero = HeroValue.CPS), Locale.ROOT)
        assertThat(cps.first).isEqualTo("160 cps · 0.21 µSv/h · ×2.0")
        assertThat(cps.second).isEqualTo("160")
    }
}
