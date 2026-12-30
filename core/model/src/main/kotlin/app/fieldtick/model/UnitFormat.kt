package app.fieldtick.model

import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Display text for the quantities that are not doses (see [DoseFormat] for those): distance, byte sizes, durations,
 * ages, ratios and significance. One convention for the whole app: a no-break space (U+00A0) between number and unit,
 * the decimal separator of the given [Locale], U+2212 for negatives, at most three significant digits, and an en dash
 * ([DASH]) for a value that is unknown. Exports keep their own documented machine formats.
 */
object UnitFormat {
    const val NBSP = '\u00A0'

    /** Placeholder for an unknown value (the one definition; the per-feature formatters alias it). */
    const val DASH = DoseFormat.DASH

    private fun unit(number: String, unit: String): String = "$number$NBSP$unit"

    // --- distance --------------------------------------------------------------------------------

    /**
     * Distance: "0 m", "47 m", "850 m" (whole metres below 100 m, 10 m steps up to 995 m), "1.2 km", "12 km".
     * Unknown, infinite or negative -> [DASH]. 995 m and above reads as "1.0 km", never "1000 m".
     */
    fun distance(meters: Double, locale: Locale = Locale.getDefault()): String {
        if (!meters.isFinite() || meters < 0) return DASH
        return when {
            meters < 99.5 -> unit(meters.roundToLong().toString(), "m")
            meters < 995 -> unit((meters / 10).roundToLong().times(10).toString(), "m")
            meters < 9_950 -> unit(DoseFormat.fixed(meters / 1000, 1, locale), "km")
            else -> unit((meters / 1000).roundToLong().toString(), "km")
        }
    }

    // --- bytes -----------------------------------------------------------------------------------

    private val BYTE_UNITS = listOf("kB", "MB", "GB", "TB")

    /**
     * File size in SI units (1 kB = 1000 B, as Android's own Formatter shows sizes): "512 B", "3.40 kB", "34.6 MB",
     * "172 MB", "2.50 GB". Three significant digits; a value that rounds up to 1000 moves to the next unit.
     * Negative or unknown -> [DASH].
     */
    fun bytes(bytes: Long, locale: Locale = Locale.getDefault()): String {
        if (bytes < 0) return DASH
        if (bytes < 1000) return unit(bytes.toString(), "B")
        var v = bytes / 1000.0
        var i = 0
        while (i < BYTE_UNITS.lastIndex && abs(v) >= 999.5) { v /= 1000; i++ }
        val decimals = when {
            v < 9.995 -> 2
            v < 99.95 -> 1
            else -> 0
        }
        // 9.996 rounds to 10.00 at two decimals: step the precision down instead of printing four digits.
        val text = DoseFormat.fixed(v, decimals, locale)
        return unit(text, BYTE_UNITS[i])
    }

    // --- durations and ages ----------------------------------------------------------------------

    /** Clock style for a running or remaining time: "0:05", "12:30", "1:02:05". Negative counts as zero. */
    fun clock(ms: Long): String {
        val total = ms.coerceAtLeast(0) / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
    }

    /**
     * Compact words-and-units duration: "38 s", "12 min", "1 h 05 min", "4 h", "2 d 3 h". Rounds to whole minutes above
     * one minute. Negative -> [DASH].
     */
    fun duration(ms: Long): String {
        if (ms < 0) return DASH
        if (ms < 60_000) return unit((ms / 1000.0).roundToLong().toString(), "s")
        val totalMin = (ms / 60_000.0).roundToLong()
        val d = totalMin / (60 * 24)
        val h = (totalMin / 60) % 24
        val m = totalMin % 60
        return when {
            d > 0 -> if (h > 0) "${unit("$d", "d")}$NBSP$h${NBSP}h" else unit("$d", "d")
            h > 0 -> if (m > 0) "${unit("$h", "h")}$NBSP${m.toString().padStart(2, '0')}${NBSP}min" else unit("$h", "h")
            else -> unit("$m", "min")
        }
    }

