package app.fieldtick.ui.doselog

import app.fieldtick.model.DoseFormat
import java.util.Locale

/** Number formatting of the dose log. Values are µSv; larger ones switch to mSv. */
object DoseLogFormat {
    /** No-break space between a number and its unit. */
    const val NBSP = "\u00A0"

    data class Dose(val value: String, val unit: String) {
        val text: String get() = value + NBSP + unit
    }

    /** [microSv] with a unit chosen so the number stays short (the shared [DoseFormat]: μSv up to 999.5, then mSv, then Sv). */
    fun dose(microSv: Double, locale: Locale): Dose {
        val v = if (microSv.isFinite() && microSv > 0.0) microSv else 0.0
        if (v == 0.0) return Dose(String.format(locale, "%.0f", 0.0), "\u03BCSv")
        val m = DoseFormat.dose(v, locale)
        return Dose(m.value, m.unit)
    }

    fun doseText(microSv: Double, locale: Locale): String = dose(microSv, locale).text

    /** Plain number for a text field: the value with at most 4 significant decimals, in [locale]. */
    fun editable(v: Double, locale: Locale): String =
        if (v <= 0.0) "" else java.text.NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 4; isGroupingUsed = false }.format(v)

    /** Days of natural background for the plural string: rounded, at least 1 once the value is ≥ 0.5; null below that. */
    fun wholeDays(days: Double): Int? = if (days.isFinite() && days >= 0.5) Math.round(days).toInt().coerceAtLeast(1) else null
}
