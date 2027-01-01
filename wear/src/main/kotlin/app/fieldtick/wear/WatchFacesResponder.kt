package app.fieldtick.wear

import android.content.Context
import android.util.Log
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.wear.faces.BundledFace
import app.fieldtick.wear.faces.FacesStatus
import app.fieldtick.wear.faces.WatchFaceCatalogue
import app.fieldtick.wear.faces.WatchFacePushSupport
import app.fieldtick.wear.faces.WatchFaces
import app.fieldtick.wearbridge.WatchFacesReply
import app.fieldtick.wearbridge.WatchFacesRequest
import app.fieldtick.wearbridge.WatchFacesStatus
import app.fieldtick.wearbridge.WearPaths
import com.google.android.gms.wearable.Wearable
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Answers the phone's "Watch faces" row ([WearPaths.FACES_REQUEST]): does this watch have the Watch faces page, and which
 * FieldTick face is installed. It never starts an activity: a Data Layer listener may not open one from the background, so
 * the phone opens the page itself (RemoteActivityHelper with [WearPaths.OPEN_FACES_URI]) once the answer is READY.
 */
object WatchFacesResponder {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * The reply for [request]. [supported] = Watch Face Push exists here; [status] is read only then. The installed face
     * is the active FieldTick face, else the first installed one that is bundled; null when none.
     */
    fun reply(request: WatchFacesRequest, supported: Boolean, status: FacesStatus?, bundled: List<BundledFace>, language: String): WatchFacesReply {
        if (!supported) return WatchFacesReply(request.requestId, WatchFacesStatus.NEEDS_WEAR_6)
        val installed = status?.slots?.installed.orEmpty()
        val pick = installed.firstOrNull { it.packageName == status?.activePackage && bundled.any { b -> b.packageName == it.packageName } }
            ?: installed.firstOrNull { bundled.any { b -> b.packageName == it.packageName } }
        val name = pick?.let { p -> bundled.first { it.packageName == p.packageName }.name(language) }
        return WatchFacesReply(request.requestId, WatchFacesStatus.READY, name)
    }

    fun onMessage(context: Context, data: ByteArray, sourceNodeId: String) {
        val request = WatchFacesRequest.decode(data) ?: return
        val app = context.applicationContext
        scope.launch {
            runCatchingCancellable {
                val supported = WatchFacePushSupport.isSupported()
                val controller = if (supported) WatchFaces.controller(app) else null
                // A failing system call still answers READY (the page exists and shows the error itself), just without a name.
                val status = controller?.let { runCatchingCancellable { it.status() }.getOrNull() }
                val bundled = if (supported) WatchFaceCatalogue.load(app) else emptyList()
                val reply = reply(request, supported, status, bundled, Locale.getDefault().language)
                Wearable.getMessageClient(app).sendMessage(sourceNodeId, WearPaths.FACES_REPLY, reply.encode())
            }.onFailure { Log.w("FieldTick", "watch faces request failed: ${it.javaClass.simpleName}") }
        }
    }
}
