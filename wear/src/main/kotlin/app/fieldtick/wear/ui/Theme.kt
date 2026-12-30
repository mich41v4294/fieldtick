package app.fieldtick.wear.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.MotionScheme
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.BrandDarkPalette
import app.fieldtick.model.LevelPalette
import app.fieldtick.model.LinkState
import app.fieldtick.wear.R

/** Fixed level colours on the black watch surface (shared [LevelPalette], PLAN §15.1: dynamic colour for chrome, fixed level colours). */
fun levelColor(level: AlarmLevel): Color = Color(WatchPalette.level(level))

/** Readable text colour on top of a level-coloured background. */
fun onLevelColor(level: AlarmLevel): Color = Color(WatchPalette.ink(level))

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
 * FieldTick's brand moss-green palette on pure black (the phone app's dark scheme, mapped to Wear M3 roles). The roles the
 * phone shares come from [BrandDarkPalette] (a phone test keeps both in step); the "dim" accents and the darker low surface
 * exist only here. Level colours come from [LevelPalette] (on black), never typed again. Dynamic colour is deliberately not
 * used: the system tint (purple on many watches) made the Actions page look like another app. Shared by the Compose screens
 * ([brandColorScheme]), the tile, the complications and the watch notifications; the watch faces carry the same level
 * colours in `watchface.xml` (a test compares them).
 */
object WatchPalette {
    const val PRIMARY = BrandDarkPalette.PRIMARY
    const val PRIMARY_DIM = 0xFF86B780.toInt()
    const val ON_PRIMARY = BrandDarkPalette.ON_PRIMARY
    const val PRIMARY_CONTAINER = BrandDarkPalette.PRIMARY_CONTAINER
    const val ON_PRIMARY_CONTAINER = BrandDarkPalette.ON_PRIMARY_CONTAINER
    const val SECONDARY = BrandDarkPalette.SECONDARY
    const val SECONDARY_DIM = 0xFF9FB19A.toInt()
    const val ON_SECONDARY = BrandDarkPalette.ON_SECONDARY
    const val SECONDARY_CONTAINER = BrandDarkPalette.SECONDARY_CONTAINER
    const val ON_SECONDARY_CONTAINER = BrandDarkPalette.ON_SECONDARY_CONTAINER
    const val TERTIARY = BrandDarkPalette.TERTIARY
    const val TERTIARY_DIM = 0xFF86B3B8.toInt()
    const val ON_TERTIARY = BrandDarkPalette.ON_TERTIARY
    const val TERTIARY_CONTAINER = BrandDarkPalette.TERTIARY_CONTAINER
    const val ON_TERTIARY_CONTAINER = BrandDarkPalette.ON_TERTIARY_CONTAINER
    const val SURFACE_LOW = 0xFF121611.toInt()
    const val SURFACE = BrandDarkPalette.SURFACE_CONTAINER
    const val SURFACE_HIGH = BrandDarkPalette.SURFACE_CONTAINER_HIGH
    const val ON_SURFACE = BrandDarkPalette.ON_SURFACE
    const val ON_SURFACE_VARIANT = BrandDarkPalette.ON_SURFACE_VARIANT
    const val OUTLINE = BrandDarkPalette.OUTLINE
    const val OUTLINE_VARIANT = BrandDarkPalette.OUTLINE_VARIANT
    const val ERROR = BrandDarkPalette.ERROR
    const val ERROR_DIM = 0xFFE59A92.toInt()
    const val ON_ERROR = 0xFF690005.toInt()
    const val ERROR_CONTAINER = BrandDarkPalette.ERROR_CONTAINER
    const val ON_ERROR_CONTAINER = BrandDarkPalette.ON_ERROR_CONTAINER

    // Semantic neutrals and accents (no raw Color.Gray / LightGray anywhere else). Ambient (always-on) neutrals are plain grey
    // on purpose: low-bit and burn-in displays must not get tinted pixels.
    /** Text, ticks and icons drawn straight on the black surface (also the only text colour of the ambient mode). */
    const val ON_BLACK = 0xFFFFFFFF.toInt()

    /** Ambient secondary text (was `Color.LightGray`). */
    const val AMBIENT_SECONDARY = 0xFFCCCCCC.toInt()

    /** Ambient hairlines, the idle ring and "no value" text (was `Color.Gray`); 5.3:1 on black. */
    const val AMBIENT_DIM = 0xFF888888.toInt()

    /** Ambient gauge track (was `Color.DarkGray`). */
    const val AMBIENT_TRACK = 0xFF444444.toInt()

    /** A source or quantity with no live value (complication gauge, watch face); equals the watch faces' no-data grey. */
    const val NO_DATA = 0xFF8B9298.toInt()

    /** The rock-measurement accent (ring, progress): light blue, not a level colour. */
    const val ROCK = 0xFF7FD3FF.toInt()

    /** The recording dot: the DANGER red of [LevelPalette] on black, so "recording" and "danger" never differ by a shade. */
    val RECORDING: Int = level(AlarmLevel.DANGER)

    /** Level colour on the black watch surface. */
    fun level(level: AlarmLevel): Int = LevelPalette.color(level, LevelPalette.Variant.ON_BLACK)

    /** Text or icon colour on a background filled with [level]. */
    fun ink(level: AlarmLevel): Int = LevelPalette.ink(level, LevelPalette.Variant.ON_BLACK)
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
