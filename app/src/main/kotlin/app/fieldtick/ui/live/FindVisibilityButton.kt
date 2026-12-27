package app.fieldtick.ui.live

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.SnackbarDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.fieldtick.app
import app.fieldtick.data.db.FindVisibility
import app.fieldtick.data.db.visibility
import app.fieldtick.sessions.R as SessionsR
import app.fieldtick.sessions.ui.common.visibilityIcon
import app.fieldtick.sessions.ui.common.visibilityLabel
import app.fieldtick.ui.records.RecordsServices
import kotlinx.coroutines.launch

/**
 * Quick change of who can see the find that was just marked (Private / Group / Public), shown in the "Find saved"
 * snackbar. Writes through the Records store, so a change from Group to Private also withdraws the find from the group.
 * [onMenuOpenChange] lets the snackbar stay up while the menu is open; the write runs in the app scope, so a choice is
 * applied even when the snackbar goes away right after it.
 */
@Composable
internal fun FindVisibilityButton(findId: Long, onMenuOpenChange: (Boolean) -> Unit = {}) {
    val context = LocalContext.current
    val finds = context.app.graph.data.finds
    val current by remember(findId) { finds.observeFind(findId) }.collectAsState(initial = null)
    val level = current?.find?.visibility ?: return
    val appScope = context.app.graph.appScope
    var open by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(open) { onMenuOpenChange(open) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { onMenuOpenChange(false) } }
    Box {
        IconButton(
            onClick = { open = true },
            colors = IconButtonDefaults.iconButtonColors(contentColor = SnackbarDefaults.actionColor),
        ) { Icon(visibilityIcon(level), stringResource(SessionsR.string.st_vis_title) + ": " + visibilityLabel(level)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (v in FindVisibility.entries) {
                DropdownMenuItem(
                    text = { Text(visibilityLabel(v)) },
                    leadingIcon = { Icon(visibilityIcon(v), null) },
                    onClick = {
                        open = false
                        // Not the composition's scope: it is cancelled when the snackbar leaves, which lost the choice.
                        appScope.launch { RecordsServices.get(context).store.setFindVisibility(listOf(findId), v) }
                    },
                )
            }
        }
    }
}
