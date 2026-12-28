package app.fieldtick.ui.live

import android.content.Intent
import android.provider.Settings
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BluetoothDisabled
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.designsystem.FtBanner
import app.fieldtick.designsystem.FtTone

/**
 * The connected BLE detector is paired in Android's Bluetooth settings although it uses no pairing
 * ([app.fieldtick.engine.LinkInfo.unneededPairing]): Android drops the link every 30 s and only the user can remove the
 * pairing. A warning card on the Live tab with a shortcut to the Bluetooth settings; it goes away once a connection
 * finds the detector unpaired. Not dismissible: the drops keep happening until it is fixed.
 */
@Composable
fun rememberUnneededPairingNotice(): (@Composable () -> Unit)? {
    val context = LocalContext.current
    val survey by context.app.graph.state.collectAsStateWithLifecycle()
    if (!survey.isRunning || !survey.link.unneededPairing) return null
    val name = survey.device?.model?.takeIf { it.isNotBlank() } ?: stringResource(R.string.ft_link_unneeded_pairing_fallback_name)
    val title = stringResource(R.string.ft_link_unneeded_pairing_title)
    val body = stringResource(R.string.ft_link_unneeded_pairing_body, name)
    val action = stringResource(R.string.ft_link_unneeded_pairing_action)
    return {
        FtBanner(
            message = body,
            title = title,
            tone = FtTone.Warn,
            icon = Icons.Rounded.BluetoothDisabled,
            actionLabel = action,
            onAction = {
                runCatching {
                    context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            },
        )
    }
}
