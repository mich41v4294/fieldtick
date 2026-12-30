package app.fieldtick.ui.records

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.result.ActivityResultLauncher
import androidx.compose.material3.SnackbarHostState
import app.fieldtick.data.storage.FileStore
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Starts the camera app for a new find photo (Live quick capture and the find detail share this).
 *
 * The file and its FileProvider URI are made off the main thread. [onTarget] gets the file before the camera starts and null
 * again when it could not start: no camera app ([noCamera] shown) or the platform refused (CAMERA not granted, [cameraOff]
 * shown); in both cases the empty temp file is deleted.
 */
suspend fun launchPhotoCapture(
    files: FileStore,
    takePicture: ActivityResultLauncher<Uri>,
    snackbar: SnackbarHostState,
    noCamera: String,
    cameraOff: String,
    onTarget: (File?) -> Unit,
) {
    val (file, uri) = withContext(Dispatchers.IO) {
        runCatching { files.newPhotoFile("find").let { it to files.uriFor(it) } }.getOrNull()
    } ?: return
    onTarget(file)
    val failure = try {
        takePicture.launch(uri)
        null
    } catch (e: ActivityNotFoundException) {
        noCamera
    } catch (e: SecurityException) {
        cameraOff
    }
    if (failure != null) {
        withContext(Dispatchers.IO) { file.delete() }
        onTarget(null)
        snackbar.showSnackbar(failure)
    }
}
