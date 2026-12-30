package app.fieldtick.settings.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import app.fieldtick.designsystem.FtAlertDialog
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.settings.R
import app.fieldtick.settings.SettingsActions
import app.fieldtick.settings.SettingsDestination
import app.fieldtick.settings.logic.RestoreDefaults

const val RESTORE_MENU_TAG = "restore_defaults_menu"
const val RESTORE_ITEM_TAG = "restore_defaults_item"

/**
 * The overflow menu of a settings page with "Restore defaults": a confirmation that names the page and says the other
 * settings stay, a destructive confirm, then [SettingsActions.onRestoreDefaults] (the host shows the Undo snackbar).
 *
 * @param detail extra sentence for the dialog (what the page's defaults are), optional
 */
@Composable
fun RestoreDefaultsMenu(page: SettingsDestination, actions: SettingsActions, detail: String? = null) {
    var menu by remember { mutableStateOf(false) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    IconButton(onClick = { menu = true }, modifier = androidx.compose.ui.Modifier.testTag(RESTORE_MENU_TAG)) {
        Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.action_more))
    }
    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.restore_defaults)) },
            leadingIcon = { Icon(Icons.Rounded.RestartAlt, contentDescription = null) },
            onClick = { menu = false; confirm = true },
            modifier = androidx.compose.ui.Modifier.testTag(RESTORE_ITEM_TAG),
        )
    }
    if (confirm) {
        val name = stringResource(RestoreDefaults.titleRes(page))
        val body = stringResource(R.string.restore_defaults_body)
        FtAlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.restore_defaults_title, name)) },
            text = { Text(if (detail.isNullOrBlank()) body else "$detail\n\n$body") },
            confirmButton = {
                FtDialogConfirmButton(onClick = { confirm = false; actions.onRestoreDefaults(page) }, destructive = true) {
                    Text(stringResource(R.string.restore_defaults_confirm))
                }
            },
            dismissButton = { FtDialogDismissButton(onClick = { confirm = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}
