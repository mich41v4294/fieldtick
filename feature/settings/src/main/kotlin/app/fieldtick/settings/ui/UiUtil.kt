package app.fieldtick.settings.ui

import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import app.fieldtick.settings.R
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

/**
 * "5 minutes ago", "yesterday" … in the current locale, lower-case: it is always used inside a sentence
 * ("Last backup %1$s"), and Czech/Slovak ICU capitalise it ("Před 3 h").
 */
@Composable
internal fun relativeTime(wallMs: Long): String {
    val now = nowWallMs()
    if (kotlin.math.abs(now - wallMs) < DateUtils.MINUTE_IN_MILLIS) return stringResource(R.string.time_just_now)
    val locale = currentLocale()
    return DateUtils.getRelativeTimeSpanString(wallMs, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE)
        // No-break spaces: "11 hr. ago" is one unit, it used to leave "ago" alone on the next line.
        .toString().replaceFirstChar { it.lowercase(locale) }.replace(' ', '\u00A0')
}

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
