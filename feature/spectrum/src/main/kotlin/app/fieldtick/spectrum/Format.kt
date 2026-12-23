package app.fieldtick.spectrum

import androidx.annotation.StringRes
import app.fieldtick.signal.spectrum.HintConfidence
import app.fieldtick.signal.spectrum.SourceHint
import java.text.DecimalFormatSymbols
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToLong

/**
 * Display formatting. Numbers are built with `Locale.ROOT` digits; text labels then pass through [decimal] so
 * Czech/Slovak show a decimal comma (plot-canvas labels stay ROOT). The English texts here back unit tests and
 * non-UI uses; composables use the string resources ([hintTitleRes], [confidenceRes]) so the UI follows the app
 * language.
 */
internal object Fmt {
    /**
     * Replaces the decimal point of ROOT-formatted numbers in [text] (a '.' between two digits) with [locale]'s
     * decimal separator: "12.5 k" → "12,5 k" in cs/sk. Thousands are grouped with [THIN_NBSP], so a comma never
     * appears as a grouping separator.
     */
    fun decimal(text: String, locale: Locale): String {
        val sep = DecimalFormatSymbols.getInstance(locale).decimalSeparator
        if (sep == '.' || '.' !in text) return text
        val sb = StringBuilder(text)
        for (i in 1 until sb.length - 1) {
            if (sb[i] == '.' && sb[i - 1].isDigit() && sb[i + 1].isDigit()) sb.setCharAt(i, sep)
        }
        return sb.toString()
    }

    /** 45 s, 12 min 30 s, 1 h 05 min. */
    fun duration(seconds: Double): String {
        val s = seconds.coerceAtLeast(0.0).roundToLong()
        return when {
            s < 60 -> "$s s"
            s < 3600 -> if (s % 60 == 0L) "${s / 60} min" else "${s / 60} min ${s % 60} s"
            else -> String.format(Locale.ROOT, "%d h %02d min", s / 3600, (s % 3600) / 60)
        }
    }

    /** Compact clock form for tiles: 0:45, 12:30, 1:05:00. */
    fun clock(seconds: Double): String {
        val s = seconds.coerceAtLeast(0.0).roundToLong()
        return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
        else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
    }

    /**
     * Thousands are grouped with a narrow no-break space (1 522), never a comma: in Czech/Slovak "1,522" reads
     * as 1.522, a thousandfold misreading of a count rate.
     */
    fun rate(cps: Double): String = when {
        cps >= 100 -> groupThousands(String.format(Locale.ROOT, "%.0f", cps))
        cps >= 10 -> String.format(Locale.ROOT, "%.1f", cps)
        else -> String.format(Locale.ROOT, "%.2f", cps)
    }

    /** Inserts [THIN_NBSP] every three digits into a plain integer string ("-1234567" → "-1 234 567"). */
    fun groupThousands(digits: String): String {
        val neg = digits.startsWith('-')
        val d = if (neg) digits.substring(1) else digits
        val sb = StringBuilder()
        for ((i, ch) in d.withIndex()) {
            if (i > 0 && (d.length - i) % 3 == 0) sb.append(THIN_NBSP)
            sb.append(ch)
        }
        return if (neg) "-$sb" else sb.toString()
    }

    /** U+202F NARROW NO-BREAK SPACE: the language-neutral thousands separator (SI / ISO 80000). */
    const val THIN_NBSP = '\u202F'

    fun percent(f: Double): String = String.format(Locale.ROOT, "%.0f", f * 100)

    fun date(wallMs: Long, zone: TimeZone = TimeZone.getDefault()): String =
        date(wallMs, "d MMM yyyy, HH:mm", Locale.ENGLISH, zone)

    /** [date] with a localised [pattern] (string resource `sp_date_pattern`) and [locale]. */
    fun date(wallMs: Long, pattern: String, locale: Locale, zone: TimeZone = TimeZone.getDefault()): String =
        SimpleDateFormat(pattern, locale).apply { timeZone = zone }.format(Date(wallMs))

    fun hintTitle(h: SourceHint): String = when (h) {
        SourceHint.NONE -> "No clear source"
        SourceHint.POTASSIUM -> "Potassium-rich"
        SourceHint.URANIUM -> "Uranium series"
        SourceHint.THORIUM -> "Thorium series"
        SourceHint.URANIUM_THORIUM -> "Uranium + thorium"
        SourceHint.CESIUM_137 -> "Caesium-137"
    }

    fun hintShort(h: SourceHint): String = when (h) {
        SourceHint.NONE -> "—"
        SourceHint.POTASSIUM -> "K"
        SourceHint.URANIUM -> "U"
        SourceHint.THORIUM -> "Th"
        SourceHint.URANIUM_THORIUM -> "U+Th"
        SourceHint.CESIUM_137 -> "Cs"
    }

    fun confidence(c: HintConfidence): String = when (c) {
        HintConfidence.INSUFFICIENT -> "Not enough data"
        HintConfidence.LOW -> "Low confidence"
        HintConfidence.MEDIUM -> "Medium confidence"
        HintConfidence.HIGH -> "High confidence"
    }
}

@StringRes
internal fun hintTitleRes(h: SourceHint): Int = when (h) {
    SourceHint.NONE -> R.string.sp_hint_source_none
    SourceHint.POTASSIUM -> R.string.sp_hint_source_potassium
    SourceHint.URANIUM -> R.string.sp_hint_source_uranium
    SourceHint.THORIUM -> R.string.sp_hint_source_thorium
    SourceHint.URANIUM_THORIUM -> R.string.sp_hint_source_uranium_thorium
    SourceHint.CESIUM_137 -> R.string.sp_hint_source_cesium
}

@StringRes
internal fun confidenceRes(c: HintConfidence): Int = when (c) {
    HintConfidence.INSUFFICIENT -> R.string.sp_confidence_insufficient
    HintConfidence.LOW -> R.string.sp_confidence_low
    HintConfidence.MEDIUM -> R.string.sp_confidence_medium
    HintConfidence.HIGH -> R.string.sp_confidence_high
}
