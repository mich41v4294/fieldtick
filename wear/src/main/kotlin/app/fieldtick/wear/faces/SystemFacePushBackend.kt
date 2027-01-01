package app.fieldtick.wear.faces

import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.wear.watchfacepush.WatchFacePushManager
import androidx.wear.watchfacepush.WatchFacePushManagerFactory
import java.io.File

/** Watch Face Push needs Wear OS 6 (API 36), and the watch must offer it. */
object WatchFacePushSupport {
    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && WatchFacePushManagerFactory.isSupported()
}

/** [FacePushBackend] on the real system API (`androidx.wear.watchfacepush`). Only on Wear OS 6+ (see [WatchFacePushSupport]). */
class SystemFacePushBackend(context: Context) : FacePushBackend {
    private val manager: WatchFacePushManager = WatchFacePushManagerFactory.createWatchFacePushManager(context)

    override suspend fun slots(): PushSlots = wrap {
        val response = manager.listWatchFaces()
        PushSlots(response.installedWatchFaceDetails.map { it.toInstalled() }, response.remainingSlotCount)
    }

    override suspend fun add(apk: File, token: String): InstalledFace = wrap {
        ParcelFileDescriptor.open(apk, ParcelFileDescriptor.MODE_READ_ONLY).use { manager.addWatchFace(it, token).toInstalled() }
    }

    override suspend fun update(slotId: String, apk: File, token: String): InstalledFace = wrap {
        ParcelFileDescriptor.open(apk, ParcelFileDescriptor.MODE_READ_ONLY).use { manager.updateWatchFace(slotId, it, token).toInstalled() }
    }

    override suspend fun isActive(packageName: String): Boolean = wrap { manager.isWatchFaceActive(packageName) }

    override suspend fun setActive(slotId: String) = wrap { manager.setWatchFaceAsActive(slotId) }

    private fun WatchFacePushManager.WatchFaceDetails.toInstalled() = InstalledFace(slotId, packageName, versionCode)

    private inline fun <T> wrap(block: () -> T): T =
        try {
            block()
        } catch (e: WatchFacePushManager.AddWatchFaceException) {
            throw FacePushException(
                when (e.errorCode) {
                    WatchFacePushManager.AddWatchFaceException.ERROR_INVALID_VALIDATION_TOKEN -> FacePushError.INVALID_TOKEN
                    WatchFacePushManager.AddWatchFaceException.ERROR_SLOT_LIMIT_REACHED -> FacePushError.SLOT_FULL
                    WatchFacePushManager.AddWatchFaceException.ERROR_MALFORMED_WATCHFACE_APK,
                    WatchFacePushManager.AddWatchFaceException.ERROR_UNEXPECTED_CONTENT,
                    WatchFacePushManager.AddWatchFaceException.ERROR_INVALID_PACKAGE_NAME,
                    -> FacePushError.MALFORMED
                    else -> FacePushError.UNKNOWN
                },
                e,
            )
        } catch (e: WatchFacePushManager.UpdateWatchFaceException) {
            throw FacePushException(
                when (e.errorCode) {
                    WatchFacePushManager.UpdateWatchFaceException.ERROR_INVALID_VALIDATION_TOKEN -> FacePushError.INVALID_TOKEN
                    WatchFacePushManager.UpdateWatchFaceException.ERROR_MALFORMED_WATCHFACE_APK,
                    WatchFacePushManager.UpdateWatchFaceException.ERROR_UNEXPECTED_CONTENT,
                    WatchFacePushManager.UpdateWatchFaceException.ERROR_INVALID_PACKAGE_NAME,
                    -> FacePushError.MALFORMED
                    else -> FacePushError.UNKNOWN
                },
                e,
            )
        } catch (e: WatchFacePushManager.SetWatchFaceAsActiveException) {
            throw FacePushException(
                when (e.errorCode) {
                    WatchFacePushManager.SetWatchFaceAsActiveException.ERROR_MISSING_PERMISSION -> FacePushError.NO_PERMISSION
                    WatchFacePushManager.SetWatchFaceAsActiveException.ERROR_MAXIMUM_ATTEMPTS_REACHED -> FacePushError.ACTIVE_LIMIT
                    else -> FacePushError.UNKNOWN
                },
                e,
            )
        } catch (e: WatchFacePushManager.ListWatchFacesException) {
            throw FacePushException(FacePushError.UNKNOWN, e)
        } catch (e: WatchFacePushManager.IsWatchFaceActiveException) {
            throw FacePushException(FacePushError.UNKNOWN, e)
        }
}

/** Copies a bundled APK out of the assets into the cache (the system API takes a file descriptor); reused while it is current. */
class AssetFaceApkSource(private val context: Context) : FaceApkSource {
    override fun file(face: BundledFace): File {
        val dir = File(context.cacheDir, "watchfaces").apply { mkdirs() }
        // The token identifies the exact APK, so a rebuilt face with the same version code is not served from an old copy.
        val key = "${face.id}-${face.versionCode}-${face.token.hashCode().toUInt()}"
        val target = File(dir, "$key.apk")
        // Never trust a leftover from an interrupted copy: copy to a temp name and rename.
        if (!target.isFile) {
            dir.listFiles { f -> f.name.startsWith("${face.id}-") }?.forEach { it.delete() }
            val tmp = File(dir, "$key.tmp")
            context.assets.open(face.apkAsset).use { input -> tmp.outputStream().use { input.copyTo(it) } }
            check(tmp.renameTo(target)) { "could not store ${face.id}" }
        }
        return target
    }
}
