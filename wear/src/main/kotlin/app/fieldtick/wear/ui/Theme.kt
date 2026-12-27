package app.fieldtick.wear.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.MotionScheme
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState
import app.fieldtick.wear.R
import app.fieldtick.wear.WatchNotifications

/** Fixed, high-contrast level colours (PLAN §15.1: dynamic colour for chrome, fixed level colours). */
fun levelColor(level: AlarmLevel): Color = Color(WatchNotifications.levelArgb(level))

/** Readable text colour on top of a level-coloured background. */
fun onLevelColor(level: AlarmLevel): Color {
    val backgroundLuminance = levelColor(level).luminance()
    val blackContrast = (backgroundLuminance + 0.05f) / 0.05f
    val whiteContrast = 1.05f / (backgroundLuminance + 0.05f)
    return if (blackContrast >= whiteContrast) Color.Black else Color.White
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

private val BURN_IN_X = intArrayOf(0, 3, -2, 4, -4, 1, -3, 2)
private val BURN_IN_Y = intArrayOf(0, -3, 2, 1, -4, 4, -1, -2)

/** Burn-in protection: a few dp of x/y shift per ambient update (0, 0 when not needed). Shared by LIVE and the clock. */
fun burnInShift(amb: AmbientUi): Pair<Int, Int> =
    if (amb.ambient && amb.burnInProtection) {
        BURN_IN_X[(amb.tick % BURN_IN_X.size).toInt()] to BURN_IN_Y[(amb.tick % BURN_IN_Y.size).toInt()]
    } else {
        0 to 0
    }

/**
 * FieldTick's brand moss-green palette on pure black (the phone app's dark scheme, mapped to Wear M3 roles).
 * Dynamic colour is deliberately not used: the system tint (purple on many watches) made the Actions page look
 * like another app. Shared by the Compose screens ([brandColorScheme]) and the tile (WatchPalette in the tile).
 */
object WatchPalette {
    const val PRIMARY = 0xFFA1D39A.toInt()
    const val PRIMARY_DIM = 0xFF86B780.toInt()
    const val ON_PRIMARY = 0xFF0A390F.toInt()
    const val PRIMARY_CONTAINER = 0xFF235024.toInt()
    const val ON_PRIMARY_CONTAINER = 0xFFBCF0B4.toInt()
    const val SECONDARY = 0xFFB9CCB4.toInt()
    const val SECONDARY_DIM = 0xFF9FB19A.toInt()
    const val ON_SECONDARY = 0xFF253423.toInt()
    const val SECONDARY_CONTAINER = 0xFF3A4B39.toInt()
    const val ON_SECONDARY_CONTAINER = 0xFFD5E8CF.toInt()
    const val TERTIARY = 0xFFA0CFD4.toInt()
    const val TERTIARY_DIM = 0xFF86B3B8.toInt()
    const val ON_TERTIARY = 0xFF00363B.toInt()
    const val TERTIARY_CONTAINER = 0xFF1F4D52.toInt()
    const val ON_TERTIARY_CONTAINER = 0xFFBCEBF0.toInt()
    const val SURFACE_LOW = 0xFF121611.toInt()
    const val SURFACE = 0xFF1D211B.toInt()
    const val SURFACE_HIGH = 0xFF272B25.toInt()
    const val ON_SURFACE = 0xFFE0E4DB.toInt()
    const val ON_SURFACE_VARIANT = 0xFFC2C9BD.toInt()
    const val OUTLINE = 0xFF8C9388.toInt()
    const val OUTLINE_VARIANT = 0xFF424940.toInt()
    const val ERROR = 0xFFFFB4AB.toInt()
    const val ERROR_DIM = 0xFFE59A92.toInt()
    const val ON_ERROR = 0xFF690005.toInt()
    const val ERROR_CONTAINER = 0xFF93000A.toInt()
    const val ON_ERROR_CONTAINER = 0xFFFFDAD6.toInt()
}

fun brandColorScheme(): ColorScheme = ColorScheme(
    primary = Color(WatchPalette.PRIMARY), primaryDim = Color(WatchPalette.PRIMARY_DIM),
    onPrimary = Color(WatchPalette.ON_PRIMARY),
    primaryContainer = Color(WatchPalette.PRIMARY_CONTAINER), onPrimaryContainer = Color(WatchPalette.ON_PRIMARY_CONTAINER),
    secondary = Color(WatchPalette.SECONDARY), secondaryDim = Color(WatchPalette.SECONDARY_DIM),
    onSecondary = Color(WatchPalette.ON_SECONDARY),
    secondaryContainer = Color(WatchPalette.SECONDARY_CONTAINER), onSecondaryContainer = Color(WatchPalette.ON_SECONDARY_CONTAINER),
    tertiary = Color(WatchPalette.TERTIARY), tertiaryDim = Color(WatchPalette.TERTIARY_DIM),
    onTertiary = Color(WatchPalette.ON_TERTIARY),
    tertiaryContainer = Color(WatchPalette.TERTIARY_CONTAINER), onTertiaryContainer = Color(WatchPalette.ON_TERTIARY_CONTAINER),
    surfaceContainerLow = Color(WatchPalette.SURFACE_LOW), surfaceContainer = Color(WatchPalette.SURFACE),
    surfaceContainerHigh = Color(WatchPalette.SURFACE_HIGH),
    onSurface = Color(WatchPalette.ON_SURFACE), onSurfaceVariant = Color(WatchPalette.ON_SURFACE_VARIANT),
    outline = Color(WatchPalette.OUTLINE), outlineVariant = Color(WatchPalette.OUTLINE_VARIANT),
    background = Color.Black, onBackground = Color(WatchPalette.ON_SURFACE),
    error = Color(WatchPalette.ERROR), errorDim = Color(WatchPalette.ERROR_DIM), onError = Color(WatchPalette.ON_ERROR),
    errorContainer = Color(WatchPalette.ERROR_CONTAINER), onErrorContainer = Color(WatchPalette.ON_ERROR_CONTAINER),
)

@Composable
fun FieldTickTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = remember { brandColorScheme() }, motionScheme = MotionScheme.expressive(), content = content)
}

/**
 * Content padding for the lists that sit inside the horizontal pager: the scaffold's own padding plus room
 * for the page-indicator dots at the bottom of the bezel, so the last row never ends up under them.
 */
fun PaddingValues.withPageIndicatorRoom(): PaddingValues = PaddingValues(
    start = calculateStartPadding(LayoutDirection.Ltr),
    top = calculateTopPadding(),
    end = calculateEndPadding(LayoutDirection.Ltr),
    bottom = calculateBottomPadding() + 16.dp,
)
