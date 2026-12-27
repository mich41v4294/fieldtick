package app.fieldtick.sessions.format

import app.fieldtick.export.ExportFormat
import app.fieldtick.export.FindValues
import app.fieldtick.export.RadiaCodeNames
import app.fieldtick.model.DoseFormat
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.Measure
import java.text.DecimalFormatSymbols
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * User-facing formatting for the sessions/finds screens. Pure Kotlin (testable on the JVM):
 * decimal separators follow [Locale] (Czech/Slovak use a comma), digits are always ASCII, and
 * units are SI symbols that read the same in cs/sk/en (`h`, `min`, `s`, `m`, `km`).
 *
 * Never use these for files: machine-readable output goes through `:core:export`'s `ExportFormat`.
 */
object SessionFormat {

    private fun localize(s: String, locale: Locale): String {
        val sep = DecimalFormatSymbols.getInstance(locale).decimalSeparator
        return if (sep == '.') s else s.replace('.', sep)
    }

    /** Dose rate in [unit], 3 significant digits (`0.123`, `2.35`, `23.5`, `235`), no unit. */
    fun doseRate(microSvH: Double, locale: Locale, unit: DoseRateUnit = DoseRateUnit.MICRO_SV_H): String =
        if (!microSvH.isFinite()) DASH else localize(FindValues.doseRate(unit.fromMicroSvH(microSvH)), locale)

    /**
     * Dose rate with its unit symbol separated by a no-break space: `2,35 μSv/h`. Scales the unit like every phone
     * screen ([DoseFormat]): at most three significant digits, `1,00 mSv/h` instead of `1000 μSv/h`.
     */
    fun doseRateWithUnit(microSvH: Double, locale: Locale, unit: DoseRateUnit = DoseRateUnit.MICRO_SV_H): String =
        if (!microSvH.isFinite()) DASH + NBSP + unit.label else DoseFormat.doseRate(microSvH, unit, locale).toString()

    /** Headline dose rate as number and (scaled) unit, for the big value with a small unit beside it. */
    fun doseRateMeasure(microSvH: Double, locale: Locale, unit: DoseRateUnit = DoseRateUnit.MICRO_SV_H): Measure =
        if (!microSvH.isFinite()) Measure(DASH, unit.label) else DoseFormat.doseRate(microSvH, unit, locale)

    /** Accumulated dose (µSv), 3 significant digits: `0.42`, `3.21`, `12.4`. */
    fun dose(microSv: Double, locale: Locale): String =
        if (!microSv.isFinite()) DASH else localize(FindValues.doseRate(microSv), locale)

    /** Accumulated dose as number and scaled unit (μSv, mSv, Sv), three significant digits. */
    fun doseMeasure(microSv: Double, locale: Locale): Measure =
        if (!microSv.isFinite()) Measure(DASH, "\u03BCSv") else DoseFormat.dose(microSv, locale)

    /** `182`, `45.3`, `3.21`. */
    fun cps(cps: Double, locale: Locale): String =
        if (!cps.isFinite()) DASH else localize(FindValues.cps(cps), locale)

    /** Background ratio with the multiplication sign: `×12`, `×3.4` (`×3,4` in cs). */
    fun ratio(r: Double?, locale: Locale): String =
        if (r == null || !r.isFinite() || r <= 0) DASH else "×" + localize(FindValues.ratio(r), locale)

    /**
     * `± 0.06` style uncertainty with the same number of decimals as [value]'s formatting.
     * Values and their uncertainty are stored in µSv/h and are converted together to [unit].
     */
    fun withSigma(
        value: Double,
        sigma: Double,
        locale: Locale,
        unit: DoseRateUnit = DoseRateUnit.MICRO_SV_H,
    ): String {
        if (!value.isFinite()) return DASH
        val shownValue = unit.fromMicroSvH(value)
        val shownSigma = unit.fromMicroSvH(sigma)
        val v = FindValues.doseRate(shownValue)
        if (!shownSigma.isFinite() || shownSigma <= 0) return localize(v, locale)
        val decimals = v.substringAfter('.', "").length
        val s = ExportFormat.fixed(shownSigma, decimals.coerceAtLeast(significantDecimals(shownSigma)))
        val vFixed = ExportFormat.fixed(shownValue, s.substringAfter('.', "").length)
        return localize(vFixed, locale) + NBSP + "±" + NBSP + localize(s, locale)
    }

    /** Decimals needed to show [x] with 1 significant digit (capped at 3). */
    private fun significantDecimals(x: Double): Int {
        var d = 0
        var v = abs(x)
        while (v < 1.0 && d < 3 && v > 0) { v *= 10; d++ }
        return d
    }

    /** Significance in σ: `6.2σ`, `14σ`. */
    fun sigma(s: Double, locale: Locale): String =
        if (!s.isFinite()) DASH else localize(if (abs(s) < 10) ExportFormat.decimal(s, 1) else ExportFormat.decimal(s, 0), locale) + "σ"

    /**
     * Compact duration: `38 s`, `12 min`, `1 h 05 min`, `4 h`, `2 d 3 h`. Negative/unknown → `—`.
     * Rounds to whole minutes above one minute.
     */
    fun duration(ms: Long): String {
        if (ms < 0) return DASH
        if (ms < 60_000) return "${(ms / 1000.0).roundToLong()}${NBSP}s"
        val totalMin = (ms / 60_000.0).roundToLong()
        val d = totalMin / (60 * 24)
        val h = (totalMin / 60) % 24
        val m = totalMin % 60
        return when {
            d > 0 -> if (h > 0) "$d${NBSP}d$NBSP$h${NBSP}h" else "$d${NBSP}d"
            h > 0 -> if (m > 0) "$h${NBSP}h$NBSP${m.toString().padStart(2, '0')}${NBSP}min" else "$h${NBSP}h"
            else -> "$m${NBSP}min"
        }
    }

