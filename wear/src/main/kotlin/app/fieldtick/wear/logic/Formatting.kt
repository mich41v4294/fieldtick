package app.fieldtick.wear.logic

import java.util.Locale
import kotlin.math.abs

/** Number formatting for the watch. Locale-aware (Czech/Slovak use a decimal comma). */
object Fmt {
    private const val DASH = "–"

    /**
     * At most three significant digits and at most five characters (separator included), whatever the magnitude:
     * 0.123, 1.23, 12.3, 123, 1.2k, 12k, 123k, 1.2M. Rounds half up, and a value that rounds up into the next
     * band uses that band's format (0.9996 -> "1.00", 99.95 -> "100", 999.5 -> "1.0k"). The decimal separator
     * follows [locale]; the k/M suffixes do not. NaN, infinity and negatives give a dash.
     */
    fun sig3(v: Double, locale: Locale = Locale.getDefault()): String {
        if (!v.isFinite() || v < 0.0) return DASH
        // Round half up on the decimal text of the value: 0.9995 * 1000 is 999.4999999999999 in binary floating point,
        // which would print "0.999" for an exact 999.5 µSv/h instead of "1.00" mSv/h.
        fun round(x: Double, scale: Double) =
            java.math.BigDecimal(x.toString()).multiply(java.math.BigDecimal(scale)).setScale(0, java.math.RoundingMode.HALF_UP).toDouble() / scale
        fun fmt(pattern: String, x: Double) = String.format(locale, pattern, x)
        if (v < 1.0) {
            val r = round(v, 1000.0)
            if (r < 1.0) return fmt("%.3f", r)
        }
        if (v < 10.0) {
            val r = round(v, 100.0)
            if (r < 10.0) return fmt("%.2f", r)
        }
        if (v < 100.0) {
            val r = round(v, 10.0)
            if (r < 100.0) return fmt("%.1f", r)
        }
        if (v < 1000.0) {
            val r = round(v, 1.0)
            if (r < 1000.0) return fmt("%.0f", r)
        }
        var x = v / 1000.0
        for (suffix in arrayOf("k", "M", "G")) {
            if (x < 10.0) {
                val r = round(x, 10.0)
                if (r < 10.0) return fmt("%.1f", r) + suffix
            }
            if (x < 1000.0) {
                val r = round(x, 1.0)
                if (r < 1000.0) return fmt("%.0f", r) + suffix
            }
            x /= 1000.0
        }
        return fmt("%.0f", v / 1e9) + "G"
    }

    fun sig3(v: Float, locale: Locale = Locale.getDefault()): String = sig3(v.toDouble(), locale)

    /** Dose rate in µSv/h, three significant digits ([sig3]). */
    fun doseRate(v: Float, locale: Locale = Locale.getDefault()): String = sig3(v, locale)

    /** Counts per second, three significant digits ([sig3]); an exact zero is a plain "0". */
    fun cps(v: Float, locale: Locale = Locale.getDefault()): String = if (v == 0f) "0" else sig3(v, locale)

    /** "×2.4" (one decimal below 10, integer above). */
    fun ratio(r: Float, locale: Locale = Locale.getDefault()): String = when {
        !r.isFinite() || r < 0f -> "×$DASH"
        r < 10f -> "×" + String.format(locale, "%.1f", r)
        else -> "×" + String.format(locale, "%.0f", r)
    }

    /** "4.2σ" with sign for negative deviations; whole numbers from ±100 so the chip stays narrow. */
    fun sigma(s: Float, locale: Locale = Locale.getDefault()): String = when {
        !s.isFinite() -> "${DASH}σ"
        abs(s) >= 100f -> String.format(locale, "%.0fσ", s)
        else -> String.format(locale, "%.1fσ", s)
    }

    /** Accumulated dose number (the unit is chosen by [SurfaceFormat.dose]), three significant digits. */
    fun dose(v: Float, locale: Locale = Locale.getDefault()): String = sig3(v, locale)

    /** "±12%" relative error. */
    fun errPct(p: Float): String = if (!p.isFinite() || p < 0f) "" else "±${(p + 0.5f).toInt()}%"

    /** Compact age: "now", "8 s", "3 min", "2 h". */
    fun age(ms: Long): String {
        val s = abs(ms) / 1000
        return when {
            s < 2 -> "0 s"
            s < 120 -> "$s s"
            s < 7200 -> "${s / 60} min"
            else -> "${s / 3600} h"
        }
    }
}
