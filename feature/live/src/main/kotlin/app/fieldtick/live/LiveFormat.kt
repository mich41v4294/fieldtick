package app.fieldtick.live

import app.fieldtick.model.DoseRateUnit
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

    /** Dose rate in [unit], given µSv/h. 0.085 · 0.12 · 1.23 · 12.3 · 123 · 1 234. */
    fun doseRate(microSvH: Double, unit: DoseRateUnit = DoseRateUnit.MICRO_SV_H, locale: Locale = Locale.getDefault()): String =
        significant(unit.fromMicroSvH(microSvH), locale)

    /** Count rate: 8.4 · 23.6 · 412 · 12 345. */
    fun cps(cps: Double, locale: Locale = Locale.getDefault()): String = when {
        !cps.isFinite() -> DASH
        abs(cps) < 99.95 -> fixed(cps, 1, locale) // 99.96 must not print as "100.0"
        else -> grouped(cps)
    }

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

    /** Session dose in µSv: 0.42 · 3.18 · 12.4. */
    fun dose(microSv: Double, locale: Locale = Locale.getDefault()): String = significant(microSv, locale)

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
        m < 999.5 -> "${m.roundToLong()} m"
        m < 9_950 -> fixed(m / 1000, 1, locale) + " km"
        else -> "${(m / 1000).roundToLong()} km"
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

    /**
     * ~3 significant digits with sensible bounds: < 0.1 → 3 decimals, < 10 → 2, < 100 → 1,
     * else integer with grouping.
     */
    fun significant(v: Double, locale: Locale = Locale.getDefault()): String {
        if (!v.isFinite()) return DASH
        val a = abs(v)
        // Pick the bracket on the value as it will be rounded, so 9.996 prints "10.0", not "10.00".
        return when {
            a < 0.0995 -> fixed(v, 3, locale)
            a < 9.995 -> fixed(v, 2, locale)
            a < 99.95 -> fixed(v, 1, locale)
            else -> grouped(v)
        }
    }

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

    private fun fixed(v: Double, decimals: Int, locale: Locale) = String.format(locale, "%.${decimals}f", v)

    /** Integer with a thin no-break space as the thousands separator (locale independent). */
    private fun grouped(v: Double): String {
        if (!v.isFinite() || abs(v) >= 1e15) return DASH
        val n = v.roundToLong()
        val digits = abs(n).toString()
        if (digits.length <= 4) return (if (n < 0) "-" else "") + digits
        val sb = StringBuilder()
        digits.forEachIndexed { i, c ->
            if (i > 0 && (digits.length - i) % 3 == 0) sb.append('\u202F')
            sb.append(c)
        }
        return (if (n < 0) "-" else "") + sb
    }
}
