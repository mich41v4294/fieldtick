package app.fieldtick.ui.live

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.fieldtick.R

/** Confirmation shown after a find is saved, with explicit Open and Undo actions. */
@Composable
fun FindSavedDialog(
    message: String,
    onOpen: () -> Unit,
    onUndo: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(message) },
        confirmButton = {
            TextButton(onClick = onOpen) { Text(stringResource(R.string.ft_action_open)) }
        },
        dismissButton = {
            TextButton(onClick = onUndo) { Text(stringResource(R.string.ft_action_undo)) }
        },
    )
}
