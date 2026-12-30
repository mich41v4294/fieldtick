package app.fieldtick.model.format

import app.fieldtick.model.DoseFormat
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.UnitFormat
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Test

class UnitFormatTest {
    private val en = Locale.ENGLISH
    private val cs = Locale.forLanguageTag("cs")
    private val sk = Locale.forLanguageTag("sk")
    private val nb = "\u00A0"

    @Test fun distanceLadder() {
        assertThat(UnitFormat.distance(0.0, en)).isEqualTo("0${nb}m")
        assertThat(UnitFormat.distance(7.4, en)).isEqualTo("7${nb}m")
        assertThat(UnitFormat.distance(99.4, en)).isEqualTo("99${nb}m")
        assertThat(UnitFormat.distance(99.6, en)).isEqualTo("100${nb}m")
        assertThat(UnitFormat.distance(123.0, en)).isEqualTo("120${nb}m")
        assertThat(UnitFormat.distance(846.0, cs)).isEqualTo("850${nb}m")
        assertThat(UnitFormat.distance(994.0, en)).isEqualTo("990${nb}m")
    }

    @Test fun distanceBoundariesNeverShowFourDigits() {
        assertThat(UnitFormat.distance(995.0, en)).isEqualTo("1.0${nb}km")
        assertThat(UnitFormat.distance(999.5, en)).isEqualTo("1.0${nb}km")
        assertThat(UnitFormat.distance(1_000.0, en)).isEqualTo("1.0${nb}km")
        assertThat(UnitFormat.distance(9_949.0, en)).isEqualTo("9.9${nb}km")
        assertThat(UnitFormat.distance(9_950.0, en)).isEqualTo("10${nb}km")
        assertThat(UnitFormat.distance(12_600.0, en)).isEqualTo("13${nb}km")
    }

    @Test fun distanceUsesLocaleDecimalSeparator() {
        assertThat(UnitFormat.distance(4_230.0, en)).isEqualTo("4.2${nb}km")
        assertThat(UnitFormat.distance(4_230.0, cs)).isEqualTo("4,2${nb}km")
        assertThat(UnitFormat.distance(4_230.0, sk)).isEqualTo("4,2${nb}km")
    }

    @Test fun distanceUnknownIsDash() {
        assertThat(UnitFormat.distance(Double.NaN, en)).isEqualTo("–")
        assertThat(UnitFormat.distance(Double.POSITIVE_INFINITY, en)).isEqualTo("–")
        assertThat(UnitFormat.distance(-3.0, en)).isEqualTo("–")
    }

    @Test fun bytesAreSi() {
        assertThat(UnitFormat.bytes(0, en)).isEqualTo("0${nb}B")
        assertThat(UnitFormat.bytes(999, en)).isEqualTo("999${nb}B")
        assertThat(UnitFormat.bytes(1_000, en)).isEqualTo("1.00${nb}kB")
        assertThat(UnitFormat.bytes(3_400, en)).isEqualTo("3.40${nb}kB")
        assertThat(UnitFormat.bytes(34_600, en)).isEqualTo("34.6${nb}kB")
        assertThat(UnitFormat.bytes(172_000, en)).isEqualTo("172${nb}kB")
        assertThat(UnitFormat.bytes(12_000_000, en)).isEqualTo("12.0${nb}MB")
        assertThat(UnitFormat.bytes(1_234_000_000, cs)).isEqualTo("1,23${nb}GB")
        assertThat(UnitFormat.bytes(1_234_000_000, sk)).isEqualTo("1,23${nb}GB")
    }

    @Test fun bytesRoundingBoundaries() {
        assertThat(UnitFormat.bytes(999_499, en)).isEqualTo("999${nb}kB")
        assertThat(UnitFormat.bytes(999_500, en)).isEqualTo("1.00${nb}MB")
        assertThat(UnitFormat.bytes(9_996, en)).isEqualTo("10.0${nb}kB")
        assertThat(UnitFormat.bytes(Long.MAX_VALUE, en)).endsWith("${nb}TB")
        assertThat(UnitFormat.bytes(-1, en)).isEqualTo("–")
    }

