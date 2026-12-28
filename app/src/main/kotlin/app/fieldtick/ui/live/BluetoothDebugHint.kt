package app.fieldtick.ui.live

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BluetoothSearching
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.designsystem.FtBanner
import app.fieldtick.designsystem.FtTone
import app.fieldtick.ui.diagnostics.BluetoothDebugDialog
import app.fieldtick.ui.diagnostics.BluetoothDebugPrompt

/**
 * The Bluetooth LE detector keeps dropping during this survey ([BluetoothDebugPrompt.hintOnLive]): a dismissible card
 * on the Live tab asking whether the user wants to debug the connection, opening the guide to the system Bluetooth logs.
 */
@Composable
fun rememberBluetoothDebugHint(): (@Composable () -> Unit)? {
    val context = LocalContext.current
    val survey by context.app.graph.state.collectAsStateWithLifecycle()
    var dismissed by remember { mutableStateOf(BluetoothDebugPrompt.dismissed(context)) }
    var showGuide by remember { mutableStateOf(false) }
    if (showGuide) BluetoothDebugDialog(onDismiss = { showGuide = false })
    if (!BluetoothDebugPrompt.hintOnLive(survey.isRunning, survey.link, dismissed)) return null
    val title = stringResource(R.string.ft_bt_debug_hint_title)
    val body = stringResource(R.string.ft_bt_debug_hint_body, survey.link.reconnects)
    val action = stringResource(R.string.ft_bt_debug_hint_action)
    return {
        FtBanner(
            message = body,
            title = title,
            tone = FtTone.Neutral,
            icon = Icons.Rounded.BluetoothSearching,
            actionLabel = action,
            onAction = { showGuide = true },
            onDismiss = { BluetoothDebugPrompt.dismiss(context); dismissed = true },
        )
    }
}
