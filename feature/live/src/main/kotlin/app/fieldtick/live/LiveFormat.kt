package app.fieldtick.live

import app.fieldtick.model.DoseFormat
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.Measure
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Pure, locale-aware number formatting for the Live screen. No Android dependencies, so it is
 * unit-tested directly. Precision rules are chosen so the hero never jitters between widths at
 * typical field levels and always shows ~3 significant digits.
 */
object LiveFormat {
    const val DASH = "–"

    /**
     * Dose rate number for [unit], given µSv/h, scaled up while it would need four digits (the matching unit is
     * [doseRateUnit]; use [doseRateText] when both go into one string): 0.085 · 0.12 · 1.23 · 12.3 · 123 · 1.00 (mSv/h).
     */
    fun doseRate(microSvH: Double, unit: DoseRateUnit = DoseRateUnit.MICRO_SV_H, locale: Locale = Locale.getDefault()): String =
        DoseFormat.doseRate(microSvH, unit, locale).value

    /** The unit that goes with [doseRate] for the same reading: µSv/h, mSv/h or Sv/h (upright mu). */
    fun doseRateUnit(microSvH: Double, unit: DoseRateUnit = DoseRateUnit.MICRO_SV_H): String =
        DoseFormat.doseRate(microSvH, unit, Locale.ROOT).unit

    /** Number and unit together, "1.00 mSv/h" with a no-break space. */
    fun doseRateText(microSvH: Double, unit: DoseRateUnit = DoseRateUnit.MICRO_SV_H, locale: Locale = Locale.getDefault()): String =
        DoseFormat.doseRate(microSvH, unit, locale).toString()

    fun doseRateMeasure(microSvH: Double, unit: DoseRateUnit = DoseRateUnit.MICRO_SV_H, locale: Locale = Locale.getDefault()): Measure =
        DoseFormat.doseRate(microSvH, unit, locale)

    /** [microSvH] as a number scaled like [scaleLike] (the unit is [doseRateUnit] of [scaleLike]): a value and its "±" share one unit. */
    fun doseRateLike(microSvH: Double, scaleLike: Double, unit: DoseRateUnit = DoseRateUnit.MICRO_SV_H, locale: Locale = Locale.getDefault()): String =
        DoseFormat.doseRate(microSvH, unit, locale, scaleLike).value

    /** Count rate: 8.4 · 23.6 · 412 · 1.23k · 12.3k (only counts per second use "k"). */
    fun cps(cps: Double, locale: Locale = Locale.getDefault()): String = DoseFormat.cps(cps, locale).value

    /** "×1.4", "×12", "×240". */
    fun ratio(ratio: Double, locale: Locale = Locale.getDefault()): String = when {
        !ratio.isFinite() -> DASH
        ratio < 9.95 -> "×" + fixed(ratio, 1, locale)
        else -> "×" + grouped(ratio)
    }

    /**
     * Short device label for the status row when the full name doesn't fit: the model and the last
     * (up to three) characters of the serial, "RC-110 …234". Just the model if the serial has no
     * alphanumeric tail; null without a model.
     */
    fun shortDeviceName(model: String, serial: String): String? {
        val m = model.trim()
        if (m.isEmpty()) return null
        val tail = serial.trim().takeLastWhile { it.isLetterOrDigit() }.takeLast(3)
        return if (tail.isEmpty()) m else "$m\u00A0…$tail"
    }

    /**
     * [text] if it [fits]; otherwise the longest "head…tail" (tail up to three characters, e.g. "RC-110-…001") that
     * fits; if none does, the shortest one ("R…1") so the caller's own ellipsis can still trim it.
     */
    fun middleEllipsis(text: String, fits: (String) -> Boolean): String {
        if (fits(text)) return text
        for (kept in text.length - 1 downTo 2) {
            val tail = minOf(3, kept / 2)
            val candidate = text.take(kept - tail) + "…" + text.takeLast(tail)
            if (fits(candidate)) return candidate
        }
        return text.take(1) + "…" + text.takeLast(1)
    }

    /** Significance: "+4.2σ", "−0.8σ", "+38σ". */
    fun sigma(sigma: Double, locale: Locale = Locale.getDefault()): String {
        if (!sigma.isFinite()) return DASH
        val sign = if (sigma < 0) "−" else "+"
        val a = abs(sigma)
        val body = if (a < 9.95) fixed(a, 1, locale) else grouped(a)
        return "$sign${body}σ"
    }

