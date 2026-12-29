package app.fieldtick.settings.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.ui.platform.LocalConfiguration
import app.fieldtick.designsystem.ftAgoText
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * "Now" used for relative times ("5 min ago"). The host may provide a ticking value; tests pin
 * it for reproducible screenshots.
 */
val LocalNowWallMs: ProvidableCompositionLocal<Long?> = app.fieldtick.designsystem.LocalNowWallMs

@Composable
@ReadOnlyComposable
internal fun currentLocale(): Locale = LocalConfiguration.current.locales[0] ?: Locale.ROOT

@Composable
internal fun nowWallMs(): Long = LocalNowWallMs.current ?: System.currentTimeMillis()

/** "just now", "5 min ago", "3 h ago", "2 days ago": the shared [ftAgoText] rule (days after 24 h), used inside a sentence ("Last backup %1$s"). */
@Composable
internal fun relativeTime(wallMs: Long): String = ftAgoText(wallMs, nowWallMs())

/** Medium date + short time in the current locale. */
@Composable
internal fun dateTime(wallMs: Long): String {
    val locale = currentLocale()
    return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(wallMs))
}

/** Time of day with seconds for log lines. */
internal fun logTime(wallMs: Long, locale: Locale): String =
    java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss.SSS", locale)
        .format(java.time.Instant.ofEpochMilli(wallMs).atZone(java.time.ZoneId.systemDefault()))
