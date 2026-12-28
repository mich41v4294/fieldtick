package app.fieldtick.ui.live

import android.content.ActivityNotFoundException
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fieldtick.R
import app.fieldtick.data.db.FindVisibility
import app.fieldtick.live.LiveUiState
import app.fieldtick.sessions.format.SessionFormat
import app.fieldtick.sessions.ui.common.currentLocale
import app.fieldtick.sessions.ui.theme.LocalDisplayZone
import app.fieldtick.ui.permissions.JitFeature
import app.fieldtick.ui.permissions.rememberPermissionGate
import app.fieldtick.ui.records.rememberRecordsDeps
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The quick-capture layer of the Live tab: the panel docked over the toolbar, with the photo (camera or gallery, the
 * camera permission asked just in time), voice note (microphone asked just in time) and everything else wired to
 * [quick]. Back closes the panel. [snackbar] shows the one-shot results above it.
 */
@Composable
internal fun BoxScope.QuickCaptureLayer(
    quick: QuickCaptureViewModel,
    state: LiveUiState,
    toolbarHeight: Dp,
    snackbar: SnackbarHostState,
    onOpenFind: (Long) -> Unit,
    onPanelHeight: (Int) -> Unit,
    onStackHeight: (Int) -> Unit,
    snackbars: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val deps = rememberRecordsDeps()
    val ui by quick.ui.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val res = androidx.compose.ui.platform.LocalResources.current
    val openFind by rememberUpdatedState(onOpenFind)

    // The Undo window follows the accessibility timeout setting (TalkBack users need longer than 10 s).
    val a11y = LocalAccessibilityManager.current
    LaunchedEffect(a11y) {
        a11y?.let { quick.setUndoWindow(it.calculateRecommendedTimeoutMillis(QuickCaptureViewModel.UNDO_WINDOW_MS, containsIcons = true, containsText = true, containsControls = true)) }
    }
    LaunchedEffect(quick) {
        quick.events.collect { e ->
            if (e is QuickCaptureEvent.PhotoFailed &&
                context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
            ) android.util.Log.d("QuickCapture", "photo failed: ${e.reason}")
            val (text, args) = quickCaptureEventMessage(e)
            snackbar.showSnackbar(res.getString(text, *args.toTypedArray()))
        }
    }
    BackHandler(enabled = ui != null) { quick.close() }

    // The camera app may kill our process: the target file and the find it was for survive recreation together.
    var pendingPhoto by rememberSaveable { mutableStateOf<String?>(null) }
    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        pendingPhoto?.let { p ->
            val id = p.substringBefore('|').toLongOrNull()
            val file = File(p.substringAfter('|'))
            if (id != null) quick.onPhotoCaptured(id, file, ok)
        }
        pendingPhoto = null
    }
    var pickFor by rememberSaveable { mutableStateOf<Long?>(null) }
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val id = pickFor
        pickFor = null
        if (uri != null && id != null) {
            val resolver = context.contentResolver
            quick.onPhotoPicked(id, runCatching { resolver.getType(uri) }.getOrNull()) { resolver.openInputStream(uri) }
        }
    }
    val noCamera = stringResource(R.string.rec_error_no_camera)
    val cameraOff = stringResource(R.string.lbl_camera_off_photo)
    val cameraGate = rememberPermissionGate()
    val launchCapture: (Long) -> Unit = { id ->
        scope.launch {
            val (file, uri) = withContext(Dispatchers.IO) {
                runCatching { deps.files.newPhotoFile("find").let { it to deps.files.uriFor(it) } }.getOrNull()
            } ?: return@launch
            pendingPhoto = "$id|${file.absolutePath}"
            try {
                takePicture.launch(uri)
            } catch (e: ActivityNotFoundException) {
                withContext(Dispatchers.IO) { file.delete() }
                pendingPhoto = null
                snackbar.showSnackbar(noCamera)
            } catch (e: SecurityException) {
                withContext(Dispatchers.IO) { file.delete() }
                pendingPhoto = null
                snackbar.showSnackbar(cameraOff)
            }
        }
    }

    val live = remember(state.reading, state.level, state.display.doseRateUnit) { quickCaptureLive(state) }
    QuickCaptureDock(
        ui = ui,
        toolbarHeight = toolbarHeight,
        reduceMotion = state.reduceMotion,
        onPanelHeight = onPanelHeight,
        onStackHeight = onStackHeight,
        snackbars = snackbars,
    ) { shown, maxHeight, modifier ->
        val id = shown.find.id
        // The actions below are remembered per find: they must see this composition's recorder state, not the first one
        // (which was never "recording"), or Undo / Done / Open details would leave a running take going.
        val capture by rememberUpdatedState(rememberVoiceCapture(id, snackbar))
        val locale = currentLocale()
        val zone = LocalDisplayZone.current
        val defaultName = stringResource(app.fieldtick.sessions.R.string.st_find_fallback, SessionFormat.shortDay(shown.find.wallMs, locale, zone))
        val actions = remember(id) {
            object : QuickCaptureActions {
                override fun onNameChange(text: String) = quick.onNameChange(text)
                override fun onSetVisibility(visibility: FindVisibility) = quick.onSetVisibility(visibility)
                override fun onUndo() { capture.cancelIfRecording(); quick.undo() }
                override fun onDone() { capture.stopIfRecording(); quick.close() }
                override fun onOpenDetails() { capture.stopIfRecording(); quick.close(); openFind(id) }
                override fun onTakePhoto() {
                    // The camera permission is asked here, at the first photo, after a short explanation.
                    cameraGate.require(JitFeature.CAMERA, onDenied = { scope.launch { snackbar.showSnackbar(cameraOff) } }) { launchCapture(id) }
                }
                override fun onPickPhoto() {
                    pickFor = id
                    try {
                        pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    } catch (e: ActivityNotFoundException) {
                        pickFor = null
                        scope.launch { snackbar.showSnackbar(noCamera) }
                    }
                }
            }
        }
        QuickCapturePanel(shown, live, defaultName, actions, capture.ui, capture.actions, maxHeight, modifier)
    }
}