    /** Distance: `0 m`, `850 m`, `1.2 km` (`1,2 km` in cs), `12 km`. */
    fun distance(m: Double, locale: Locale): String {
        if (!m.isFinite() || m < 0) return DASH
        return when {
            m < 995 -> "${roundTo(m, if (m < 100) 1 else 10)}${NBSP}m"
            m < 9_950 -> localize(ExportFormat.fixed(m / 1000.0, 1), locale) + "${NBSP}km"
            else -> "${(m / 1000.0).roundToLong()}${NBSP}km"
        }
    }

    /** Speed in km/h: `0.8 km/h`, `4.2 km/h` (`4,2 km/h` in cs), `12 km/h`; unknown → `—`. */
    fun speed(mps: Double, locale: Locale): String {
        if (!mps.isFinite() || mps < 0) return DASH
        val kmh = mps * 3.6
        val digits = if (kmh < 9.95) localize(ExportFormat.fixed(kmh, 1), locale) else kmh.roundToLong().toString()
        return digits + "${NBSP}km/h"
    }

    /** Elevation in whole metres: `312 m`, `−12 m` (a true minus below sea level). */
    fun elevation(m: Double, locale: Locale, withUnit: Boolean = true): String {
        if (!m.isFinite()) return DASH
        val r = m.roundToLong()
        val digits = localizeInt(kotlin.math.abs(r), locale)
        return (if (r < 0) "−" else "") + digits + if (withUnit) "${NBSP}m" else ""
    }

    /** Whole-number grouping per locale (`1 234` in cs, `1,234` in en). */
    private fun localizeInt(v: Long, locale: Locale): String = java.text.NumberFormat.getIntegerInstance(locale).format(v)

    private fun roundTo(v: Double, step: Int): Long = ((v / step).roundToLong() * step)

    /** Localised medium date: `23 Dec 2026` (en), `23. 12. 2026` (cs). */
    fun date(wallMs: Long, locale: Locale, zone: ZoneId): String =
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).withZone(zone).format(Instant.ofEpochMilli(wallMs))

    /** Localised short time: `14:05` (cs/sk/en-GB), `2:05 PM` (en-US). */
    fun time(wallMs: Long, locale: Locale, zone: ZoneId): String =
        DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).withZone(zone).format(Instant.ofEpochMilli(wallMs))
            .replace('\u202f', NBSP).replace(' ', NBSP)

    private val LEGACY_ENGLISH_DATE = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH)

    /**
     * Outing names saved by older builds are the English medium date ("Dec 27, 2026"). Such a name is shown as a date in
     * [locale]; every other (typed or generated) name is returned untouched.
     */
    fun localizeLegacyDateName(name: String, locale: Locale): String {
        val d = runCatching { java.time.LocalDate.parse(name.trim(), LEGACY_ENGLISH_DATE) }.getOrNull() ?: return name
        return DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(d)
    }

    /** Date and time. */
    fun dateTime(wallMs: Long, locale: Locale, zone: ZoneId): String = date(wallMs, locale, zone) + " " + time(wallMs, locale, zone)

    /** `09:12–13:40`; open-ended while recording: `09:12–`. */
    fun timeRange(startMs: Long, endMs: Long?, locale: Locale, zone: ZoneId): String =
        time(startMs, locale, zone) + "–" + (endMs?.let { time(it, locale, zone) } ?: "")

    /** Stand-alone month and year for list section headers: `December 2026`, `prosinec 2026`. */
    fun monthHeader(wallMs: Long, locale: Locale, zone: ZoneId): String {
        val s = DateTimeFormatter.ofPattern("LLLL yyyy", locale).withZone(zone).format(Instant.ofEpochMilli(wallMs))
        return s.replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
    }

    /** Short weekday + day for session titles: `Wed 23 Dec` / `st 23. 12.`. */
    fun shortDay(wallMs: Long, locale: Locale, zone: ZoneId): String {
        val pattern = if (locale.language == "cs" || locale.language == "sk") "EEE d. M." else "EEE d MMM"
        return DateTimeFormatter.ofPattern(pattern, locale).withZone(zone).format(Instant.ofEpochMilli(wallMs))
    }

    /** Coordinates for display: `50.38612° N, 12.91403° E`. */
    fun latLon(lat: Double, lon: Double, decimals: Int = 5): String {
        if (!lat.isFinite() || !lon.isFinite()) return DASH
        val ns = if (lat >= 0) "N" else "S"
        val ew = if (lon >= 0) "E" else "W"
        return ExportFormat.fixed(abs(lat), decimals) + "°$NBSP$ns, " +
            ExportFormat.fixed(abs(lon), decimals) + "°$NBSP$ew"
    }

    /** Short model label: `RC-110` from `RadiaCode-110`, `RC-110`, or a serial `RC-110-000042`. */
    fun shortModel(model: String?, serial: String?): String? {
        val long = RadiaCodeNames.modelName(model, serial) ?: return null
        return if (long.startsWith("RadiaCode-")) "RC-" + long.removePrefix("RadiaCode-") else long
    }

    const val DASH = "—"
    const val NBSP = '\u00a0'
}
