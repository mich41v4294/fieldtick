package app.fieldtick.community.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.fieldtick.community.R
import app.fieldtick.community.data.Reading
import app.fieldtick.model.UnitFormat
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Number formatting for the viewer (locale-aware decimal separator). */
object CommunityFormat {
    /** Dates are shown in Central European time (the app's field area is CZ/SK). */
    val ZONE: java.time.ZoneId = java.time.ZoneId.of("Europe/Prague")

    /** μSv/h with sensible precision: 0.085, 0.42, 2.4, 37, 120. */
    fun dose(v: Double, locale: Locale = Locale.getDefault()): String {
        if (!v.isFinite()) return UnitFormat.DASH
        val a = abs(v)
        val decimals = when {
            a == 0.0 -> 2
            a < 0.1 -> 3
            a < 10 -> 2
            a < 100 -> 1
            else -> 0
        }
        return String.format(locale, "%.${decimals}f", v)
    }

    /** Raw value as published (cps etc.). */
    fun raw(v: Double, locale: Locale = Locale.getDefault()): String =
        if (v == v.roundToInt().toDouble() && abs(v) < 1e6) v.roundToInt().toString() else String.format(locale, "%.2f", v)

    /** A count rate as published: whole numbers from 100 up, one decimal below. */
    fun count(v: Double, locale: Locale = Locale.getDefault()): String = when {
        !v.isFinite() -> UnitFormat.DASH
        abs(v) >= 100 || v == v.roundToInt().toDouble() -> v.roundToInt().toString()
        else -> String.format(locale, "%.1f", v)
    }

    /** Value in μSv/h when convertible, else the raw value with its own unit. */
    fun reading(r: Reading, locale: Locale = Locale.getDefault()): Pair<String, String> =
        r.microSvH?.let { dose(it, locale) to "μSv/h" } ?: (raw(r.value, locale) to r.unit)

    /** "× 12" with one decimal below 10. */
    fun ratio(r: Double, locale: Locale = Locale.getDefault()): String = app.fieldtick.model.UnitFormat.ratioValue(r, locale)

    fun distance(m: Double, locale: Locale = Locale.getDefault()): String = app.fieldtick.model.UnitFormat.distance(m, locale)

    /** Size of an area: "850 m²", "2.4 ha", "1.8 km²" (no-break space before the unit). */
    fun areaSize(m2: Double, locale: Locale = Locale.getDefault()): String = when {
        m2 < 10_000 -> "${m2.roundToInt()}\u00A0m²"
        m2 < 1_000_000 -> String.format(locale, "%.1f\u00A0ha", m2 / 10_000)
        else -> String.format(locale, "%.1f\u00A0km²", m2 / 1_000_000)
    }

    fun date(ms: Long, locale: Locale = Locale.getDefault()): String =
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).withZone(ZONE).format(Instant.ofEpochMilli(ms))

    fun dateTime(ms: Long, locale: Locale = Locale.getDefault()): String =
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale).withZone(ZONE).format(Instant.ofEpochMilli(ms))

    /** 8 compass points, e.g. "NE" ("SV" in Czech and Slovak). */
    fun cardinal(deg: Double, locale: Locale = Locale.getDefault()): String {
        val names = if (locale.language == "cs" || locale.language == "sk") arrayOf("S", "SV", "V", "JV", "J", "JZ", "Z", "SZ") else arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        val i = (((deg % 360 + 360) % 360 + 22.5) / 45).toInt() % 8
        return names[i]
    }
}

/** "just now", "12 min ago", "3 h ago", "5 d ago". */
@Composable
fun ago(thenMs: Long, nowMs: Long): String {
    val d = (nowMs - thenMs).coerceAtLeast(0)
    val min = (d / 60_000).toInt()
    val h = (d / 3_600_000).toInt()
    val days = (d / 86_400_000).toInt()
    return when {
        min < 1 -> stringResource(R.string.cm_ago_now)
        min < 60 -> pluralStringResource(R.plurals.cm_ago_min, min, min)
        h < 48 -> pluralStringResource(R.plurals.cm_ago_h, h, h)
        else -> pluralStringResource(R.plurals.cm_ago_d, days, days)
    }
}
