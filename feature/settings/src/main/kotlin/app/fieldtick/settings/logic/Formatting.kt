package app.fieldtick.settings.logic

import app.fieldtick.model.DoseRateUnit
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * Locale-aware number formatting used by the settings UI. Every function takes an explicit
 * [Locale] so results are deterministic in tests (Czech and Slovak use a decimal comma).
 */
object Fmt {

    /** Formats [value] with at most [maxFractionDigits] decimals, trailing zeros dropped. */
    fun decimal(
        value: Double,
        locale: Locale,
        maxFractionDigits: Int = 2,
        minFractionDigits: Int = 0,
        grouping: Boolean = true,
    ): String {
        val nf = NumberFormat.getNumberInstance(locale)
        nf.maximumFractionDigits = maxFractionDigits
        nf.minimumFractionDigits = minFractionDigits
        nf.isGroupingUsed = grouping
        return nf.format(value).replace('\u00A0', '\u202F')
    }

    /**
     * Significant-figure formatting suited to dose rates spanning decades:
     * 0.0123 → "0.012", 1.234 → "1.23", 12.34 → "12.3", 123.4 → "123".
     */
    fun significant(value: Double, locale: Locale, digits: Int = 3, grouping: Boolean = true): String {
        if (value == 0.0 || !value.isFinite()) return decimal(if (value.isFinite()) value else 0.0, locale, 0)
        val magnitude = floor(log10(abs(value))).toInt()
        val decimals = (digits - 1 - magnitude).coerceIn(0, 6)
        return decimal(value, locale, decimals, grouping = grouping)
    }

    /** A dose rate given in µSv/h, converted to and labelled with [unit]. */
    fun doseRate(microSvH: Double, unit: DoseRateUnit, locale: Locale): String =
        // Word joiner after the slash: inside a sentence ("Saves 1 μSv/h and ...") the line never breaks in the middle of the unit.
        "${significant(unit.fromMicroSvH(microSvH), locale)}\u00A0${unit.label.replace("/", "/\u2060")}"

    /**
     * Value only (no unit label) of a µSv/h quantity in [unit], for editable fields. No grouping
     * separators: "1,000" would read back as 1.0 because a comma is accepted as decimal separator.
     */
    fun doseRateValue(microSvH: Double, unit: DoseRateUnit, locale: Locale): String =
        significant(unit.fromMicroSvH(microSvH), locale, digits = 4, grouping = false)

    /** Editable plain value without grouping (see [doseRateValue]). */
    fun editable(value: Double, locale: Locale, digits: Int = 4): String = significant(value, locale, digits, grouping = false)

    /** "×3" / "×2,5". */
    fun times(value: Double, locale: Locale): String = "×" + decimal(value, locale, 1)

    fun sigma(value: Double, locale: Locale): String = decimal(value, locale, 1) + " σ"

    fun percent(pct: Int): String = "$pct\u00A0%"

    /** Seconds with up to one decimal, e.g. 5000 ms → "5 s", 2500 → "2,5 s". */
    fun secondsFromMs(ms: Long, locale: Locale): String = decimal(ms / 1000.0, locale, 1) + "\u00A0s"

    /** "512 B", "3.4 kB", "12 MB", "1.2 GB" (SI units, as Android's Formatter). */
    fun bytes(bytes: Long, locale: Locale): String {
        if (bytes < 1000) return "$bytes B"
        val units = listOf("kB", "MB", "GB", "TB")
        var v = bytes / 1000.0
        var i = 0
        while (v >= 1000 && i < units.lastIndex) { v /= 1000; i++ }
        return decimal(v, locale, if (v < 10) 1 else 0) + " " + units[i]
    }

    /** Short "mm:ss" or "h:mm:ss" duration. */
    fun duration(ms: Long): String {
        val totalS = max(0L, ms / 1000)
        val h = totalS / 3600
        val m = (totalS % 3600) / 60
        val s = totalS % 60
        return if (h > 0) "%d:%02d:%02d".format(Locale.ROOT, h, m, s) else "%d:%02d".format(Locale.ROOT, m, s)
    }

    /** Speech rate "1.0×" style label. */
    fun rate(value: Float, locale: Locale): String = decimal(value.toDouble(), locale, 2, 1) + "×"

    /** Metres or kilometres for blur radius / cell sizes. */
    fun distance(meters: Int, locale: Locale): String =
        if (meters >= 1000) decimal(meters / 1000.0, locale, 1) + "\u00A0km" else "$meters\u00A0m"

    /**
     * Parses user input for a decimal number accepting both '.' and ',' as decimal separator,
     * ignoring spaces (including the narrow no-break space Czech uses for grouping).
     * Returns null for empty or invalid input, NaN and infinities.
     */
    fun parseDecimal(input: String): Double? {
        val cleaned = input.trim()
            .replace("\u00A0", "").replace("\u202F", "").replace(" ", "")
            .replace(',', '.')
        if (cleaned.isEmpty()) return null
        if (cleaned.count { it == '.' } > 1) return null
        if (!cleaned.matches(Regex("^[+-]?(\\d+\\.?\\d*|\\.\\d+)$"))) return null
        return cleaned.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    /**
     * Locale-aware variant: where the locale's decimal separator is '.', a comma followed by
     * exactly three digits ("1,000") is ambiguous (thousands grouping vs decimal comma) and is
     * rejected rather than silently read as 1.0, which could set a threshold 1000× too low.
     */
    fun parseDecimal(input: String, locale: Locale): Double? {
        val sep = java.text.DecimalFormatSymbols.getInstance(locale).decimalSeparator
        if (sep == '.' && Regex(",\\d{3}(\\D|$)").containsMatchIn(input.trim())) return null
        return parseDecimal(input)
    }

    /** Rounds to a "nice" display step to avoid float noise like 0.30000000000000004. */
    fun roundTo(value: Double, step: Double): Double = (value / step).roundToLong() * step
}

/** Inverse of [DoseRateUnit.fromMicroSvH] (the factor is private in :core:model). */
fun DoseRateUnit.toMicroSvH(valueInUnit: Double): Double = valueInUnit / fromMicroSvH(1.0)
