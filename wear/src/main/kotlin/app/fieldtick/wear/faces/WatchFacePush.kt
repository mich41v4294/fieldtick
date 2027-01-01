package app.fieldtick.wear.faces

import java.io.File

/** A watch face the app has installed in one of its slots. */
data class InstalledFace(val slotId: String, val packageName: String, val versionCode: Long)

/** What the system reports: the app's installed faces and how many free slots it has (Wear OS 6: one slot in all). */
data class PushSlots(val installed: List<InstalledFace>, val remaining: Int)

/** Why a push call failed, in the terms the UI has a message for. */
enum class FacePushError { INVALID_TOKEN, SLOT_FULL, MALFORMED, NO_PERMISSION, ACTIVE_LIMIT, UNKNOWN }

class FacePushException(val error: FacePushError, cause: Throwable? = null) : Exception(error.name, cause)

/** The Watch Face Push system API behind a small interface, so the logic can be tested with a fake. */
interface FacePushBackend {
    suspend fun slots(): PushSlots

    suspend fun add(apk: File, token: String): InstalledFace

    suspend fun update(slotId: String, apk: File, token: String): InstalledFace

    suspend fun isActive(packageName: String): Boolean

    suspend fun setActive(slotId: String)
}

/** Gives the APK of a bundled face as a file (the assets are inside the app's APK, the system needs a file descriptor). */
fun interface FaceApkSource {
    fun file(face: BundledFace): File
}

/** What pressing the button of a face does. */
sealed interface PushPlan {
    /** A free slot: add the face. */
    data object Add : PushPlan

    /** Replace the contents of [slotId]: an older version of this face, or another FieldTick face. */
    data class Update(val slotId: String) : PushPlan

    /** This face (same or newer version) is already in the slot. */
    data class Installed(val slotId: String) : PushPlan

    /** No free slot and nothing of ours to replace. */
    data object SlotFull : PushPlan

    companion object {
        fun choose(slots: PushSlots, face: BundledFace): PushPlan {
            val same = slots.installed.firstOrNull { it.packageName == face.packageName }
            return when {
                same != null && same.versionCode >= face.versionCode -> Installed(same.slotId)
                same != null -> Update(same.slotId)
                slots.remaining > 0 -> Add
                else -> slots.installed.firstOrNull()?.let { Update(it.slotId) } ?: SlotFull
            }
        }
    }
}

enum class FaceState { NOT_INSTALLED, INSTALLED, ACTIVE, UPDATE_AVAILABLE }

/** The installed state of the app's faces, as of one query. */
data class FacesStatus(val slots: PushSlots, val activePackage: String?) {
    fun stateOf(face: BundledFace): FaceState {
        val installed = slots.installed.firstOrNull { it.packageName == face.packageName } ?: return FaceState.NOT_INSTALLED
        return when {
            installed.versionCode < face.versionCode -> FaceState.UPDATE_AVAILABLE
            activePackage == face.packageName -> FaceState.ACTIVE
            else -> FaceState.INSTALLED
        }
    }
}

/**
 * Result of [WatchFaceController.install]: the face sits in [slotId]. [alreadyActive] is true when one of the app's faces
 * was the watch's active face before, so replacing its contents keeps it active and no permission is needed.
 */
data class InstallResult(val slotId: String, val alreadyActive: Boolean, val changed: Boolean)

/** The logic of the watch app's Watch faces page: what is installed, install or update into the one slot, update on app update. */
class WatchFaceController(
    private val faces: List<BundledFace>,
    private val backend: FacePushBackend,
    private val apks: FaceApkSource,
) {
    suspend fun status(): FacesStatus {
        val slots = backend.slots()
        val active = slots.installed.firstOrNull { backend.isActive(it.packageName) }?.packageName
        return FacesStatus(slots, active)
    }

    /**
     * Puts [face] in the slot (add, or update when another face or an older version is there). The active state is read BEFORE the
     * update, as the documentation asks: right after an update it is not reliable.
     */
    suspend fun install(face: BundledFace): InstallResult {
        val status = status()
        val hadActive = status.activePackage != null
        return when (val plan = PushPlan.choose(status.slots, face)) {
            PushPlan.Add -> InstallResult(backend.add(apks.file(face), face.token).slotId, hadActive, changed = true)
            is PushPlan.Update -> InstallResult(backend.update(plan.slotId, apks.file(face), face.token).slotId, hadActive, changed = true)
            is PushPlan.Installed -> InstallResult(plan.slotId, hadActive, changed = false)
            PushPlan.SlotFull -> throw FacePushException(FacePushError.SLOT_FULL)
        }
    }

    suspend fun activate(slotId: String) = backend.setActive(slotId)

    /**
     * After an app update: a face in a slot whose bundled version is newer is replaced by it (same face, so the active state
     * stays). A face that is no longer bundled is left alone. Returns the number of slots updated.
     */
    suspend fun updateInstalled(): Int {
        var updated = 0
        for (slot in backend.slots().installed) {
            val bundled = faces.firstOrNull { it.packageName == slot.packageName } ?: continue
            if (slot.versionCode < bundled.versionCode) {
                backend.update(slot.slotId, apks.file(bundled), bundled.token)
                updated++
            }
        }
        return updated
    }
}
