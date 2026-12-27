package app.fieldtick.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp

/**
 * Buttons that sit on a coloured container (an outing card on `primaryContainer`, a banner on `errorContainer`).
 *
 * The stock [OutlinedButton] border is the scheme's `outline`, which is tuned for `surface` and all but disappears on
 * a container of the same hue in dark mode. These helpers derive border and label from the container's own "on"
 * colour instead, so they keep at least [MIN_BORDER_RATIO] (3:1, a non-text component) for the border and
 * [MIN_LABEL_RATIO] (4.5:1) for the label, and fall back to the container's "on" colour when a destructive accent
 * would be too weak. `FtButtonDefaultsContrastTest` checks every container of both palettes.
 */
object FtButtonDefaults {
    const val MIN_BORDER_RATIO = 3.0
    const val MIN_LABEL_RATIO = 4.5

    /** WCAG contrast ratio of two opaque colours. */
    fun contrastRatio(a: Color, b: Color): Double {
        val l1 = a.luminance().toDouble(); val l2 = b.luminance().toDouble()
        return (maxOf(l1, l2) + 0.05) / (minOf(l1, l2) + 0.05)
    }

    /** The first of [candidates] that reaches [minRatio] on [container], else [fallback] (the container's "on" colour). */
    fun accessibleOn(container: Color, candidates: List<Color>, fallback: Color, minRatio: Double = MIN_LABEL_RATIO): Color =
        candidates.firstOrNull { contrastRatio(container, it) >= minRatio } ?: fallback

    /** Border and label colour of a secondary button on [container]; [destructive] tints it with the error colour when legible. */
    @Composable
    fun onContainerAccent(container: Color, onContainer: Color, destructive: Boolean = false): Color {
        if (!destructive) return onContainer
        val scheme = MaterialTheme.colorScheme
        return accessibleOn(container, listOf(scheme.error, scheme.onErrorContainer), onContainer)
    }

    @Composable
    fun onContainerOutlinedColors(accent: Color): ButtonColors =
        ButtonDefaults.outlinedButtonColors(contentColor = accent, disabledContentColor = accent.copy(alpha = 0.38f))

    fun onContainerBorder(accent: Color, enabled: Boolean = true): BorderStroke =
        BorderStroke(2.dp, if (enabled) accent else accent.copy(alpha = 0.38f))

    /** A filled primary button on a container: the container's "on" colour as fill, the container colour as label. */
    @Composable
    fun onContainerFilledColors(container: Color, onContainer: Color): ButtonColors =
        ButtonDefaults.buttonColors(
            containerColor = onContainer, contentColor = container,
            disabledContainerColor = onContainer.copy(alpha = 0.12f), disabledContentColor = onContainer.copy(alpha = 0.38f),
        )
}

/** Secondary (outlined) button for use on a coloured container; see [FtButtonDefaults]. */
@Composable
fun FtOnContainerOutlinedButton(
    onClick: () -> Unit,
    container: Color,
    onContainer: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val accent = FtButtonDefaults.onContainerAccent(container, onContainer, destructive)
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minHeight = ftMinTouchTarget()),
        enabled = enabled,
        colors = FtButtonDefaults.onContainerOutlinedColors(accent),
        border = FtButtonDefaults.onContainerBorder(accent, enabled),
        content = content,
    )
}

/** Primary (filled) button for use on a coloured container; see [FtButtonDefaults]. */
@Composable
fun FtOnContainerButton(
    onClick: () -> Unit,
    container: Color,
    onContainer: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minHeight = ftMinTouchTarget()),
        enabled = enabled,
        colors = FtButtonDefaults.onContainerFilledColors(container, onContainer),
        content = content,
    )
}
