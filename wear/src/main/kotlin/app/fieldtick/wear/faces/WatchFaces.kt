package app.fieldtick.wear.faces

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import app.fieldtick.model.coroutines.runCatchingCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Wiring of the bundled watch faces to the system (Wear OS 6+ only: check [WatchFacePushSupport] first). */
object WatchFaces {
    fun controller(context: Context): WatchFaceController {
        val app = context.applicationContext
        return WatchFaceController(WatchFaceCatalogue.load(app), SystemFacePushBackend(app), AssetFaceApkSource(app))
    }

    /** [updateInstalled] runs from the update receiver and from the activity start, possibly at the same time: one at a time. */
    private val updateLock = Mutex()

    /** Replaces an installed FieldTick face with the bundled one when the bundled version is newer. Never throws; runs one at a time. */
    suspend fun updateInstalled(context: Context) {
        if (!WatchFacePushSupport.isSupported()) return
        updateLock.withLock { update(context) }
    }

    private suspend fun update(context: Context) {
        runCatchingCancellable { controller(context).updateInstalled() }
            .onSuccess { if (it > 0) Log.i("FieldTick", "updated $it installed watch face(s) to the bundled version") }
            .onFailure { Log.w("FieldTick", "watch face update failed: ${it.javaClass.simpleName}") }
    }
}

/** After an app update (the documentation asks for this): the installed face is not updated by the system, so do it here. */
class WatchFaceUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                WatchFaces.updateInstalled(context)
            } finally {
                pending.finish()
            }
        }
    }
}
