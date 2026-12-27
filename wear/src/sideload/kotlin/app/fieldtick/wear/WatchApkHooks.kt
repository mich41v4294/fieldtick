package app.fieldtick.wear

import app.fieldtick.wearbridge.ApkChunk
import app.fieldtick.wearbridge.ApkStatus
import app.fieldtick.wearbridge.ApkStatusCode
import app.fieldtick.wearbridge.ApkTransfer

/**
 * Sideload builds: the watch half of "install the watch app from the phone" (see [WatchApkReceiver]).
 * [WatchMessageService] hands every message path it does not know to this hook. The Google Play
 * source set has a no-op twin of this object, so the receiver, the installer and the permission
 * are simply not part of that build.
 */
object WatchApkHooks {
    /** True when [path] belonged to the APK transfer (handled here). */
    fun onMessage(context: android.content.Context, path: String, data: ByteArray, sourceNodeId: String): Boolean =
        when (path) {
            ApkTransfer.PATH_CHUNK -> {
                ApkChunk.decode(data)?.let { WatchApkReceiver.onChunk(context, sourceNodeId, it) }
                true
            }
            ApkTransfer.PATH_STATUS -> {
                ApkStatus.decode(data)?.let { if (it.code == ApkStatusCode.CANCELLED) WatchApkReceiver.onCancel(context) }
                true
            }
            else -> false
        }
}
