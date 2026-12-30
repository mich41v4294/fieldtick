package app.fieldtick.model.format

import app.fieldtick.model.DoseFormat
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.Measure
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Locale

class DoseFormatTest {
    private val en = Locale.ENGLISH
    private val cs = Locale.forLanguageTag("cs")
    private fun rate(v: Double, u: DoseRateUnit = DoseRateUnit.MICRO_SV_H, l: Locale = en) = DoseFormat.doseRate(v, u, l)

    @Test fun doseRateKeepsThreeSignificantDigits() {
        assertThat(rate(0.085)).isEqualTo(Measure("0.085", "\u03BCSv/h"))
        assertThat(rate(0.123)).isEqualTo(Measure("0.12", "\u03BCSv/h"))
        assertThat(rate(1.234)).isEqualTo(Measure("1.23", "\u03BCSv/h"))
        assertThat(rate(12.34)).isEqualTo(Measure("12.3", "\u03BCSv/h"))
        assertThat(rate(123.4)).isEqualTo(Measure("123", "\u03BCSv/h"))
        assertThat(rate(9.996)).isEqualTo(Measure("10.0", "\u03BCSv/h"))
        assertThat(rate(99.96)).isEqualTo(Measure("100", "\u03BCSv/h"))
    }

    @Test fun roundingIntoTheNextStepScalesTheUnit() {
        assertThat(rate(999.4)).isEqualTo(Measure("999", "\u03BCSv/h"))
        assertThat(rate(999.5)).isEqualTo(Measure("1.00", "mSv/h"))
        assertThat(rate(1234.0)).isEqualTo(Measure("1.23", "mSv/h"))
        assertThat(rate(12_345.0)).isEqualTo(Measure("12.3", "mSv/h"))
        assertThat(rate(999_499.0)).isEqualTo(Measure("999", "mSv/h"))
        assertThat(rate(999_500.0)).isEqualTo(Measure("1.00", "Sv/h"))
        assertThat(rate(2_500_000.0)).isEqualTo(Measure("2.50", "Sv/h"))
        assertThat(rate(1234.0, l = cs)).isEqualTo(Measure("1,23", "mSv/h"))
    }

    @Test fun otherUnitsHaveTheirOwnLadder() {
        // 999.5 nSv/h = 0.9995 µSv/h, 1.5 µSv/h in nSv/h is 1500.
        assertThat(rate(0.9994, DoseRateUnit.NANO_SV_H)).isEqualTo(Measure("999", "nSv/h"))
        assertThat(rate(0.9995, DoseRateUnit.NANO_SV_H)).isEqualTo(Measure("1.00", "\u03BCSv/h"))
        assertThat(rate(1500.0, DoseRateUnit.NANO_SV_H)).isEqualTo(Measure("1.50", "mSv/h"))
        assertThat(rate(9.99, DoseRateUnit.MICRO_R_H)).isEqualTo(Measure("999", "\u03BCR/h"))
        assertThat(rate(9.9951, DoseRateUnit.MICRO_R_H)).isEqualTo(Measure("1.00", "mR/h"))
    }

    @Test fun dosesScaleLikeRates() {
        assertThat(DoseFormat.dose(0.42, en)).isEqualTo(Measure("0.42", "\u03BCSv"))
        assertThat(DoseFormat.dose(999.5, en)).isEqualTo(Measure("1.00", "mSv"))
        assertThat(DoseFormat.dose(12_345.0, en)).isEqualTo(Measure("12.3", "mSv"))
        assertThat(DoseFormat.dose(1_234_567.0, en)).isEqualTo(Measure("1.23", "Sv"))
    }

    @Test fun onlyCountRatesUseK() {
        assertThat(DoseFormat.cps(8.43, en)).isEqualTo(Measure("8.4", "cps"))
        assertThat(DoseFormat.cps(412.0, en)).isEqualTo(Measure("412", "cps"))
        assertThat(DoseFormat.cps(999.4, en)).isEqualTo(Measure("999", "cps"))
        assertThat(DoseFormat.cps(999.5, en)).isEqualTo(Measure("1.00k", "cps"))
        assertThat(DoseFormat.cps(1234.0, en)).isEqualTo(Measure("1.23k", "cps"))
        assertThat(DoseFormat.cps(12_345.0, cs)).isEqualTo(Measure("12,3k", "cps"))
        assertThat(DoseFormat.cps(999_500.0, en)).isEqualTo(Measure("1.00M", "cps"))
        for (v in listOf(1.0, 99.9, 999.4, 1234.0, 1e5, 1e6, 1e7)) {
            assertThat(DoseFormat.doseRate(v).toString()).doesNotContain("k")
            assertThat(DoseFormat.dose(v).toString()).doesNotContain("k")
        }
    }

