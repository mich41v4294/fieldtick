package app.fieldtick.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import app.fieldtick.settings.WatchLinkStatus

/**
 * Google Play builds: no "install the watch app from the phone" flow (Play keeps installs and
 * updates with Play). Twin of the sideload source set's file of the same name.
 */
@Composable
@Suppress("UNUSED_PARAMETER")
fun rememberWatchInstall(onMessage: (Int) -> Unit): WatchInstallController = remember { NoWatchInstall }

private object NoWatchInstall : WatchInstallController {
    override val available: Boolean = false

    override fun requestInstall(linkStatus: WatchLinkStatus?) = Unit

    @Composable
    override fun Dialogs() = Unit
}
