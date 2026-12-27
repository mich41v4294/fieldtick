package app.fieldtick.ui.car

import app.fieldtick.live.LiveFormat
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.Measure
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Locale

class CarTextTest {
    private fun hero(microSvH: Double, locale: Locale = Locale.ROOT, unit: DoseRateUnit = DoseRateUnit.MICRO_SV_H) =
        LiveFormat.doseRateMeasure(microSvH, unit, locale)

    @Test fun heroValueHasAtMostThreeSignificantDigits() {
        assertThat(hero(0.0456).value).isEqualTo("0.046")
        assertThat(hero(0.31).value).isEqualTo("0.31")
        assertThat(hero(9.994).value).isEqualTo("9.99")
        assertThat(hero(12.34).value).isEqualTo("12.3")
        assertThat(hero(123.4).value).isEqualTo("123")
    }

    @Test fun heroValueScalesTheUnitInsteadOfGrowingTheNumber() {
        assertThat(hero(999.4)).isEqualTo(Measure("999", "\u03BCSv/h"))
        assertThat(hero(999.5)).isEqualTo(Measure("1.00", "mSv/h"))
        assertThat(hero(12_345.0)).isEqualTo(Measure("12.3", "mSv/h"))
        assertThat(hero(2_000_000.0)).isEqualTo(Measure("2.00", "Sv/h"))
    }

    @Test fun heroValueFollowsTheLocaleDecimalSeparator() {
        assertThat(hero(0.31, Locale.forLanguageTag("cs")).value).isEqualTo("0,31")
    }

    @Test fun heroValueSurvivesNonsense() {
        assertThat(hero(Double.NaN).value).isEqualTo("\u2013")
        assertThat(hero(Double.POSITIVE_INFINITY).value).isEqualTo("\u2013")
    }

    @Test fun durationIsMinutesAndSecondsUnderAnHour() {
        assertThat(durationText(0)).isEqualTo("0:00")
        assertThat(durationText(65_000)).isEqualTo("1:05")
        assertThat(durationText(3_599_000)).isEqualTo("59:59")
        assertThat(durationText(3_725_000)).isEqualTo("1:02:05")
        assertThat(durationText(-5)).isEqualTo("0:00")
    }
}
