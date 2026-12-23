package app.fieldtick.live

import android.content.Context
import android.provider.Settings
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.LevelColors
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DisplayConfig

/**
 * Sizing and contrast tokens for the Live screen's outdoor modes. Glove mode enlarges every
 * touch target to ≥ 64 dp; sunlight mode swaps to a pure black/white high-contrast scheme with
 * bigger type and heavier strokes.
 */
@Immutable
data class LiveTokens(
    val sunlight: Boolean,
    val glove: Boolean,
    val reduceMotion: Boolean,
    /** Minimum touch target for field actions. */
    val touch: Dp,
    val iconSize: Dp,
    val gap: Dp,
    val pad: Dp,
    /** Card / outline stroke width (sunlight draws visible outlines instead of tints). */
    val outline: Dp,
    val chartStroke: Dp,
) {
    companion object {
        fun of(display: DisplayConfig, reduceMotion: Boolean) = LiveTokens(
            sunlight = display.sunlightMode,
            glove = display.gloveMode,
            reduceMotion = reduceMotion,
            touch = if (display.gloveMode) 64.dp else 48.dp,
            iconSize = if (display.gloveMode) 30.dp else 24.dp,
            gap = if (display.gloveMode) 16.dp else 12.dp,
            pad = if (display.gloveMode) 20.dp else 16.dp,
            outline = if (display.sunlightMode) 2.dp else 0.dp,
            chartStroke = if (display.sunlightMode) 3.5.dp else 2.5.dp,
        )
    }
}

val LocalLiveTokens = staticCompositionLocalOf { LiveTokens.of(DisplayConfig(), reduceMotion = false) }

/** Wraps the Live screen: provides tokens and, in sunlight mode, a high-contrast scheme and larger type. */
@Composable
internal fun LiveTheme(display: DisplayConfig, reduceMotion: Boolean, content: @Composable () -> Unit) {
    val tokens = LiveTokens.of(display, reduceMotion)
    // Glove mode also widens the hit area of every pointer target (Compose extends touch bounds
    // to ViewConfiguration.minimumTouchTargetSize), so even fixed-size components take a 64 dp hit.
    val baseConfig = LocalViewConfiguration.current
    val viewConfig = remember(baseConfig, display.gloveMode) {
        if (!display.gloveMode) baseConfig
        else object : ViewConfiguration by baseConfig {
            override val minimumTouchTargetSize: DpSize = DpSize(tokens.touch, tokens.touch)
        }
    }
    if (!display.sunlightMode) {
        CompositionLocalProvider(LocalLiveTokens provides tokens, LocalViewConfiguration provides viewConfig, content = content)
        return
    }
    val density = LocalDensity.current
    MaterialTheme(
        colorScheme = sunlightScheme(MaterialTheme.colorScheme, dark = false),
        typography = MaterialTheme.typography,
        shapes = MaterialTheme.shapes,
    ) {
        CompositionLocalProvider(
            app.fieldtick.designsystem.LocalSunlightMode provides true,
            LocalLiveTokens provides tokens,
            LocalViewConfiguration provides viewConfig,
            LocalDensity provides Density(density.density, density.fontScale * 1.12f),
            content = content,
        )
    }
}

/**
 * The sunlight scheme is shared app-wide (`:core:designsystem`): always light, paper white and
 * black ink. [base] and [dark] are ignored; kept for source compatibility.
 */
@Suppress("UNUSED_PARAMETER")
internal fun sunlightScheme(base: ColorScheme, dark: Boolean): ColorScheme = app.fieldtick.designsystem.sunlightColorScheme()

/** Level colours adapted to the current surface, with a readable content colour. */
@Immutable
data class LevelPalette(
    /** Saturated level colour (lines, loud containers). */
    val strong: Color,
    /** Text/icon colour on [strong]. */
    val onStrong: Color,
    /** Quiet tinted container for calm states. */
    val soft: Color,
    /** Text colour on [soft] / on the plain surface, tuned for contrast. */
    val onSoft: Color,
)

@Composable
internal fun levelPalette(level: AlarmLevel): LevelPalette {
    val scheme = MaterialTheme.colorScheme
    val sunlight = LocalLiveTokens.current.sunlight
    val dark = scheme.surface.luminance() < 0.5f
    val base = LevelColors.of(level)
    // In light mode, use a brighter, more yellowish amber for solid NOTICE fills (hero/banner)
    // so dark ink sits on clear amber instead of muddy brown; soft tiles and charts keep LevelColors.notice.
    val fill = if (level == AlarmLevel.NOTICE && !dark) Color(0xFFF2B01E) else base
    return levelPalette(fill, scheme.surface, sunlight, accentBase = base)
}

internal fun levelPalette(
    strong: Color,
    surface: Color,
    sunlight: Boolean,
    accentBase: Color = strong,
): LevelPalette {
    val dark = surface.luminance() < 0.5f
    val onStrong = bestContent(strong)
    val onSoft = when {
        sunlight -> if (dark) lerp(accentBase, Color.White, 0.35f) else lerp(accentBase, Color.Black, 0.35f)
        dark -> lerp(accentBase, Color.White, 0.5f)
        else -> lerp(accentBase, Color.Black, 0.2f)
    }
    val soft = if (sunlight) surface else accentBase.copy(alpha = if (dark) 0.24f else 0.20f).compositeOver(surface)
    return LevelPalette(strong, onStrong, soft, onSoft)
}

/** Black or white, whichever contrasts more with [bg] (WCAG relative luminance). */
internal fun bestContent(bg: Color): Color {
    val l = bg.luminance()
    val withWhite = 1.05f / (l + 0.05f)
    val withBlack = (l + 0.05f) / 0.05f
    return if (withBlack > withWhite) Color.Black else Color.White
}

/**
 * Reads the system animator duration scale; 0 means the user disabled animations. The
 * integration layer can feed this into [LiveUiState.reduceMotion].
 */
fun systemReducedMotion(context: Context): Boolean =
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
