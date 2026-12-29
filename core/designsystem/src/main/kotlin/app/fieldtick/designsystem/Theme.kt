package app.fieldtick.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AppearanceMode
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.LevelPalette
import kotlinx.coroutines.delay

/**
 * Fixed, semantic radiation-level colours (never taken from the wallpaper), from the shared [LevelPalette]. The named values and
 * [of] are the LIGHT-surface variant (for non-composable code and tests); in composition use [levelColor] and [levelInk], which
 * follow the theme surface.
 */
object LevelColors {
    val calm = of(AlarmLevel.NONE)
    val notice = of(AlarmLevel.NOTICE)
    val warning = of(AlarmLevel.WARNING)
    val danger = of(AlarmLevel.DANGER)
    val lost = of(AlarmLevel.CONNECTION_LOST)

    fun of(level: AlarmLevel, dark: Boolean = false): Color =
        Color(LevelPalette.color(level, if (dark) LevelPalette.Variant.DARK else LevelPalette.Variant.LIGHT))

    /** Text or icon colour on a background filled with [of] ([level], [dark]). */
    fun ink(level: AlarmLevel, dark: Boolean = false): Color =
        Color(LevelPalette.ink(level, if (dark) LevelPalette.Variant.DARK else LevelPalette.Variant.LIGHT))
}

/** Level colour that keeps its contrast on the current theme surface (lighter shades on dark surfaces). */
@Composable
@ReadOnlyComposable
fun levelColor(level: AlarmLevel): Color = LevelColors.of(level, MaterialTheme.colorScheme.surface.luminance() < 0.5f)

/** Text or icon colour on a background filled with [levelColor]. */
@Composable
@ReadOnlyComposable
fun levelInk(level: AlarmLevel): Color = LevelColors.ink(level, MaterialTheme.colorScheme.surface.luminance() < 0.5f)

// ---------------------------------------------------------------------------------------------
// Composition locals every screen may read. [FieldTickTheme] provides glove and sunlight from the
// DisplayConfig; the app shell provides a ticking [LocalNowWallMs].
// ---------------------------------------------------------------------------------------------

/** Glove mode: larger touch targets (≥ 56 dp) and roomier rows. */
val LocalGloveMode: ProvidableCompositionLocal<Boolean> = staticCompositionLocalOf { false }

/** True while the high-contrast sunlight scheme is active (charts draw thicker lines, cards get outlines). */
val LocalSunlightMode: ProvidableCompositionLocal<Boolean> = staticCompositionLocalOf { false }

/**
 * "Now" (epoch ms) for relative times and staleness. Null = read the system clock when needed.
 * Deliberately non-static: the 1 Hz tick recomposes only the composables that read it.
 */
val LocalNowWallMs: ProvidableCompositionLocal<Long?> = compositionLocalOf { null }

/** Provides [LocalGloveMode] and raises the minimum interactive size to 56 dp when on. */
@Composable
fun ProvideGloveMode(glove: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalGloveMode provides glove,
        LocalMinimumInteractiveComponentSize provides if (glove) 56.dp else 48.dp,
        content = content,
    )
}

/**
 * Provides a [LocalNowWallMs] that ticks every [periodMs] (aligned to whole seconds). In inspection
 * mode (previews) the clock is not started.
 */
@Composable
fun ProvideTickingNow(periodMs: Long = 1_000, clock: () -> Long = System::currentTimeMillis, content: @Composable () -> Unit) {
    val inspection = LocalInspectionMode.current
    val now by produceState(initialValue = clock(), periodMs, inspection) {
        if (inspection) return@produceState
        while (true) {
            val t = clock()
            value = t
            delay((periodMs - t % periodMs).coerceIn(1, periodMs))
        }
    }
    CompositionLocalProvider(LocalNowWallMs provides now, content = content)
}

// ---------------------------------------------------------------------------------------------
// Colour schemes
// ---------------------------------------------------------------------------------------------

/**
 * Static FieldTick brand palettes (moss green): used when dynamic colour is off or unavailable,
 * and by previews/screenshot tests (dynamic colour depends on the wallpaper).
 */