    /**
     * Exact words-and-units duration for a measurement time: "45 s", "12 min 30 s", "10 min", "1 h 05 min". Whole seconds
     * (rounded) below an hour, from an hour on hours and whole minutes (the seconds are dropped). Negative counts as zero.
     */
    fun durationExact(ms: Long): String {
        val s = (ms.coerceAtLeast(0) / 1000.0).roundToLong()
        return when {
            s < 60 -> unit("$s", "s")
            s < 3600 -> if (s % 60 == 0L) unit("${s / 60}", "min") else "${unit("${s / 60}", "min")}$NBSP${s % 60}${NBSP}s"
            else -> "${unit("${s / 3600}", "h")}$NBSP${((s % 3600) / 60).toString().padStart(2, '0')}${NBSP}min"
        }
    }

    /** Age for an "… ago" template: "0 s", "12 s", "4 min", "2 h". Negative counts as zero. */
    fun age(ms: Long): String {
        val s = ms.coerceAtLeast(0) / 1000
        return when {
            s < 60 -> unit("$s", "s")
            s < 3600 -> unit("${s / 60}", "min")
            else -> unit("${s / 3600}", "h")
        }
    }

    // --- half-lives ------------------------------------------------------------------------------

    private const val YEAR_S = 31_557_600.0
    private const val SUPERSCRIPT = "\u2070\u00B9\u00B2\u00B3\u2074\u2075\u2076\u2077\u2078\u2079"

    /**
     * Radioactive half-life from seconds: "164 \u03BCs", "3.06 min", "6.15 h", "138 d", "1600 y", "4.47 \u00D7 10\u2079 y" (years from
     * 10 000 on are written in powers of ten). Three significant digits; the year unit is "r." in Czech and Slovak.
     * Unknown or not positive -> [DASH].
     */
    fun halfLife(seconds: Double, locale: Locale = Locale.getDefault()): String {
        if (!seconds.isFinite() || seconds <= 0) return DASH
        fun sig(v: Double, u: String) = unit(DoseFormat.significant(v, locale), u)
        val year = if (locale.language == "cs" || locale.language == "sk") "r." else "y"
        return when {
            seconds < 1e-3 -> sig(seconds * 1e6, "\u03BCs")
            seconds < 1.0 -> sig(seconds * 1e3, "ms")
            seconds < 60.0 -> sig(seconds, "s")
            seconds < 3600.0 -> sig(seconds / 60.0, "min")
            seconds < 86_400.0 -> sig(seconds / 3600.0, "h")
            seconds < YEAR_S -> sig(seconds / 86_400.0, "d")
            seconds / YEAR_S < 10_000.0 -> sig(seconds / YEAR_S, year)
            else -> {
                val years = seconds / YEAR_S
                var exp = floor(log10(years)).toInt()
                var mantissa = years / 10.0.pow(exp)
                // 9.996 would print "10.0": move to the next power of ten instead.
                if (mantissa >= 9.995) { mantissa = 1.0; exp++ }
                val power = exp.toString().map { SUPERSCRIPT[it - '0'] }.joinToString("")
                "${DoseFormat.significant(mantissa, locale)}$NBSP\u00D7${NBSP}10$power$NBSP$year"
            }
        }
    }

    // --- ratios and significance -----------------------------------------------------------------

    /** Multiplier: "×3.4", "×12", "×1 500" (one decimal below 10, whole numbers above). Unknown -> [DASH] (no "×"). */
    fun ratio(value: Double, locale: Locale = Locale.getDefault()): String =
        if (!value.isFinite()) DASH else "×" + ratioValue(value, locale)

    /** The number of [ratio] without the "×", for strings that carry their own multiplication sign. Unknown -> [DASH]. */
    fun ratioValue(value: Double, locale: Locale = Locale.getDefault()): String {
        if (!value.isFinite()) return DASH
        return if (abs(value) < 9.95) DoseFormat.fixed(value, 1, locale) else DoseFormat.grouped(value)
    }

    /**
     * Statistical significance: "6.2σ", "14σ"; with [signed] an explicit sign ("+4.2σ", "\u22120.8σ", "+38σ").
     * A value that rounds to zero never prints a minus. Unknown -> [DASH].
     */
    fun sigma(value: Double, locale: Locale = Locale.getDefault(), signed: Boolean = false): String {
        if (!value.isFinite()) return DASH
        val a = abs(value)
        val body = if (a < 9.95) DoseFormat.fixed(a, 1, locale) else DoseFormat.grouped(a)
        val negative = value < 0 && body.any { it in '1'..'9' }
        val sign = when {
            negative -> DoseFormat.MINUS.toString()
            signed -> "+"
            else -> ""
        }
        return "$sign${body}σ"
    }
}
