package app.fieldtick.settings.logic

import app.fieldtick.model.DoseRateUnit
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Locale

class FormattingTest {
    private val en = Locale.US
    private val cs = Locale.forLanguageTag("cs-CZ")
    private val sk = Locale.forLanguageTag("sk-SK")

    @Test fun decimalUsesLocaleSeparator() {
        assertThat(Fmt.decimal(2.5, en, 1)).isEqualTo("2.5")
        assertThat(Fmt.decimal(2.5, cs, 1)).isEqualTo("2,5")
        assertThat(Fmt.decimal(2.5, sk, 1)).isEqualTo("2,5")
        assertThat(Fmt.decimal(3.0, cs, 2)).isEqualTo("3")
        assertThat(Fmt.decimal(1.0, en, 2, 1)).isEqualTo("1.0")
    }

    @Test fun groupingUsesNarrowNoBreakSpaceInCzech() {
        assertThat(Fmt.decimal(12345.0, cs, 0)).isEqualTo("12\u202F345")
        assertThat(Fmt.decimal(12345.0, en, 0)).isEqualTo("12,345")
    }

    @Test fun significantFigures() {
        assertThat(Fmt.significant(0.01234, en)).isEqualTo("0.0123")
        assertThat(Fmt.significant(1.234, en)).isEqualTo("1.23")
        assertThat(Fmt.significant(12.34, en)).isEqualTo("12.3")
        assertThat(Fmt.significant(123.4, en)).isEqualTo("123")
        assertThat(Fmt.significant(1000.0, en)).isEqualTo("1,000")
        assertThat(Fmt.significant(0.0, en)).isEqualTo("0")
        assertThat(Fmt.significant(Double.NaN, en)).isEqualTo("0")
    }

    @Test fun doseRateInEveryUnit() {
        assertThat(Fmt.doseRate(0.25, DoseRateUnit.MICRO_SV_H, en)).isEqualTo("0.25\u00A0\u03BCSv/\u2060h")
        assertThat(Fmt.doseRate(0.25, DoseRateUnit.NANO_SV_H, en)).isEqualTo("250\u00A0nSv/\u2060h")
        assertThat(Fmt.doseRate(0.25, DoseRateUnit.MICRO_R_H, en)).isEqualTo("25\u00A0\u03BCR/\u2060h")
        assertThat(Fmt.doseRate(0.25, DoseRateUnit.MICRO_SV_H, cs)).isEqualTo("0,25\u00A0\u03BCSv/\u2060h")
    }

    @Test fun unitInverseRoundTrips() {
        for (unit in DoseRateUnit.entries) {
            for (v in listOf(0.1, 1.0, 10.0, 123.4)) {
                assertThat(unit.toMicroSvH(unit.fromMicroSvH(v))).isWithin(1e-9).of(v)
            }
        }
        assertThat(DoseRateUnit.NANO_SV_H.toMicroSvH(250.0)).isWithin(1e-12).of(0.25)
        assertThat(DoseRateUnit.MICRO_R_H.toMicroSvH(100.0)).isWithin(1e-12).of(1.0)
    }

    @Test fun editableValuesRoundTripThroughParse() {
        for (locale in listOf(en, cs, sk)) {
            for (v in listOf(0.1, 1.0, 2.5, 1000.0, 12345.0, 100_000.0)) {
                assertThat(Fmt.parseDecimal(Fmt.editable(v, locale))).isWithin(1e-9).of(v)
            }
            assertThat(Fmt.parseDecimal(Fmt.doseRateValue(1.0, DoseRateUnit.NANO_SV_H, locale))).isEqualTo(1000.0)
        }
    }

    @Test fun parseAcceptsCommaAndPoint() {
        assertThat(Fmt.parseDecimal("2,5")).isEqualTo(2.5)
        assertThat(Fmt.parseDecimal("2.5")).isEqualTo(2.5)
        assertThat(Fmt.parseDecimal(" 10 ")).isEqualTo(10.0)
        assertThat(Fmt.parseDecimal("1\u202F000")).isEqualTo(1000.0)
        assertThat(Fmt.parseDecimal(".5")).isEqualTo(0.5)
        assertThat(Fmt.parseDecimal("5.")).isEqualTo(5.0)
        assertThat(Fmt.parseDecimal("-1")).isEqualTo(-1.0)
    }

