package app.fieldtick.wear.logic

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Locale

class Sig3FormatTest {
    private val en = Locale.US
    private val cs = Locale.forLanguageTag("cs-CZ")
    private val sk = Locale.forLanguageTag("sk-SK")

    private fun f(v: Double, l: Locale = en) = Fmt.sig3(v, l)

    @Test fun bands() {
        assertThat(f(0.1234)).isEqualTo("0.123")
        assertThat(f(1.234)).isEqualTo("1.23")
        assertThat(f(12.34)).isEqualTo("12.3")
        assertThat(f(123.4)).isEqualTo("123")
        assertThat(f(1234.0)).isEqualTo("1.2k")
        assertThat(f(12_340.0)).isEqualTo("12k")
        assertThat(f(123_400.0)).isEqualTo("123k")
        assertThat(f(1_234_000.0)).isEqualTo("1.2M")
        assertThat(f(0.0)).isEqualTo("0.000")
        assertThat(f(0.0004)).isEqualTo("0.000")
        assertThat(f(0.01)).isEqualTo("0.010")
    }

    @Test fun boundariesRoundUpIntoTheNextBand() {
        assertThat(f(0.0995)).isEqualTo("0.100")
        assertThat(f(0.999)).isEqualTo("0.999")
        assertThat(f(0.9995)).isEqualTo("1.00")
        assertThat(f(9.994)).isEqualTo("9.99")
        assertThat(f(9.9951)).isEqualTo("10.0")
        assertThat(f(99.94)).isEqualTo("99.9")
        assertThat(f(99.95)).isEqualTo("100")
        assertThat(f(999.4)).isEqualTo("999")
        assertThat(f(999.5)).isEqualTo("1.0k")
        assertThat(f(9_949.0)).isEqualTo("9.9k")
        assertThat(f(9_995.0)).isEqualTo("10k")
        assertThat(f(99_949.0)).isEqualTo("100k")
        assertThat(f(999_500.0)).isEqualTo("1.0M")
    }

    @Test fun invalidGivesDash() {
        assertThat(f(Double.NaN)).isEqualTo("–")
        assertThat(f(Double.POSITIVE_INFINITY)).isEqualTo("–")
        assertThat(f(-1.0)).isEqualTo("–")
    }

    @Test fun decimalSeparatorFollowsLocale() {
        assertThat(f(0.1234, cs)).isEqualTo("0,123")
        assertThat(f(1.234, sk)).isEqualTo("1,23")
        assertThat(f(12.34, cs)).isEqualTo("12,3")
        assertThat(f(1234.0, cs)).isEqualTo("1,2k")
        assertThat(f(123.4, sk)).isEqualTo("123")
    }

    @Test fun neverMoreThanThreeDigitsOrFiveCharacters() {
        var v = 0.0001
        while (v < 5e9) {
            for (l in listOf(en, cs)) {
                val s = f(v, l)
                assertThat(s.length).isAtMost(5)
                assertThat(s.filter { it.isDigit() }.trimStart('0').length).isAtMost(3)
            }
            v *= 1.0137
        }
    }

    @Test fun cpsAndDose() {
        assertThat(Fmt.cps(0f, en)).isEqualTo("0")
        assertThat(Fmt.cps(33f, en)).isEqualTo("33.0")
        assertThat(Fmt.cps(1234f, en)).isEqualTo("1.2k")
        assertThat(SurfaceFormat.dose(0.42f, en)).isEqualTo(Quantity("0.420", "μSv"))
        assertThat(SurfaceFormat.dose(999f, en)).isEqualTo(Quantity("999", "μSv"))
        assertThat(SurfaceFormat.dose(999.6f, en)).isEqualTo(Quantity("1.00", "mSv"))
        assertThat(SurfaceFormat.dose(1234f, cs)).isEqualTo(Quantity("1,23", "mSv"))
        assertThat(SurfaceFormat.dose(123_456f, en)).isEqualTo(Quantity("123", "mSv"))
        assertThat(SurfaceFormat.dose(1_234_567f, en)).isEqualTo(Quantity("1.23", "Sv"))
    }

    @Test fun doseAndDoseRateSwitchUnitsInsteadOfUsingK() {
        // Dose and dose rate never carry a "k": µ -> m -> (S) units; only counts per second use k.
        assertThat(SurfaceFormat.dose(1234f, en)).isEqualTo(Quantity("1.23", "mSv"))
        assertThat(SurfaceFormat.dose(12_345f, en)).isEqualTo(Quantity("12.3", "mSv"))
        assertThat(SurfaceFormat.rate(0.124f, en)).isEqualTo(Quantity("0.124", "\u03BCSv/h"))
        assertThat(SurfaceFormat.rate(999.4f, en)).isEqualTo(Quantity("999", "\u03BCSv/h"))
        assertThat(SurfaceFormat.rate(999.6f, en)).isEqualTo(Quantity("1.00", "mSv/h"))
        assertThat(SurfaceFormat.rate(1234f, cs)).isEqualTo(Quantity("1,23", "mSv/h"))
        assertThat(SurfaceFormat.rate(2_000_000f, en)).isEqualTo(Quantity("2.00", "Sv/h"))
        for (v in listOf(1f, 99.9f, 999.4f, 1234f, 1e5f, 1e6f, 1e7f)) {
            assertThat(SurfaceFormat.rate(v, en).toString()).doesNotContain("k")
            assertThat(SurfaceFormat.dose(v, en).toString()).doesNotContain("k")
        }
        assertThat(Fmt.cps(1234f, en)).isEqualTo("1.2k")
    }

    @Test fun roundingEdgesMoveToTheNextUnit() {
        // 999.5 must read "1.00 mSv/h", never "1000 μSv/h" or "1.0k"; same for the other ladder steps.
        assertThat(SurfaceFormat.rate(999.5f, en)).isEqualTo(Quantity("1.00", "mSv/h"))
        assertThat(SurfaceFormat.rate(999.49f, en)).isEqualTo(Quantity("999", "\u03BCSv/h"))
        assertThat(SurfaceFormat.rate(999_499f, en)).isEqualTo(Quantity("999", "mSv/h"))
        assertThat(SurfaceFormat.rate(999_500f, en)).isEqualTo(Quantity("1.00", "Sv/h"))
        assertThat(SurfaceFormat.dose(999.5f, en)).isEqualTo(Quantity("1.00", "mSv"))
        assertThat(SurfaceFormat.dose(999_500f, en)).isEqualTo(Quantity("1.00", "Sv"))
        for (v in listOf(999.5f, 999.5001f, 999.6f, 999_499.9f, 999_500f)) {
            for (q in listOf(SurfaceFormat.rate(v, en), SurfaceFormat.dose(v, en))) {
                assertThat(q.value.filter { it.isDigit() }.trimStart('0').length).isAtMost(3)
                assertThat(q.value).doesNotContain("k")
            }
        }
    }

    @Test fun displayUsesTheUprightGreekMu() {
        assertThat(SurfaceFormat.display("Above 10 \u00B5Sv/h")).isEqualTo("Above 10 \u03BCSv/h")
        assertThat(SurfaceFormat.UNIT_RATE).isEqualTo("\u03BCSv/h")
        assertThat(SurfaceFormat.UNIT_USV).isEqualTo("\u03BCSv")
    }
}
