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

    /**
     * Builds the answer without touching the Data Layer: whatever the system query ([status], which also creates the controller) or the
     * catalogue load ([bundled]) throws, the phone still gets READY (the page exists and shows the error itself), just without a name,
     * instead of no reply at all.
     */
    internal suspend fun respond(
        request: WatchFacesRequest,
        supported: Boolean,
        status: suspend () -> FacesStatus?,
        bundled: () -> List<BundledFace>,
        language: String,
    ): WatchFacesReply {
        if (!supported) return reply(request, false, null, emptyList(), language)
        val facesStatus = runCatchingCancellable { status() }.getOrNull()
        val faces = runCatchingCancellable { bundled() }.getOrDefault(emptyList())
        return reply(request, true, facesStatus, faces, language)
    }

    fun onMessage(context: Context, data: ByteArray, sourceNodeId: String) {
        val request = WatchFacesRequest.decode(data) ?: return
        val app = context.applicationContext
        scope.launch {
            runCatchingCancellable {
                val reply = respond(
                    request, WatchFacePushSupport.isSupported(),
                    status = { WatchFaces.controller(app).status() },
                    bundled = { WatchFaceCatalogue.load(app) },
                    language = Locale.getDefault().language,
                )
                Wearable.getMessageClient(app).sendMessage(sourceNodeId, WearPaths.FACES_REPLY, reply.encode())
            }.onFailure { Log.w("FieldTick", "watch faces request failed: ${it.javaClass.simpleName}") }
        }
    }
}