    @Test fun uncertaintySharesTheUnitOfItsValue() {
        assertThat(DoseFormat.doseRate(40.0, DoseRateUnit.MICRO_SV_H, en, scaleLike = 1234.0)).isEqualTo(Measure("0.040", "mSv/h"))
    }

    @Test fun displayTextUsesTheUprightMu() {
        assertThat(DoseFormat.upright("\u00B5Sv/h \u00B5R/h")).isEqualTo("\u03BCSv/h \u03BCR/h")
        assertThat(rate(1.0).unit).doesNotContain("\u00B5")
        assertThat(DoseRateUnit.entries.map { it.label }.joinToString("")).doesNotContain("\u00B5")
        assertThat(rate(1.0).toString()).isEqualTo("1.00\u00A0\u03BCSv/h")
    }

    @Test fun nonFiniteValuesShowADash() {
        assertThat(rate(Double.NaN).value).isEqualTo("–")
        assertThat(DoseFormat.cps(Double.POSITIVE_INFINITY).value).isEqualTo("–")
    }

    @Test fun negativeNetValuesKeepTheirSign() {
        assertThat(rate(-0.12).value).isEqualTo("\u22120.12")
        assertThat(rate(-1500.0)).isEqualTo(Measure("\u22121.50", "mSv/h"))
    }

    @Test fun displayUsesTheTypographicMinusAndMachineFormatsTheAsciiHyphen() {
        assertThat(DoseFormat.fixed(-1.5, 1, en)).startsWith("\u2212")
        assertThat(DoseFormat.fixed(-1.5, 1, cs)).isEqualTo("\u22121,5")
        assertThat(DoseFormat.grouped(-12345.0)).isEqualTo("\u221212\u202F345")
        assertThat(DoseFormat.grouped(-123.0)).isEqualTo("\u2212123")
        assertThat(rate(-0.12).value).doesNotContain("-")
        // Zero never gets a sign, in either direction.
        assertThat(DoseFormat.grouped(-0.4)).isEqualTo("0")
        assertThat(DoseFormat.fixed(-0.0, 2, en)).isEqualTo("0.00")
        // Machine formats convert back to the ASCII hyphen-minus.
        assertThat(DoseFormat.asciiMinus(DoseFormat.fixed(-1.5, 1, en))).isEqualTo("-1.5")
        assertThat(DoseFormat.asciiMinus("\u22121 \u22122")).isEqualTo("-1 -2")
        assertThat(DoseFormat.displayMinus("-3")).isEqualTo("\u22123")
        assertThat(DoseFormat.displayMinus("3-4")).isEqualTo("3-4")
    }

    @Test fun negativeValuesThatRoundToZeroNeverShowMinusZero() {
        // A background-subtracted rate can dip just below zero; "−0.000" is noise on screen.
        for (v in listOf(-1e-9, -0.0004, -0.0, -0.00049999)) {
            assertThat(DoseFormat.significant(v, en)).isEqualTo("0.000")
        }
        assertThat(DoseFormat.fixed(-0.04, 1, en)).isEqualTo("0.0")
        assertThat(DoseFormat.cps(-0.04, en).value).isEqualTo("0.0")
        assertThat(DoseFormat.fixed(-0.05, 1, en)).isEqualTo("\u22120.1")
        assertThat(DoseFormat.significant(-0.0005, en)).isEqualTo("\u22120.001")
        assertThat(DoseFormat.significant(-1.234, en)).isEqualTo("\u22121.23")
    }

    @Test fun displayDigitsFollowTheLocaleButExportLabelsStayMicroSign() {
        assertThat(DoseFormat.significant(1.234, cs)).isEqualTo("1,23")
        for (u in DoseRateUnit.values()) assertThat(u.exportLabel).doesNotContain("\u03BC")
        assertThat(DoseRateUnit.MICRO_SV_H.exportLabel).isEqualTo("\u00B5Sv/h")
        assertThat(DoseRateUnit.MICRO_R_H.fromMicroSvH(1.0)).isEqualTo(100.0)
    }