    @Test fun clock() {
        assertThat(UnitFormat.clock(0)).isEqualTo("0:00")
        assertThat(UnitFormat.clock(65_000)).isEqualTo("1:05")
        assertThat(UnitFormat.clock(3_725_000)).isEqualTo("1:02:05")
        assertThat(UnitFormat.clock(-5)).isEqualTo("0:00")
        assertThat(UnitFormat.clock(3_599_999)).isEqualTo("59:59")
    }

    @Test fun durationExact() {
        assertThat(UnitFormat.durationExact(0)).isEqualTo("0${nb}s")
        assertThat(UnitFormat.durationExact(45_000)).isEqualTo("45${nb}s")
        assertThat(UnitFormat.durationExact(600_000)).isEqualTo("10${nb}min")
        assertThat(UnitFormat.durationExact(750_000)).isEqualTo("12${nb}min${nb}30${nb}s")
        assertThat(UnitFormat.durationExact(3_900_000)).isEqualTo("1${nb}h${nb}05${nb}min")
        assertThat(UnitFormat.durationExact(-5)).isEqualTo("0${nb}s")
    }

    @Test fun durationWords() {
        assertThat(UnitFormat.duration(0)).isEqualTo("0${nb}s")
        assertThat(UnitFormat.duration(59_400)).isEqualTo("59${nb}s")
        assertThat(UnitFormat.duration(89_900)).isEqualTo("1${nb}min")
        assertThat(UnitFormat.duration(65 * 60_000L)).isEqualTo("1${nb}h${nb}05${nb}min")
        assertThat(UnitFormat.duration(3 * 3_600_000L)).isEqualTo("3${nb}h")
        assertThat(UnitFormat.duration(51 * 3_600_000L)).isEqualTo("2${nb}d${nb}3${nb}h")
        assertThat(UnitFormat.duration(48 * 3_600_000L)).isEqualTo("2${nb}d")
        assertThat(UnitFormat.duration(-1)).isEqualTo("–")
    }

    @Test fun age() {
        assertThat(UnitFormat.age(0)).isEqualTo("0${nb}s")
        assertThat(UnitFormat.age(12_000)).isEqualTo("12${nb}s")
        assertThat(UnitFormat.age(4 * 60_000L)).isEqualTo("4${nb}min")
        assertThat(UnitFormat.age(2 * 3_600_000L)).isEqualTo("2${nb}h")
        assertThat(UnitFormat.age(-100)).isEqualTo("0${nb}s")
    }

    @Test fun ratioAndSigma() {
        assertThat(UnitFormat.ratio(3.44, en)).isEqualTo("×3.4")
        assertThat(UnitFormat.ratio(3.44, cs)).isEqualTo("×3,4")
        assertThat(UnitFormat.ratio(12.4, en)).isEqualTo("×12")
        assertThat(UnitFormat.ratio(9.96, en)).isEqualTo("×10")
        assertThat(UnitFormat.ratio(Double.NaN, en)).isEqualTo("–")
        assertThat(UnitFormat.sigma(6.24, en)).isEqualTo("6.2σ")
        assertThat(UnitFormat.sigma(6.24, sk)).isEqualTo("6,2σ")
        assertThat(UnitFormat.sigma(14.4, en)).isEqualTo("14σ")
        assertThat(UnitFormat.sigma(-2.5, en)).isEqualTo("\u22122.5σ")
        assertThat(UnitFormat.sigma(Double.NaN, en)).isEqualTo("–")
    }

