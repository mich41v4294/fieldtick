package app.fieldtick.wear

import android.content.Context
import android.util.Log
import androidx.wear.phone.interactions.notifications.BridgingConfig
import androidx.wear.phone.interactions.notifications.BridgingManager
import app.fieldtick.wearbridge.WearPaths

/**
 * Which phone notifications Wear OS bridges to this watch while the FieldTick watch app is installed.
 *
 * Bridging stays on for everything except the phone's survey notification (bridge tag
 * [WearPaths.SURVEY_NOTIFICATION_BRIDGE_TAG]): its Live Update would otherwise sit next to this app's own guard
 * notification and update every second. Alarms, group and other phone notifications still reach the wrist. Applied
 * at every process start ([WatchApp]); a watch without the app bridges everything as before.
 */
object WatchBridging {
    fun config(context: Context): BridgingConfig =
        BridgingConfig.Builder(context, /* isBridgingEnabled = */ true)
            .addExcludedTag(WearPaths.SURVEY_NOTIFICATION_BRIDGE_TAG)
            .build()

    /** Hands the config to the system (a service bind): call off the main thread. Not a watch → no-op. */
    fun apply(context: Context) {
        runCatching { BridgingManager.fromContext(context).setConfig(config(context)) }
            .onFailure { Log.w("FieldTick", "bridging config not set: ${it.javaClass.simpleName}: ${it.message}") }
    }
}
