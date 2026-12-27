package app.fieldtick.wear

import android.app.Application
import android.content.Context
import android.os.Build
import android.util.Log
import app.fieldtick.model.crash.CrashScrubber
import app.fieldtick.model.crash.CrashStore
import app.fieldtick.wearbridge.CrashRequest
import app.fieldtick.wearbridge.WatchCrashEntry
import app.fieldtick.wearbridge.WatchCrashReport
import app.fieldtick.wearbridge.WearPaths
import com.google.android.gms.wearable.Wearable

/**
 * Answers the phone's crash-record requests ([WearPaths.CRASH_REQUEST], [WearPaths.CRASH_DELETE]). Records are
 * already scrubbed when stored; they are scrubbed once more on the way out. Only the paired phone that sent the
 * request gets the reply, and nothing is ever pushed without a request.
 */
class WatchCrashResponder(
    private val store: CrashStore,
    private val appVersion: String,
    private val osVersion: String,
    private val model: String,
) {
    /** The encoded [WatchCrashReport] for [request] (newest records first, capped to fit one message). */
    fun reply(request: CrashRequest): ByteArray {
        val entries = store.list().mapNotNull { r ->
            val text = store.read(r.name) ?: return@mapNotNull null
            WatchCrashEntry(r.name, r.timeMs, r.kind, CrashScrubber.text(text))
        }
        return WatchCrashReport(request.requestId, appVersion, osVersion, model, entries).encode()
    }

    fun deleteAll() = store.deleteAll()

    companion object {
        private const val TAG = "FieldTick"

        fun forContext(context: Context): WatchCrashResponder {
            val app = context.applicationContext as Application
            val pi = runCatching { app.packageManager.getPackageInfo(app.packageName, 0) }.getOrNull()
            @Suppress("DEPRECATION")
            val version = "${pi?.versionName} (${pi?.longVersionCode})"
            return WatchCrashResponder(
                CrashStore(WatchApp.crashDir(app)),
                appVersion = version,
                osVersion = "Wear OS / Android ${Build.VERSION.RELEASE} (sdk ${Build.VERSION.SDK_INT})",
                model = "${Build.MANUFACTURER} ${Build.MODEL}",
            )
        }

        /** Handles one request message from [sourceNodeId]; failures are logged, never thrown into the listener. */
        fun onMessage(context: Context, path: String, data: ByteArray, sourceNodeId: String) {
            val request = CrashRequest.decode(data) ?: return
            runCatching {
                val responder = forContext(context)
                val (replyPath, payload) = when (path) {
                    WearPaths.CRASH_REQUEST -> WearPaths.CRASH_RESPONSE to responder.reply(request)
                    else -> {
                        responder.deleteAll()
                        WearPaths.CRASH_DELETED to request.encode()
                    }
                }
                Wearable.getMessageClient(context).sendMessage(sourceNodeId, replyPath, payload)
            }.onFailure { Log.w(TAG, "crash request $path failed", it) }
        }
    }
}