    @Test fun localeAwareParseRejectsAmbiguousGrouping() {
        assertThat(Fmt.parseDecimal("1,000", en)).isNull()
        assertThat(Fmt.parseDecimal("10,000", en)).isNull()
        assertThat(Fmt.parseDecimal("2,5", en)).isEqualTo(2.5)
        assertThat(Fmt.parseDecimal("1000", en)).isEqualTo(1000.0)
        assertThat(Fmt.parseDecimal("1.5", en)).isEqualTo(1.5)
        // Czech decimal comma: unambiguous.
        assertThat(Fmt.parseDecimal("1,000", cs)).isEqualTo(1.0)
        assertThat(Fmt.parseDecimal("0,25", sk)).isEqualTo(0.25)
    }

    @Test fun parseRejectsGarbage() {
        assertThat(Fmt.parseDecimal("")).isNull()
        assertThat(Fmt.parseDecimal("abc")).isNull()
        assertThat(Fmt.parseDecimal("1,2,3")).isNull()
        assertThat(Fmt.parseDecimal("1.2.3")).isNull()
        assertThat(Fmt.parseDecimal("NaN")).isNull()
        assertThat(Fmt.parseDecimal("Infinity")).isNull()
        assertThat(Fmt.parseDecimal("1e5")).isNull()
        assertThat(Fmt.parseDecimal(",")).isNull()
    }

    @Test fun otherFormats() {
        assertThat(Fmt.times(3.0, en)).isEqualTo("×3")
        assertThat(Fmt.times(2.5, cs)).isEqualTo("×2,5")
        assertThat(Fmt.sigma(4.0, en)).isEqualTo("4 σ")
        assertThat(Fmt.sigma(3.5, cs)).isEqualTo("3,5 σ")
        assertThat(Fmt.secondsFromMs(5000, en)).isEqualTo("5\u00A0s")
        assertThat(Fmt.secondsFromMs(2500, cs)).isEqualTo("2,5\u00A0s")
        assertThat(Fmt.percent(20)).isEqualTo("20\u00A0%")
        assertThat(Fmt.rate(1f, en)).isEqualTo("1.0×")
        assertThat(Fmt.rate(1.25f, cs)).isEqualTo("1,25×")
        assertThat(Fmt.distance(500, en)).isEqualTo("500\u00A0m")
        assertThat(Fmt.distance(1000, en)).isEqualTo("1\u00A0km")
        assertThat(Fmt.distance(1500, cs)).isEqualTo("1,5\u00A0km")
    }

    @Test fun bytes() {
        assertThat(Fmt.bytes(512, en)).isEqualTo("512\u00A0B")
        assertThat(Fmt.bytes(3_400, en)).isEqualTo("3.40\u00A0kB")
        assertThat(Fmt.bytes(12_000_000, en)).isEqualTo("12.0\u00A0MB")
        assertThat(Fmt.bytes(1_234_000_000, cs)).isEqualTo("1,23\u00A0GB")
    }

    @Test fun duration() {
        assertThat(Fmt.duration(0)).isEqualTo("0:00")
        assertThat(Fmt.duration(65_000)).isEqualTo("1:05")
        assertThat(Fmt.duration(3_725_000)).isEqualTo("1:02:05")
        assertThat(Fmt.duration(-5)).isEqualTo("0:00")
    }

    @Test fun roundTo() {
        assertThat(Fmt.roundTo(0.30000000000000004, 0.1)).isWithin(1e-12).of(0.3)
        assertThat(Fmt.roundTo(3.74, 0.5)).isEqualTo(3.5)
        assertThat(Fmt.roundTo(3.76, 0.5)).isEqualTo(4.0)
    }
}
