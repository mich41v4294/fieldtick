package app.fieldtick.wear.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.MotionScheme
import androidx.wear.compose.material3.dynamicColorScheme
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState
import app.fieldtick.wear.R
import app.fieldtick.wear.WatchNotifications

/** Fixed, high-contrast level colours (PLAN §15.1: dynamic colour for chrome, fixed level colours). */
fun levelColor(level: AlarmLevel): Color = Color(WatchNotifications.levelArgb(level))

/** Readable text colour on top of a level-coloured background. */
fun onLevelColor(level: AlarmLevel): Color = when (level) {
    AlarmLevel.DANGER -> Color.White
    else -> Color.Black
}

@Composable
fun levelName(level: AlarmLevel): String = stringResource(
    when (level) {
        AlarmLevel.NONE -> R.string.level_none
        AlarmLevel.NOTICE -> R.string.level_notice
        AlarmLevel.WARNING -> R.string.level_warning
        AlarmLevel.DANGER -> R.string.level_danger
        AlarmLevel.CONNECTION_LOST -> R.string.level_connection_lost
    },
)

@Composable
fun linkName(link: LinkState): String = stringResource(
    when (link) {
        LinkState.DISCONNECTED -> R.string.link_disconnected
        LinkState.SCANNING -> R.string.link_scanning
        LinkState.CONNECTING -> R.string.link_connecting
        LinkState.CONNECTED -> R.string.link_connected
        LinkState.RECONNECTING -> R.string.link_reconnecting
        LinkState.NO_DATA -> R.string.link_no_data
    },
)

/** Ambient (always-on) state for the LIVE page. */
@Immutable
data class AmbientUi(
    val ambient: Boolean = false,
    val burnInProtection: Boolean = false,
    val lowBit: Boolean = false,
    /** Bumped by onUpdateAmbient (~once a minute): the only time ambient content refreshes. */
    val tick: Long = 0,
)

val LocalAmbient = staticCompositionLocalOf { AmbientUi() }

@Composable
fun FieldTickTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    // Dynamic colour for the chrome, but always a pure black (AMOLED) background.
    val scheme = remember(context) {
        (runCatching { dynamicColorScheme(context) }.getOrNull() ?: ColorScheme()).copy(background = Color.Black)
    }
    MaterialTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive(), content = content)
}
