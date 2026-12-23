package app.fieldtick.detectorinfo

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import app.fieldtick.detector.FirmwareUpdatePath

/**
 * Opens the vendor's own app for firmware updates (FieldTick never flashes firmware itself), or its
 * store page / download site when it isn't installed. Needs the `<queries>` entry in this module's
 * manifest: without it `getLaunchIntentForPackage` returns null on API 30+ even when installed.
 *
 * Phase 2 calls [open] only after the session released the detector (single BLE connection).
 */
object OfficialAppLauncher {
    fun isInstalled(context: Context, packageName: String): Boolean =
        context.packageManager.getLaunchIntentForPackage(packageName) != null

    /** Intents to try, in order: the app itself, the Play Store app, then the web fallbacks. */
    fun candidates(context: Context, path: FirmwareUpdatePath.VendorApp): List<Intent> = buildList {
        context.packageManager.getLaunchIntentForPackage(path.androidPackage)?.let {
            add(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        add(view("market://details?id=${path.androidPackage}"))
        path.fallbackUrls.forEach { add(view(it)) }
    }

    /** Starts the first intent that resolves. Returns false when nothing could be opened. */
    fun open(context: Context, path: FirmwareUpdatePath.VendorApp): Boolean {
        for (intent in candidates(context, path)) {
            try {
                context.startActivity(intent)
                return true
            } catch (_: ActivityNotFoundException) {
                // try the next one
            } catch (_: SecurityException) {
            }
        }
        return false
    }

    private fun view(uri: String) = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
