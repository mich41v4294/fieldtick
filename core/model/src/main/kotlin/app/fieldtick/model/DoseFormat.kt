package app.fieldtick.model

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong

/** A formatted number and its display unit, kept apart so screens can lay them out (value big, unit small). */
data class Measure(val value: String, val unit: String) {
    /** "1.23 mSv/h" with a no-break space. */
    override fun toString(): String = "$value\u00A0$unit"
}

/**
 * The one place that turns dose rates, doses and count rates into display text (phone Live, car, Android Auto, widget,
 * notifications, lists). At most three significant digits, and the unit scales instead of the number growing:
 * µSv/h -> mSv/h -> Sv/h, nSv/h -> µSv/h -> mSv/h -> Sv/h, µR/h -> mR/h -> R/h, µSv -> mSv -> Sv. A value that rounds
 * up into the next step moves up too, so 999.5 µSv/h is "1.00 mSv/h", never "1000 µSv/h". Only counts per second use
 * a "k" suffix.
 *
 * Display units use the upright Greek mu U+03BC: the micro sign U+00B5 renders slanted in Roboto (it looks like an
 * italic µ). Stored and exported data keep U+00B5 / ASCII; this is where display text is converted ([upright]).
 */
object DoseFormat {
    const val MICRO_SIGN = '\u00B5'
    const val UPRIGHT_MU = '\u03BC'
    const val DASH = "–"

    /** Typographic minus (U+2212): negative numbers in display text. Exports, CSV and JSON keep the ASCII hyphen-minus. */
    const val MINUS = '\u2212'

    /** Display text for a number formatted by [String.format]: a leading ASCII hyphen-minus becomes [MINUS]. */
    fun displayMinus(s: String): String = if (s.startsWith("-")) MINUS + s.substring(1) else s

    /** The reverse, for machine formats (CSV, JSON, logs): every [MINUS] back to the ASCII hyphen-minus. */
    fun asciiMinus(s: String): String = s.replace(MINUS, '-')

    /** Display text: U+00B5 (micro sign) becomes the upright U+03BC. */
    fun upright(s: String): String = s.replace(MICRO_SIGN, UPRIGHT_MU)

    private const val STEP_UP = 999.5

    private val SV_H = listOf("Sv/h", "mSv/h", "\u03BCSv/h", "nSv/h")
    private val R_H = listOf("R/h", "mR/h", "\u03BCR/h")

    /** Unit labels from the largest to the smallest; the index of [DoseRateUnit] is its base step. */
    private fun ladder(unit: DoseRateUnit): Pair<List<String>, Int> = when (unit) {
        DoseRateUnit.MICRO_SV_H -> SV_H to 2
        DoseRateUnit.NANO_SV_H -> SV_H to 3
        DoseRateUnit.MICRO_R_H -> R_H to 2
    }

    /** Dose rate given in µSv/h, shown in [unit] and scaled up while it would need four digits. */
    fun doseRate(microSvH: Double, unit: DoseRateUnit = DoseRateUnit.MICRO_SV_H, locale: Locale = Locale.getDefault()): Measure =
        doseRate(microSvH, unit, locale, scaleLike = microSvH)

    /**
     * As [doseRate], but scaled the way [scaleLike] (µSv/h) is, so a value and its "±" uncertainty share one unit:
     * 1.23 mSv/h ± 0.04.
     */
    fun doseRate(microSvH: Double, unit: DoseRateUnit, locale: Locale, scaleLike: Double): Measure {
        val (labels, base) = ladder(unit)
        return scaled(unit.fromMicroSvH(microSvH), labels, base, locale, unit.fromMicroSvH(scaleLike))
    }

    /** Dose given in µSv. */
    fun dose(microSv: Double, locale: Locale = Locale.getDefault()): Measure =
        scaled(microSv, listOf("Sv", "mSv", "\u03BCSv"), 2, locale)

    private val ENERGY = listOf("PeV", "TeV", "GeV", "MeV", "keV")
    private val ENERGY_RATE = listOf("PeV/s", "TeV/s", "GeV/s", "MeV/s", "keV/s")

    /**
     * Energy given in keV (e.g. the total energy deposited in a spectrum): keV -> MeV -> GeV -> TeV -> PeV, so it keeps
     * three significant digits even for a weeks-long accumulation (a day at 100 cps is about 2.6 TeV).
     */
    fun energy(keV: Double, locale: Locale = Locale.getDefault()): Measure = scaled(keV, ENERGY, ENERGY.lastIndex, locale)

    /** Energy rate given in keV/s: keV/s -> MeV/s -> GeV/s -> TeV/s -> PeV/s. */
    fun energyRate(keVPerS: Double, locale: Locale = Locale.getDefault()): Measure =
        scaled(keVPerS, ENERGY_RATE, ENERGY_RATE.lastIndex, locale)

