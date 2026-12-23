package app.fieldtick.wear.logic

import java.util.Locale
import kotlin.math.abs

/** Number formatting for the watch. Locale-aware (Czech/Slovak use a decimal comma). */
object Fmt {
    private const val DASH = "–"

    /** Dose rate in µSv/h with significant digits that suit the range. */
    fun doseRate(v: Float, locale: Locale = Locale.getDefault()): String = when {
        !v.isFinite() || v < 0f -> DASH
        v < 1f -> String.format(locale, "%.3f", v)
        v < 10f -> String.format(locale, "%.2f", v)
        v < 100f -> String.format(locale, "%.1f", v)
        else -> String.format(locale, "%.0f", v)
    }

    fun cps(v: Float, locale: Locale = Locale.getDefault()): String = when {
        !v.isFinite() || v < 0f -> DASH
        v < 100f -> String.format(locale, "%.1f", v)
        else -> String.format(locale, "%.0f", v)
    }

    /** "×2.4" (one decimal below 10, integer above). */
    fun ratio(r: Float, locale: Locale = Locale.getDefault()): String = when {
        !r.isFinite() || r < 0f -> "×$DASH"
        r < 10f -> "×" + String.format(locale, "%.1f", r)
        else -> "×" + String.format(locale, "%.0f", r)
    }

    /** "4.2σ" with sign for negative deviations. */
    fun sigma(s: Float, locale: Locale = Locale.getDefault()): String =
        if (!s.isFinite()) "${DASH}σ" else String.format(locale, "%.1fσ", s)

    /** Accumulated session dose in µSv. */
    fun dose(v: Float, locale: Locale = Locale.getDefault()): String = when {
        !v.isFinite() || v < 0f -> DASH
        v < 10f -> String.format(locale, "%.2f", v)
        v < 100f -> String.format(locale, "%.1f", v)
        else -> String.format(locale, "%.0f", v)
    }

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
