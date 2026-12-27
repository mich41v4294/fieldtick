package app.fieldtick.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

/** [capFontScale] without the composition: the scale a label uses once capped at [max]. */
fun cappedFontScale(fontScale: Float, max: Float): Float = minOf(fontScale, max)

/**
 * Stops text growing past [max] times the normal size inside [content]. For labels in fixed-width bars, rails and tab
 * rows (a mid-word break or a clipped label is worse than a slightly smaller one). The text itself stays complete for
 * TalkBack; never use it for body text.
 */
@Composable
fun FtCapFontScale(max: Float, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, cappedFontScale(density.fontScale, max))) {
        content()
    }
}
