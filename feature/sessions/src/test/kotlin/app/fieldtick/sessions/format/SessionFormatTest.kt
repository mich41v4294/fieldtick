package app.fieldtick.sessions.format

import app.fieldtick.model.DoseRateUnit
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

class SessionFormatTest {
    private val cs = Locale.forLanguageTag("cs-CZ")
    private val sk = Locale.forLanguageTag("sk-SK")
    private val en = Locale.US
    private val gb = Locale.UK
    private val prague = ZoneId.of("Europe/Prague")
    private val nb = SessionFormat.NBSP
    private val t = LocalDateTime.of(2026, 12, 23, 14, 5).atZone(prague).toInstant().toEpochMilli()

    @Test fun doseRateUsesLocaleSeparatorAndThreeSignificantDigits() {
        assertThat(SessionFormat.doseRate(2.345, en)).isEqualTo("2.35")
        assertThat(SessionFormat.doseRate(2.345, cs)).isEqualTo("2,35")
        assertThat(SessionFormat.doseRate(2.345, sk)).isEqualTo("2,35")
        assertThat(SessionFormat.doseRate(0.1234, cs)).isEqualTo("0,123")
        assertThat(SessionFormat.doseRate(234.6, cs)).isEqualTo("235")
        assertThat(SessionFormat.doseRate(Double.NaN, cs)).isEqualTo("—")
        assertThat(SessionFormat.doseRateWithUnit(0.5, cs, DoseRateUnit.NANO_SV_H)).isEqualTo("500${nb}nSv/h")
        assertThat(SessionFormat.doseRateWithUnit(0.12, en, DoseRateUnit.MICRO_R_H)).isEqualTo("12.0${nb}\u03BCR/h")
    }

    @Test fun speedIsKmPerHourWithLocaleSeparator() {
        assertThat(SessionFormat.speed(1.5, en)).isEqualTo("5.4${nb}km/h")
        assertThat(SessionFormat.speed(1.2, cs)).isEqualTo("4,3${nb}km/h")
        assertThat(SessionFormat.speed(0.0, en)).isEqualTo("0.0${nb}km/h")
        assertThat(SessionFormat.speed(8.0, en)).isEqualTo("29${nb}km/h")
        assertThat(SessionFormat.speed(Double.NaN, en)).isEqualTo("—")
        assertThat(SessionFormat.speed(-1.0, en)).isEqualTo("—")
    }

    @Test fun ratioCpsAndSigma() {
        assertThat(SessionFormat.ratio(16.8, en)).isEqualTo("×17")
        assertThat(SessionFormat.ratio(3.44, cs)).isEqualTo("×3,4")
        assertThat(SessionFormat.ratio(null, cs)).isEqualTo("—")
        assertThat(SessionFormat.ratio(0.0, cs)).isEqualTo("—")
        assertThat(SessionFormat.cps(45.33, cs)).isEqualTo("45,3")
        assertThat(SessionFormat.sigma(6.27, en)).isEqualTo("6.3σ")
        assertThat(SessionFormat.sigma(31.2, cs)).isEqualTo("31σ")
    }

    @Test fun withSigmaMatchesDecimals() {
        assertThat(SessionFormat.withSigma(1.84, 0.06, en)).isEqualTo("1.84$nb±${nb}0.06")
        assertThat(SessionFormat.withSigma(1.84, 0.06, cs)).isEqualTo("1,84$nb±${nb}0,06")
        // A coarse sigma still keeps one significant digit.
        assertThat(SessionFormat.withSigma(14.1, 0.56, en)).isEqualTo("14.1$nb±${nb}0.6")
        assertThat(SessionFormat.withSigma(0.95, 0.0, en)).isEqualTo("0.95")
        assertThat(SessionFormat.withSigma(0.004, 0.0012, en)).isEqualTo("0.004$nb±${nb}0.001")
    }

    @Test fun withSigmaConvertsValueAndUncertaintyToSelectedUnit() {
        assertThat(SessionFormat.withSigma(1.84, 0.06, en, DoseRateUnit.MICRO_SV_H)).isEqualTo("1.84$nb±${nb}0.06")
        assertThat(SessionFormat.withSigma(1.84, 0.06, en, DoseRateUnit.NANO_SV_H)).isEqualTo("1840$nb±${nb}60")
        assertThat(SessionFormat.withSigma(1.84, 0.06, en, DoseRateUnit.MICRO_R_H)).isEqualTo("184$nb±${nb}6")
    }

    @Test fun durations() {
        assertThat(SessionFormat.duration(38_400)).isEqualTo("38${nb}s")
        assertThat(SessionFormat.duration(12 * 60_000L)).isEqualTo("12${nb}min")
        assertThat(SessionFormat.duration((4 * 60 + 28) * 60_000L)).isEqualTo("4${nb}h${nb}28${nb}min")
        assertThat(SessionFormat.duration(65 * 60_000L)).isEqualTo("1${nb}h${nb}05${nb}min")
        assertThat(SessionFormat.duration(3 * 3_600_000L)).isEqualTo("3${nb}h")
        assertThat(SessionFormat.duration(51 * 3_600_000L)).isEqualTo("2${nb}d${nb}3${nb}h")
        assertThat(SessionFormat.duration(-1)).isEqualTo("—")
        // 59.6 s rounds to 60 s, not "1 min"; 89.9 s → 1 min.
        assertThat(SessionFormat.duration(59_400)).isEqualTo("59${nb}s")
        assertThat(SessionFormat.duration(89_900)).isEqualTo("1${nb}min")
    }