    @Test fun halfLifeLadder() {
        val y = 31_557_600.0
        assertThat(UnitFormat.halfLife(164.3e-6, en)).isEqualTo("164\u00A0\u03BCs")
        assertThat(UnitFormat.halfLife(0.145, en)).isEqualTo("145\u00A0ms")
        assertThat(UnitFormat.halfLife(26.916 * 60, en)).isEqualTo("26.9${nb}min")
        assertThat(UnitFormat.halfLife(6.15 * 3600, en)).isEqualTo("6.15${nb}h")
        assertThat(UnitFormat.halfLife(138.376 * 86_400, en)).isEqualTo("138${nb}d")
        assertThat(UnitFormat.halfLife(30.04 * y, en)).isEqualTo("30.0${nb}y")
        assertThat(UnitFormat.halfLife(1600 * y, en)).isEqualTo("1600${nb}y")
        assertThat(UnitFormat.halfLife(4.468e9 * y, en)).isEqualTo("4.47${nb}\u00D7${nb}10\u2079${nb}y")
        assertThat(UnitFormat.halfLife(7.54e4 * y, cs)).isEqualTo("7,54${nb}\u00D7${nb}10\u2074${nb}r.")
        assertThat(UnitFormat.halfLife(9.999e4 * y, sk)).isEqualTo("1,00${nb}\u00D7${nb}10\u2075${nb}r.")
        assertThat(UnitFormat.halfLife(0.0, en)).isEqualTo(UnitFormat.DASH)
        assertThat(UnitFormat.halfLife(Double.NaN, en)).isEqualTo(UnitFormat.DASH)
    }

    @Test fun ratioValueAndSignedSigma() {
        assertThat(UnitFormat.ratioValue(3.44, cs)).isEqualTo("3,4")
        assertThat(UnitFormat.ratioValue(Double.POSITIVE_INFINITY, en)).isEqualTo("–")
        assertThat(UnitFormat.ratio(126.7, en)).isEqualTo("×127")
        assertThat(UnitFormat.ratio(12_345.0, en)).isEqualTo("×12\u202F345")
        assertThat(UnitFormat.sigma(4.24, en, signed = true)).isEqualTo("+4.2σ")
        assertThat(UnitFormat.sigma(-0.8, en, signed = true)).isEqualTo("\u22120.8σ")
        assertThat(UnitFormat.sigma(93.6, en, signed = true)).isEqualTo("+94σ")
        assertThat(UnitFormat.sigma(9.97, en, signed = true)).isEqualTo("+10σ")
        assertThat(UnitFormat.sigma(-0.01, en)).isEqualTo("0.0σ")
        assertThat(UnitFormat.sigma(Double.NaN, en, signed = true)).isEqualTo("–")
    }

    /** Every shared formatter, over awkward magnitudes and all three locales: no plain space, no ASCII minus, unit after a no-break space. */
    @Test fun noPlainSpaceNoAsciiMinusAnywhere() {
        val values = listOf(0.0, 0.004, 0.0996, 0.5, 0.9996, 1.0, 9.95, 9.996, 12.3, 99.95, 100.0, 999.5, 1_234.0, 54_321.0, 2.5e6, -0.7, -12.0, -999.5)
        val texts = mutableListOf<String>()
        for (locale in listOf(en, cs, sk)) {
            for (v in values) {
                texts += UnitFormat.distance(v, locale)
                texts += UnitFormat.bytes((v * 1000).toLong(), locale)
                texts += UnitFormat.ratio(v, locale)
                texts += UnitFormat.ratioValue(v, locale)
                texts += UnitFormat.sigma(v, locale)
                texts += UnitFormat.sigma(v, locale, signed = true)
                texts += DoseFormat.significant(v, locale)
                for (m in listOf(DoseFormat.doseRate(v, DoseRateUnit.MICRO_SV_H, locale), DoseFormat.dose(v, locale), DoseFormat.cps(v, locale), DoseFormat.energy(v, locale))) {
                    texts += m.toString()
                    assertThat(m.toString()).contains("\u00A0")
                }
            }
        }
        for (ms in listOf(-5L, 0L, 59_400L, 90_000L, 3_900_000L, 200_000_000L)) {
            texts += UnitFormat.duration(ms)
            texts += UnitFormat.age(ms)
            texts += UnitFormat.clock(ms)
        }
        for (t in texts) {
            assertThat(t).doesNotContain(" ")
            assertThat(t).doesNotContain("-")
        }
        assertThat(UnitFormat.DASH).isEqualTo(DoseFormat.DASH)
    }
}