object FieldTickPalettes {
    val light: ColorScheme = lightColorScheme(
        primary = Color(0xFF3B6939), onPrimary = Color.White,
        primaryContainer = Color(0xFFBCF0B4), onPrimaryContainer = Color(0xFF002204),
        secondary = Color(0xFF52634F), onSecondary = Color.White,
        secondaryContainer = Color(0xFFD5E8CF), onSecondaryContainer = Color(0xFF101F10),
        tertiary = Color(0xFF38656A), onTertiary = Color.White,
        tertiaryContainer = Color(0xFFBCEBF0), onTertiaryContainer = Color(0xFF002023),
        error = Color(0xFFBA1A1A), errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
        background = Color(0xFFF7FBF1), onBackground = Color(0xFF191D17),
        surface = Color(0xFFF7FBF1), onSurface = Color(0xFF191D17),
        surfaceVariant = Color(0xFFDEE5D8), onSurfaceVariant = Color(0xFF424940),
        outline = Color(0xFF72796F), outlineVariant = Color(0xFFC2C9BD),
        surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFF1F5EC),
        surfaceContainer = Color(0xFFEBEFE6), surfaceContainerHigh = Color(0xFFE6E9E0),
        surfaceContainerHighest = Color(0xFFE0E4DB),
        surfaceDim = Color(0xFFD7DBD2), surfaceBright = Color(0xFFF7FBF1),
        inverseSurface = Color(0xFF2D322B), inverseOnSurface = Color(0xFFEEF2E9), inversePrimary = Color(0xFFA1D39A),
    )

    val dark: ColorScheme = darkColorScheme(
        primary = Color(0xFFA1D39A), onPrimary = Color(0xFF0A390F),
        primaryContainer = Color(0xFF235024), onPrimaryContainer = Color(0xFFBCF0B4),
        secondary = Color(0xFFB9CCB4), onSecondary = Color(0xFF253423),
        secondaryContainer = Color(0xFF3A4B39), onSecondaryContainer = Color(0xFFD5E8CF),
        tertiary = Color(0xFFA0CFD4), onTertiary = Color(0xFF00363B),
        tertiaryContainer = Color(0xFF1F4D52), onTertiaryContainer = Color(0xFFBCEBF0),
        error = Color(0xFFFFB4AB), errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
        background = Color(0xFF10140F), onBackground = Color(0xFFE0E4DB),
        surface = Color(0xFF10140F), onSurface = Color(0xFFE0E4DB),
        surfaceVariant = Color(0xFF424940), onSurfaceVariant = Color(0xFFC2C9BD),
        outline = Color(0xFF8C9388), outlineVariant = Color(0xFF424940),
        surfaceContainerLowest = Color(0xFF0B0F0A), surfaceContainerLow = Color(0xFF191D17),
        surfaceContainer = Color(0xFF1D211B), surfaceContainerHigh = Color(0xFF272B25),
        surfaceContainerHighest = Color(0xFF323630),
        surfaceDim = Color(0xFF10140F), surfaceBright = Color(0xFF363A34),
        inverseSurface = Color(0xFFE0E4DB), inverseOnSurface = Color(0xFF2D322B), inversePrimary = Color(0xFF3B6939),
    )
}

/**
 * High-contrast scheme for direct sunlight: always light (paper white surfaces, black ink, black
 * outlines, no tonal tints) because a bright screen beats a dark one outdoors. Accents are dark and
 * saturated so filled buttons stay readable; level colours stay fixed and semantic.
 */
fun sunlightColorScheme(): ColorScheme {
    val ink = Color.Black
    val paper = Color.White
    val accent = Color(0xFF0B3D0E)
    return lightColorScheme(
        primary = accent, onPrimary = paper,
        primaryContainer = accent, onPrimaryContainer = paper,
        secondary = ink, onSecondary = paper,
        secondaryContainer = Color(0xFFE6E6E6), onSecondaryContainer = ink,
        tertiary = Color(0xFF00363B), onTertiary = paper,
        tertiaryContainer = Color(0xFFE6E6E6), onTertiaryContainer = ink,
        error = Color(0xFF8C0009), onError = paper,
        errorContainer = Color(0xFF8C0009), onErrorContainer = paper,
        background = paper, onBackground = ink,
        surface = paper, onSurface = ink,
        surfaceVariant = paper, onSurfaceVariant = ink,
        surfaceDim = paper, surfaceBright = paper,
        surfaceContainerLowest = paper, surfaceContainerLow = paper, surfaceContainer = paper,
        surfaceContainerHigh = paper, surfaceContainerHighest = Color(0xFFF2F2F2),
        outline = ink, outlineVariant = Color(0xFF333333),
        inverseSurface = ink, inverseOnSurface = paper, inversePrimary = Color(0xFFA1D39A),
        surfaceTint = paper,
    )
}

/**
 * Resolves the effective night mode. [systemDark] is the current system night mode (or a preview's
 * explicit override); LIGHT and DARK always win, while AUTO retains the system-following behaviour.
 * Sunlight mode is applied by [fieldTickColorScheme] and always selects its light high-contrast scheme.
 */
fun resolveDarkTheme(display: DisplayConfig, systemDark: Boolean): Boolean = when (display.appearance) {
    AppearanceMode.AUTO -> systemDark
    AppearanceMode.LIGHT -> false
    AppearanceMode.DARK -> true
}

/** The colour scheme FieldTick uses for [display] (sunlight > dynamic > brand). */
@Composable
fun fieldTickColorScheme(display: DisplayConfig, dark: Boolean): ColorScheme {
    val context = LocalContext.current
    val inspection = LocalInspectionMode.current
    return remember(display.sunlightMode, display.dynamicColor, dark, inspection) {
        when {
            display.sunlightMode -> sunlightColorScheme()
            // minSdk is 31, so dynamic colour is always available on device; previews use the brand palette.
            display.dynamicColor && !inspection -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            dark -> FieldTickPalettes.dark
            else -> FieldTickPalettes.light
        }
    }
}

/**
 * The app theme: Material 3 Expressive (expressive motion) with dynamic colour for the chrome,
 * a brand fallback, the sunlight high-contrast scheme, and the outdoor-mode composition locals
 * ([LocalGloveMode], [LocalSunlightMode]).
 *
 * @param display the user's display settings; default = dynamic colour, no outdoor modes.
 * @param darkTheme the system night mode, or an explicit preview override for AUTO. LIGHT and DARK
 * in [display.appearance] override it; sunlight mode is always light.
 * @param colorScheme explicit scheme override (screenshot tests).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun FieldTickTheme(
    display: DisplayConfig = DisplayConfig(),
    darkTheme: Boolean = isSystemInDarkTheme(),
    colorScheme: ColorScheme? = null,
    content: @Composable () -> Unit,
) {
    val dark = resolveDarkTheme(display, darkTheme)
    val scheme = colorScheme ?: fieldTickColorScheme(display, dark)
    MaterialExpressiveTheme(
        colorScheme = scheme,
        motionScheme = MotionScheme.expressive(),
    ) {
        CompositionLocalProvider(LocalSunlightMode provides display.sunlightMode) {
            ProvideGloveMode(display.gloveMode, content)
        }
    }
}
