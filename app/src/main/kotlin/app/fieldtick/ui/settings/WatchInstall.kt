package app.fieldtick.ui.settings

import androidx.compose.runtime.Composable
import app.fieldtick.settings.WatchLinkStatus

/**
 * Settings › Watch "Install on watch": installing or updating the watch app *from the phone app*.
 * The implementation ([rememberWatchInstall], one per source set) exists only in sideload builds —
 * installs over the Wear Data Layer and ADB-over-Wi-Fi. Google Play builds (`-Pfieldtick.playBuild`)
 * get an inert controller, since Play keeps installs and updates with Play.
 */
interface WatchInstallController {
    /** Whether any install UI is offered at all. */
    val available: Boolean

    /** The user tapped "Install on watch"; [linkStatus] is the watch link's current status, if known. */
    fun requestInstall(linkStatus: WatchLinkStatus?)

    /** The dialogs of the flow (file picker result, method choice, wizard, outcome). */
    @Composable
    fun Dialogs()
}