    @Test fun distances() {
        assertThat(SessionFormat.distance(0.0, cs)).isEqualTo("0${nb}m")
        assertThat(SessionFormat.distance(47.4, cs)).isEqualTo("47${nb}m")
        assertThat(SessionFormat.distance(846.0, cs)).isEqualTo("850${nb}m")
        assertThat(SessionFormat.distance(994.0, en)).isEqualTo("990${nb}m")
        assertThat(SessionFormat.distance(996.0, en)).isEqualTo("1.0${nb}km")
        assertThat(SessionFormat.distance(4230.0, cs)).isEqualTo("4,2${nb}km")
        assertThat(SessionFormat.distance(4230.0, sk)).isEqualTo("4,2${nb}km")
        assertThat(SessionFormat.distance(12_600.0, en)).isEqualTo("13${nb}km")
        assertThat(SessionFormat.distance(Double.NaN, en)).isEqualTo("—")
    }

    @Test fun datesInCsSkEn() {
        assertThat(SessionFormat.date(t, cs, prague)).isEqualTo("23. 12. 2026")
        assertThat(SessionFormat.date(t, sk, prague)).isEqualTo("23. 12. 2026")
        assertThat(SessionFormat.date(t, en, prague)).isEqualTo("Dec 23, 2026")
        assertThat(SessionFormat.time(t, cs, prague)).isEqualTo("14:05")
        assertThat(SessionFormat.time(t, sk, prague)).isEqualTo("14:05")
        assertThat(SessionFormat.time(t, gb, prague)).isEqualTo("14:05")
        assertThat(SessionFormat.time(t, en, prague)).isEqualTo("2:05${nb}PM")
        assertThat(SessionFormat.monthHeader(t, cs, prague)).isEqualTo("Prosinec 2026")
        assertThat(SessionFormat.monthHeader(t, sk, prague)).isEqualTo("December 2026")
        assertThat(SessionFormat.monthHeader(t, en, prague)).isEqualTo("December 2026")
        assertThat(SessionFormat.shortDay(t, en, prague)).isEqualTo("Wed 23 Dec")
        assertThat(SessionFormat.shortDay(t, cs, prague)).isEqualTo("st 23. 12.")
        assertThat(SessionFormat.timeRange(t, null, cs, prague)).isEqualTo("14:05–")
        assertThat(SessionFormat.timeRange(t, t + 3_600_000, cs, prague)).isEqualTo("14:05–15:05")
    }

    @Test fun zoneIsRespected() {
        assertThat(SessionFormat.time(t, cs, ZoneId.of("UTC"))).isEqualTo("13:05")
    }

    @Test fun coordinatesAndModels() {
        assertThat(SessionFormat.latLon(50.372912, 12.91864)).isEqualTo("50.37291°${nb}N, 12.91864°${nb}E")
        assertThat(SessionFormat.latLon(-33.5, -70.25, 2)).isEqualTo("33.50°${nb}S, 70.25°${nb}W")
        assertThat(SessionFormat.shortModel("RadiaCode-110", null)).isEqualTo("RC-110")
        assertThat(SessionFormat.shortModel("", "RC-103-011208")).isEqualTo("RC-103")
        assertThat(SessionFormat.shortModel("RC-103G", null)).isEqualTo("RC-103G")
        assertThat(SessionFormat.shortModel(null, null)).isNull()
    }

    @Test fun datesFollowTheAppLocaleNeverEnglishMonths() {
        assertThat(SessionFormat.date(t, cs, prague)).isEqualTo("23. 12. 2026")
        assertThat(SessionFormat.date(t, sk, prague)).isEqualTo("23. 12. 2026")
        assertThat(SessionFormat.date(t, cs, prague)).doesNotContain("Dec")
        assertThat(SessionFormat.shortDay(t, cs, prague)).doesNotContain("Wed")
        assertThat(SessionFormat.monthHeader(t, cs, prague)).isEqualTo("Prosinec 2026")
    }

    @Test fun anOutingNameSavedAsAnEnglishDateIsShownInTheCurrentLocale() {
        assertThat(SessionFormat.localizeLegacyDateName("Dec 27, 2026", cs)).isEqualTo("27. 12. 2026")
        assertThat(SessionFormat.localizeLegacyDateName("Dec 27, 2026", sk)).isEqualTo("27. 12. 2026")
        assertThat(SessionFormat.localizeLegacyDateName("Dec 27, 2026", en)).isEqualTo("Dec 27, 2026")
        // Typed or generated names are left alone.
        assertThat(SessionFormat.localizeLegacyDateName("Hřebeny", cs)).isEqualTo("Hřebeny")
        assertThat(SessionFormat.localizeLegacyDateName("Výlet · 27. 12.", cs)).isEqualTo("Výlet · 27. 12.")
    }
}
