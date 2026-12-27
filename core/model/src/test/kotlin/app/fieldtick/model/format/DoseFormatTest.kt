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
        assertThat(rate(-0.12).value).isEqualTo("-0.12")
        assertThat(rate(-1500.0)).isEqualTo(Measure("-1.50", "mSv/h"))
    }
}
