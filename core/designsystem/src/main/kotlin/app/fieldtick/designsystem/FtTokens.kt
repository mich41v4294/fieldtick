package app.fieldtick.designsystem

import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.fieldtick.model.AlarmLevel

/** The 4/8 spacing scale. Use these instead of ad-hoc dp values. */
object FtSpacing {
    /** Hairline gaps (icon to label inside a chip); `xs + xxs` = 6 dp. */
    val xxs: Dp = 2.dp
    val xs: Dp = 4.dp
    val s: Dp = 8.dp
    val m: Dp = 12.dp
    val l: Dp = 16.dp
    val xl: Dp = 24.dp
    val xxl: Dp = 32.dp
}

/** Fixed component dimensions shared by the design system (icons, touch targets, avatars). */
object FtSize {
    /** Default icon. */
    val icon: Dp = 24.dp
    /** Large icon (empty-state illustration). */
    val iconLarge: Dp = 48.dp
    /** Icon next to body text (banner, button). */
    val iconSmall: Dp = 20.dp
    /** Icon inside a compact chip. */
    val iconXs: Dp = 18.dp
    /** Minimum touch target; glove mode raises it to [touchGlove] (see [ftMinTouchTarget]). */
    val touch: Dp = 48.dp
    val touchGlove: Dp = 56.dp
    /** Visual size of a compact icon button that sits inside a [touch] sized hit area. */
    val compactButton: Dp = 40.dp
    val avatar: Dp = 40.dp
    /** Minimum height of a read-only chip or tag. */
    val chip: Dp = 32.dp
    /** Illustration disc of an empty state. */
    val illustration: Dp = 112.dp
    val loading: Dp = 48.dp
    val loadingContained: Dp = 56.dp
    /** Drag handle of a bottom sheet (modal or over the map): bar width, bar height and the tappable strip around it. */
    val sheetHandleWidth: Dp = 36.dp
    val sheetHandleHeight: Dp = 4.dp
    /** Outline of a picture tile or preset card: resting and selected. */
    val outline: Dp = 1.dp
    val outlineSelected: Dp = 2.dp
    /** Smallest preview picture of a [FtThumbTile] (the tile adds its label), and in glove mode. */
    val thumbPreview: Dp = 68.dp
    val thumbPreviewGlove: Dp = 84.dp
    /** Preview picture of a wide (full-width row) [FtThumbTile]. */
    val thumbPreviewWide: Dp = 64.dp
}

/**
 * Elevation steps. The app prefers tonal surfaces; a shadow is for things that float over the map or content.
 * [chip] a small pill over the map, [floating] a card or list floating over the map, [sheet] a non-modal bottom sheet.
 * [tonal] is the tonal elevation of a sheet or floating card, and [raised] is the 3 dp raised-card step.
 */
object FtElevation {
    val tonal: Dp = 2.dp
    val chip: Dp = 2.dp
    val raised: Dp = 3.dp
    val floating: Dp = 6.dp
    val sheet: Dp = 8.dp
}

/** Named alpha steps; use these instead of literals. Material state layers are [disabledContainer] / [disabled]. */
object FtAlpha {
    /** Container of a disabled control. */
    const val disabledContainer = 0.12f
    /** Content of a disabled control (decorative only: below 4.5:1, never for information). */
    const val disabled = 0.38f
    /** Tone tint over a dark surface. */
    const val tintDark = 0.12f
    /** Tone tint over a light surface. */
    const val tintLight = 0.16f
    /** De-emphasised content. */
    const val subtle = 0.6f
    const val medium = 0.7f
    const val strong = 0.85f
}

/** Semantic tones for status chips, banners and tiles. Radiation levels use [LevelColors] instead. */
enum class FtTone { Neutral, Ok, Warn, Error, Offline, Syncing }

/** Colours for one [FtTone] on the current scheme (text always uses a high-contrast content colour). */
data class FtToneColors(val container: Color, val content: Color, val accent: Color)

/**
 * Tone colours: the container is a light tint of the accent over the surface, the text stays
 * onSurface (never coloured text on a tint), the accent is for icons and swatches only.
 * Sunlight mode removes the tint and relies on a black outline (see [ftSunlightBorder]).
 */
@Composable
@ReadOnlyComposable
fun ftToneColors(tone: FtTone): FtToneColors {
    val scheme = MaterialTheme.colorScheme
    val sunlight = LocalSunlightMode.current
    fun tint(accent: Color): FtToneColors = FtToneColors(
        container = if (sunlight) scheme.surface else accent.copy(alpha = if (scheme.surface.luminance() < 0.5f) FtAlpha.tintDark else FtAlpha.tintLight).compositeOver(scheme.surfaceContainerHigh),
        content = scheme.onSurface,
        accent = accent,
    )
    return when (tone) {
        FtTone.Neutral -> FtToneColors(
            if (sunlight) scheme.surface else scheme.surfaceContainerHighest, scheme.onSurface, scheme.onSurfaceVariant,
        )
        FtTone.Ok -> tint(levelColor(AlarmLevel.NONE))
        FtTone.Warn -> tint(levelColor(AlarmLevel.NOTICE))
        FtTone.Error -> if (sunlight) tint(scheme.error) else FtToneColors(scheme.errorContainer, scheme.onErrorContainer, scheme.error)
        FtTone.Offline -> FtToneColors(
            if (sunlight) scheme.surface else scheme.surfaceContainerHighest, scheme.onSurfaceVariant, scheme.outline,
        )
        FtTone.Syncing -> FtToneColors(
            if (sunlight) scheme.surface else scheme.secondaryContainer, scheme.onSecondaryContainer, scheme.primary,
        )
    }
}

/** A black outline in sunlight mode (tonal containers all turn white there), none otherwise. */
@Composable
@ReadOnlyComposable
fun ftSunlightBorder(width: Dp = 2.dp): BorderStroke? =
    if (LocalSunlightMode.current) BorderStroke(width, MaterialTheme.colorScheme.outline) else null

/** The effective minimum touch target: 48 dp, or 56 dp in glove mode. */
@Composable
@ReadOnlyComposable
fun ftMinTouchTarget(): Dp = if (LocalGloveMode.current) FtSize.touchGlove else FtSize.touch

/**
 * Guarantees a touch target of [ftMinTouchTarget] (48 dp, 56 dp in glove mode) in height, and in width when
 * [width] is true. Use it on custom clickable boxes instead of a literal `height(48.dp)`.
 */
fun Modifier.ftTouchTarget(width: Boolean = false): Modifier = composed {
    val min = ftMinTouchTarget()
    if (width) defaultMinSize(minWidth = min, minHeight = min) else defaultMinSize(minHeight = min)
}

/** Text colour for content drawn on [background]: near-black on light colours, white on dark ones. */
fun ftInkOn(background: Color): Color = if (background.luminance() > 0.5f) FtInk else Color.White

/** The near-black used by [ftInkOn]. */
val FtInk: Color = Color(0xFF1B1B1B)

/** Monospace style for codes the user reads out or types (invite codes, serial numbers, diagnostics). */
@Composable
@ReadOnlyComposable
fun ftCodeStyle(): TextStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace)

/**
 * True when the user turned system animations off (Developer options or Accessibility "Remove
 * animations"). Decorative infinite animations (loading morphs, wavy progress) should freeze.
 */
@Composable
fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }
}
