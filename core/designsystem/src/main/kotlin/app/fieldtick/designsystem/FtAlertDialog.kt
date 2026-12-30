package app.fieldtick.designsystem

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.DialogProperties

/**
 * The app's dialog: Material 3 [AlertDialog] with the design-system pill buttons (confirm = filled, dismiss = outlined,
 * 48 dp / 56 dp in glove mode) and a body that scrolls when it does not fit (large font, small screen, landscape).
 * Slot based, so existing `AlertDialog(` calls move over by renaming; use the label overload for the common
 * "title, message, OK / Cancel" case. [text] may hold a text field or a list.
 *
 * @param icon optional leading icon above the title (a warning for destructive questions)
 */
@Composable
fun FtAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    properties: DialogProperties = DialogProperties(),
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        modifier = modifier,
        dismissButton = dismissButton,
        icon = icon,
        title = title,
        text = text?.let { body -> { Column(Modifier.verticalScroll(rememberScrollState())) { body() } } },
        properties = properties,
    )
}

/**
 * Title, message and one or two pill buttons. [destructive] paints the confirm button in the error colour (delete,
 * leave, discard). Leave [dismissLabel] null for an information dialog with a single "Close".
 */
@Composable
fun FtAlertDialog(
    onDismissRequest: () -> Unit,
    title: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    message: String? = null,
    dismissLabel: String? = null,
    onDismiss: () -> Unit = onDismissRequest,
    destructive: Boolean = false,
    confirmEnabled: Boolean = true,
    icon: (@Composable () -> Unit)? = null,
    properties: DialogProperties = DialogProperties(),
    content: (@Composable () -> Unit)? = null,
) {
    FtAlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        icon = icon,
        title = { Text(title) },
        text = if (message == null && content == null) null else ({
            Column {
                if (message != null) Text(message)
                content?.invoke()
            }
        }),
        confirmButton = { FtDialogConfirmButton(onClick = onConfirm, enabled = confirmEnabled, destructive = destructive) { Text(confirmLabel) } },
        dismissButton = dismissLabel?.let { label -> { FtDialogDismissButton(onClick = onDismiss) { Text(label) } } },
        properties = properties,
    )
}