    @Test fun energyScalesFromKeVUpToPeV() {
        assertThat(DoseFormat.energy(0.0, en)).isEqualTo(Measure("0.000", "keV"))
        assertThat(DoseFormat.energy(661.7, en)).isEqualTo(Measure("662", "keV"))
        assertThat(DoseFormat.energy(999.4, en)).isEqualTo(Measure("999", "keV"))
        assertThat(DoseFormat.energy(999.5, en)).isEqualTo(Measure("1.00", "MeV"))
        assertThat(DoseFormat.energy(12_345.0, en)).isEqualTo(Measure("12.3", "MeV"))
        assertThat(DoseFormat.energy(4.56e7, en)).isEqualTo(Measure("45.6", "GeV"))
        // A day at ~100 cps × 300 keV: still three significant digits, not "2 590 GeV".
        assertThat(DoseFormat.energy(2.59e9, en)).isEqualTo(Measure("2.59", "TeV"))
        assertThat(DoseFormat.energy(7.8e11, en)).isEqualTo(Measure("780", "TeV"))
        assertThat(DoseFormat.energy(3.2e12, en)).isEqualTo(Measure("3.20", "PeV"))
        assertThat(DoseFormat.energy(12_345.0, cs)).isEqualTo(Measure("12,3", "MeV"))
        assertThat(DoseFormat.energy(Double.NaN, en)).isEqualTo(Measure(DoseFormat.DASH, "keV"))
    }

    @Test fun energyRateScalesFromKeVPerSecond() {
        assertThat(DoseFormat.energyRate(41.04, en)).isEqualTo(Measure("41.0", "keV/s"))
        assertThat(DoseFormat.energyRate(999.5, en)).isEqualTo(Measure("1.00", "MeV/s"))
        assertThat(DoseFormat.energyRate(1.5e8, en)).isEqualTo(Measure("150", "GeV/s"))
        assertThat(DoseFormat.energyRate(2.5e9, cs)).isEqualTo(Measure("2,50", "TeV/s"))
    }

    @Test fun significantRoundsToTheGivenDigitsAndTrimsZeros() {
        fun f(v: Double, l: Locale = en) = DoseFormat.significant(v, 2, true, l)
        assertThat(f(2.5)).isEqualTo("2.5")
        assertThat(f(2.50001)).isEqualTo("2.5")
        assertThat(f(38.0)).isEqualTo("38")
        assertThat(f(8.33)).isEqualTo("8.3")
        assertThat(f(0.10)).isEqualTo("0.1")
        assertThat(f(0.0123)).isEqualTo("0.012")
        assertThat(f(4.0)).isEqualTo("4")
        assertThat(f(9.96)).isEqualTo("10")
        assertThat(f(99.6)).isEqualTo("100")
        assertThat(f(1234.0)).isEqualTo("1200")
        assertThat(f(250_000.0)).isEqualTo("250\u202F000")
        assertThat(f(2.5, cs)).isEqualTo("2,5")
        assertThat(f(Double.NaN)).isEqualTo(DoseFormat.DASH)
    }

    @Test fun significantWithoutTrimmingKeepsAllDigits() {
        assertThat(DoseFormat.significant(2.5, 2, false, en)).isEqualTo("2.5")
        assertThat(DoseFormat.significant(4.0, 2, false, en)).isEqualTo("4.0")
        assertThat(DoseFormat.significant(38.0, 2, false, en)).isEqualTo("38")
        assertThat(DoseFormat.significant(0.1, 3, false, cs)).isEqualTo("0,100")
    }

    @Test fun approxDoseIsTwoDigitsWithTheRightUnit() {
        assertThat(DoseFormat.approxDose(0.1, locale = en)).isEqualTo(Measure("0.1", "\u03BCSv"))
        assertThat(DoseFormat.approxDose(4.0, locale = en)).isEqualTo(Measure("4", "\u03BCSv"))
        assertThat(DoseFormat.approxDose(6.6, locale = en)).isEqualTo(Measure("6.6", "\u03BCSv"))
        assertThat(DoseFormat.approxDose(30.0, locale = en)).isEqualTo(Measure("30", "\u03BCSv"))
        assertThat(DoseFormat.approxDose(1_600.0, locale = en)).isEqualTo(Measure("1.6", "mSv"))
        assertThat(DoseFormat.approxDose(20_000.0, locale = en)).isEqualTo(Measure("20", "mSv"))
        assertThat(DoseFormat.approxDose(1_600.0, locale = cs)).isEqualTo(Measure("1,6", "mSv"))
        assertThat(DoseFormat.approxDose(996.0, locale = en)).isEqualTo(Measure("1", "mSv"))
    }
}
