package app.fieldtick.spectrum

import app.fieldtick.signal.spectrum.HintConfidence
import app.fieldtick.signal.spectrum.SourceHint
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToLong

/** Display formatting (Locale-independent digits; the app UI is English for now). */
internal object Fmt {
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

    fun rate(cps: Double): String = when {
        cps >= 10_000 -> String.format(Locale.ROOT, "%,.0f", cps)
        cps >= 100 -> String.format(Locale.ROOT, "%,.0f", cps)
        cps >= 10 -> String.format(Locale.ROOT, "%.1f", cps)
        else -> String.format(Locale.ROOT, "%.2f", cps)
    }

    fun percent(f: Double): String = String.format(Locale.ROOT, "%.0f", f * 100)

    fun date(wallMs: Long, zone: TimeZone = TimeZone.getDefault()): String =
        SimpleDateFormat("d MMM yyyy, HH:mm", Locale.ENGLISH).apply { timeZone = zone }.format(Date(wallMs))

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
