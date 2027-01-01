package app.fieldtick.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/**
 * Pill buttons for places where a bare text action used to be (dialog buttons, inline "retry", "show more", "close").
 * The style guide has no text-only actions: every action is a filled, tonal or outlined pill, so it always looks
 * tappable and keeps a 48 dp (56 dp in glove mode) touch target.
 */

/** Secondary pill action inside a screen or card (the old inline text button). */
@Composable
fun FtTonalButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.shape,
    colors: ButtonColors = ButtonDefaults.filledTonalButtonColors(),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) {
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier.ftTouchTarget(),
        enabled = enabled,
        shape = shape,
        colors = colors,
        contentPadding = contentPadding,
        interactionSource = interactionSource,
        content = content,
    )
}

/** The primary action of a screen or card: a filled pill with the 48 dp (56 dp in glove mode) touch target. */
@Composable
fun FtPrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.shape,
    colors: ButtonColors = ButtonDefaults.buttonColors(),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = modifier.ftTouchTarget(),
        enabled = enabled,
        shape = shape,
        colors = colors,
        contentPadding = contentPadding,
        interactionSource = interactionSource,
        content = content,
    )
}

/** The secondary action next to a primary one: an outlined pill (sunlight mode outlines it in black). */
@Composable
fun FtSecondaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.shape,
    colors: ButtonColors = ButtonDefaults.outlinedButtonColors(),
    border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.ftTouchTarget(),
        enabled = enabled,
        shape = shape,
        colors = colors,
        border = border ?: ftSunlightBorder() ?: ButtonDefaults.outlinedButtonBorder(enabled),
        contentPadding = contentPadding,
        interactionSource = interactionSource,
        content = content,
    )
}

/** Primary pill of a dialog (`confirmButton`); [destructive] paints it in the error colour (delete, leave, discard). */
@Composable
fun FtDialogConfirmButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    FtPrimaryButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        colors = if (destructive) ButtonDefaults.buttonColors(containerColor = scheme.error, contentColor = scheme.onError) else ButtonDefaults.buttonColors(),
        content = content,
    )
}

/** Secondary (outlined) pill of a dialog (`dismissButton`: cancel, close, not now). */
@Composable
fun FtDialogDismissButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    FtSecondaryButton(onClick = onClick, modifier = modifier, enabled = enabled, content = content)
}

/**
 * Outlined destructive pill (leave group, dissolve, clear data, reset) shown inline, not in a dialog.
 * [border] overrides the default 1 dp error-coloured border (a reset that is only destructive while a condition
 * holds can pass a quieter border, e.g. `BorderStroke(1.dp, outlineVariant)`).
 */
@Composable
fun FtDestructiveButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    border: BorderStroke? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val error = MaterialTheme.colorScheme.error
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.ftTouchTarget(),
        enabled = enabled,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = error),
        border = border ?: BorderStroke(1.dp, error),
        content = content,
    )
}