    /** Relative error "±4%" (integer percent, 1..999; unknown → "±?"). */
    fun relErr(pct: Double): String =
        if (!pct.isFinite()) "±?" else "±" + pct.coerceIn(1.0, 999.0).roundToLong() + "%"

    /** Session dose number: 0.42 · 3.18 · 12.4 · 123 · 1.23 (mSv); the unit is [doseUnit]. */
    fun dose(microSv: Double, locale: Locale = Locale.getDefault()): String = DoseFormat.dose(microSv, locale).value

    /** The unit that goes with [dose]: µSv, mSv or Sv. */
    fun doseUnit(microSv: Double): String = DoseFormat.dose(microSv, Locale.ROOT).unit

    /** Number and unit together, "1.23 mSv". */
    fun doseText(microSv: Double, locale: Locale = Locale.getDefault()): String = DoseFormat.dose(microSv, locale).toString()

    /** Elapsed or remaining time as m:ss or h:mm:ss. */
    fun duration(ms: Long): String {
        val total = (ms.coerceAtLeast(0) / 1000)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.ROOT, "%d:%02d", m, s)
    }

    /** Distance: "850 m", "1.2 km", "12 km". */
    fun distance(m: Double, locale: Locale = Locale.getDefault()): String = when {
        !m.isFinite() -> DASH
        m < 999.5 -> "${m.roundToLong()}\u00A0m"
        m < 9_950 -> fixed(m / 1000, 1, locale) + "\u00A0km"
        else -> "${(m / 1000).roundToLong()}\u00A0km"
    }

    /** Compact age with SI-style units: "0 s", "12 s", "4 min", "2 h". Used inside an "… ago" template. */
    fun age(ms: Long): String {
        val s = ms.coerceAtLeast(0) / 1000
        return when {
            s < 60 -> "$s s"
            s < 3600 -> "${s / 60} min"
            else -> "${s / 3600} h"
        }
    }

    /** Coordinates as "49.1953° N, 16.6083° E". */
    fun latLon(lat: Double, lon: Double): String {
        val ns = if (lat >= 0) "N" else "S"
        val ew = if (lon >= 0) "E" else "W"
        return String.format(Locale.ROOT, "%.4f° %s, %.4f° %s", abs(lat), ns, abs(lon), ew)
    }

    /** ~3 significant digits, see [DoseFormat.significant]. */
    fun significant(v: Double, locale: Locale = Locale.getDefault()): String = DoseFormat.significant(v, locale)

    /**
     * Coarse value for screen-reader announcements: 2 significant digits, so a polite live
     * region only speaks when the reading changes meaningfully, not on every 0.5 s update.
     */
    fun spokenDoseRate(microSvH: Double, unit: DoseRateUnit, locale: Locale = Locale.getDefault()): String =
        twoSig(unit.fromMicroSvH(microSvH), locale)

    fun spokenCps(cps: Double, locale: Locale = Locale.getDefault()): String = twoSig(cps, locale)

    /** True when [twoSig] prints [v] with a decimal part (0 < |v| < 10): "0,25", "9,9", but "0", "12". */
    fun twoSigHasFraction(v: Double): Boolean = v.isFinite() && v != 0.0 && abs(v) < 10.0

    /** 2 significant digits: 0.084 → "0.084", 0.123 → "0.12", 1.37 → "1.4", 137 → "140". */
    fun twoSig(v: Double, locale: Locale = Locale.getDefault()): String {
        if (!v.isFinite()) return DASH
        if (v == 0.0) return "0"
        val exp = floor(log10(abs(v))).toInt()
        val decimals = (1 - exp).coerceAtLeast(0)
        val factor = 10.0.pow(exp - 1)
        val rounded = (v / factor).roundToLong() * factor
        return if (decimals == 0) grouped(rounded) else fixed(rounded, decimals, locale)
    }

    private fun fixed(v: Double, decimals: Int, locale: Locale) = DoseFormat.fixed(v, decimals, locale)

    private fun grouped(v: Double): String = DoseFormat.grouped(v)
}
