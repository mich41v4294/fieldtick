package app.fieldtick.designsystem

import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.fieldtick.model.AlarmLevel

/** The 4/8 spacing scale. Use these instead of ad-hoc dp values. */
object FtSpacing {
    val xs: Dp = 4.dp
    val s: Dp = 8.dp
    val m: Dp = 12.dp
    val l: Dp = 16.dp
    val xl: Dp = 24.dp
    val xxl: Dp = 32.dp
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
        container = if (sunlight) scheme.surface else accent.copy(alpha = if (scheme.surface.luminance() < 0.5f) 0.12f else 0.16f).compositeOver(scheme.surfaceContainerHigh),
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
fun ftMinTouchTarget(): Dp = if (LocalGloveMode.current) 56.dp else 48.dp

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