    /** Count rate: one decimal below 100, then whole numbers up to 999, then 1.23k, 12.3k, 123k, 1.23M. */
    fun cps(cps: Double, locale: Locale = Locale.getDefault()): Measure {
        if (!cps.isFinite()) return Measure(DASH, "cps")
        var a = abs(cps)
        if (a < 99.95) return Measure(fixed(cps, 1, locale), "cps")
        if (a < STEP_UP) return Measure(grouped(cps), "cps")
        var scale = 1.0
        var suffix = ""
        for (s in arrayOf("k", "M", "G")) {
            scale *= 1000.0
            suffix = s
            if (a / scale < STEP_UP) break
        }
        a = cps / scale
        return Measure(significant(a, locale) + suffix, "cps")
    }

    private fun scaled(
        value: Double,
        labels: List<String>,
        baseIndex: Int,
        locale: Locale,
        scaleLike: Double = value,
        stepUp: Double = STEP_UP,
        format: (Double) -> String = { significant(it, locale) },
    ): Measure {
        if (!value.isFinite()) return Measure(DASH, labels[baseIndex])
        var ref = if (scaleLike.isFinite()) scaleLike else value
        var v = value
        var i = baseIndex
        while (i > 0 && abs(ref) >= stepUp) { ref /= 1000.0; v /= 1000.0; i-- }
        return Measure(format(v), labels[i])
    }

    /**
     * Dose given in µSv for approximate figures (reference doses): [digits] significant digits, trailing zeros dropped
     * ("0.1 µSv", "4 µSv", "1.6 mSv", "20 mSv"); the unit steps up at a value that would round to 1000.
     */
    fun approxDose(microSv: Double, digits: Int = 2, locale: Locale = Locale.getDefault()): Measure =
        scaled(
            microSv, listOf("Sv", "mSv", "\u03BCSv"), 2, locale,
            stepUp = 1000.0 - 0.5 * 10.0.pow(3 - digits),
            format = { significant(it, digits, trimZeros = true, locale = locale) },
        )

    /**
     * [v] rounded to [digits] significant digits (half up), for approximate values: 2.5, 38, 8.3, 0.1, 4. With
     * [trimZeros] trailing zeros after the decimal separator are dropped ("2.5", not "2.50"; "4", not "4.0"), otherwise
     * the decimals are kept so every value shows [digits] digits. Locale decimal separator; whole numbers of five or
     * more digits are grouped with a thin no-break space like [grouped].
     */
    fun significant(v: Double, digits: Int, trimZeros: Boolean, locale: Locale = Locale.getDefault()): String {
        if (!v.isFinite()) return DASH
        if (v == 0.0) return fixed(0.0, if (trimZeros) 0 else (digits - 1).coerceAtLeast(0), locale)
        val rounded = BigDecimal(v).round(MathContext(digits.coerceAtLeast(1), RoundingMode.HALF_UP))
        // precision - scale - 1 is the decimal exponent of the leading digit.
        val exponent = rounded.precision() - rounded.scale() - 1
        val decimals = if (trimZeros) rounded.stripTrailingZeros().scale().coerceAtLeast(0) else (digits - 1 - exponent).coerceAtLeast(0)
        return if (decimals == 0) grouped(rounded.toDouble()) else fixed(rounded.toDouble(), decimals, locale)
    }

    /**
     * ~3 significant digits with sensible bounds: < 0.1 -> 3 decimals, < 10 -> 2, < 100 -> 1, else integer with
     * grouping (the bracket is chosen on the rounded value, so 9.996 prints "10.0", not "10.00").
     */
    fun significant(v: Double, locale: Locale = Locale.getDefault()): String {
        if (!v.isFinite()) return DASH
        val a = abs(v)
        return when {
            a < 0.0995 -> fixed(v, 3, locale)
            a < 9.995 -> fixed(v, 2, locale)
            a < 99.95 -> fixed(v, 1, locale)
            else -> grouped(v)
        }
    }

    /** [v] with exactly [decimals] decimals; a negative value that rounds to zero prints "0.00", never a negative zero. Negatives use the typographic minus U+2212 ([MINUS]). */
    fun fixed(v: Double, decimals: Int, locale: Locale): String {
        val shown = if (v <= 0.0 && -v < 0.5 * 10.0.pow(-decimals)) 0.0 else v
        return displayMinus(String.format(locale, "%.${decimals}f", shown))
    }

    /** Integer with a thin no-break space as the thousands separator (locale independent). */
    fun grouped(v: Double): String {
        if (!v.isFinite() || abs(v) >= 1e15) return DASH
        val n = v.roundToLong()
        val digits = abs(n).toString()
        if (digits.length <= 4) return (if (n < 0) "$MINUS" else "") + digits
        val sb = StringBuilder()
        digits.forEachIndexed { i, c ->
            if (i > 0 && (digits.length - i) % 3 == 0) sb.append('\u202F')
            sb.append(c)
        }
        return (if (n < 0) "$MINUS" else "") + sb
    }
}
