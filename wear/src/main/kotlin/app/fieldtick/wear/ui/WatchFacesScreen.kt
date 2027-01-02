package app.fieldtick.wear.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Card
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import app.fieldtick.android.isGranted
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.wear.R
import app.fieldtick.wear.faces.BundledFace
import app.fieldtick.wear.faces.FacePushError
import app.fieldtick.wear.faces.FacePushException
import app.fieldtick.wear.faces.FaceState
import app.fieldtick.wear.faces.FacesStatus
import app.fieldtick.wear.faces.WatchFaceCatalogue
import app.fieldtick.wear.faces.WatchFaceController
import app.fieldtick.wear.faces.WatchFacePushSupport
import app.fieldtick.wear.faces.WatchFaces
import app.fieldtick.wear.ui.components.WearStatusCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private const val SET_ACTIVE_PERMISSION = "com.google.wear.permission.SET_PUSHED_WATCH_FACE_AS_ACTIVE"

/** One line of feedback above the list. */
enum class FacesMessage(@StringRes val text: Int, val isError: Boolean) {
    DONE_ACTIVE(R.string.faces_done_active, false),
    DONE_PICK(R.string.faces_done_pick, false),
    ERR_TOKEN(R.string.faces_err_token, true),
    ERR_SLOT_FULL(R.string.faces_err_slot_full, true),
    ERR_MALFORMED(R.string.faces_err_malformed, true),
    ERR_GENERIC(R.string.faces_err_generic, true),
}

/** What the page shows for one face. */
class FaceRowUi(val face: BundledFace, val state: FaceState, val preview: ImageBitmap?)

/** The whole page state. [supported] is false when the watch cannot do Watch Face Push (the page then only says so). */
class WatchFacesUi(
    val supported: Boolean,
    val rows: List<FaceRowUi>,
    val busyId: String? = null,
    val message: FacesMessage? = null,
    val messageFace: String = "",
)

/** The Watch faces page (Wear OS 6+): each bundled face with its preview, status and one button. */
@Composable
fun WatchFacesScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = rememberWearHaptics()
    val supported = remember { WatchFacePushSupport.isSupported() }
    val controller = remember(supported) { if (supported) WatchFaces.controller(context) else null }
    val faces = remember { WatchFaceCatalogue.load(context) }
    val previews = remember { mutableStateOf<Map<String, ImageBitmap>>(emptyMap()) }
    var status by remember { mutableStateOf<FacesStatus?>(null) }
    // busyId and the slot waiting for the permission answer survive an activity recreation (the permission dialog can cause one).
    var busyId by rememberSaveable { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<FacesMessage?>(null) }
    var messageFace by remember { mutableStateOf("") }
    // The slot (id and face name) waiting for the "set as active" permission answer.
    var pendingSlotId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingSlotName by rememberSaveable { mutableStateOf("") }

    suspend fun refresh(c: WatchFaceController) {
        status = runCatchingCancellable { c.status() }.getOrNull()
    }

    suspend fun activate(c: WatchFaceController, slotId: String, name: String) {
        val r = runCatchingCancellable { c.activate(slotId) }
        message = if (r.isSuccess) FacesMessage.DONE_ACTIVE else FacesMessage.DONE_PICK
        messageFace = name
        if (r.isSuccess) haptics.confirm() else haptics.reject()
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val pendingId = pendingSlotId
        val pendingName = pendingSlotName
        pendingSlotId = null
        if (pendingId != null && controller != null) {
            scope.launch {
                if (granted) {
                    activate(controller, pendingId, pendingName)
                } else {
                    // The permission can be refused once: the wearer picks the face in the system picker instead.
                    message = FacesMessage.DONE_PICK
                    messageFace = pendingName
                }
                busyId = null
                refresh(controller)
            }
        } else {
            busyId = null
        }
    }

    LaunchedEffect(Unit) {
        previews.value = withContext(Dispatchers.IO) { faces.mapNotNull { f -> loadPreview(context, f)?.let { f.id to it } }.toMap() }
        if (controller != null) refresh(controller)
    }

    fun press(face: BundledFace) {
        val c = controller ?: return
        if (busyId != null) return
        busyId = face.id
        message = null
        scope.launch {
            val name = face.name(Locale.getDefault().language)
            val result = runCatchingCancellable { c.install(face) }
            val install = result.getOrNull()
            if (install == null) {
                message = errorMessage(result.exceptionOrNull())
                haptics.reject()
                busyId = null
                refresh(c)
                return@launch
            }
            when {
                // A FieldTick face was already the active one: the slot's new contents are active too.
                install.alreadyActive -> {
                    message = FacesMessage.DONE_ACTIVE
                    messageFace = name
                    haptics.confirm()
                    busyId = null
                }
                context.isGranted(SET_ACTIVE_PERMISSION) -> {
                    activate(c, install.slotId, name)
                    busyId = null
                }
                else -> {
                    pendingSlotId = install.slotId
                    pendingSlotName = name
                    permissionLauncher.launch(SET_ACTIVE_PERMISSION)
                    return@launch
                }
            }
            refresh(c)
        }
    }

    val current = status
    val ui = WatchFacesUi(
        supported = supported,
        rows = faces.map { f -> FaceRowUi(f, current?.stateOf(f) ?: FaceState.NOT_INSTALLED, previews.value[f.id]) },
        busyId = busyId,
        message = message,
        messageFace = messageFace,
    )
    WatchFacesContent(ui, onPress = { id -> faces.firstOrNull { it.id == id }?.let(::press) })
}

private fun errorMessage(e: Throwable?): FacesMessage = when ((e as? FacePushException)?.error) {
    FacePushError.INVALID_TOKEN -> FacesMessage.ERR_TOKEN
    FacePushError.SLOT_FULL -> FacesMessage.ERR_SLOT_FULL
    FacePushError.MALFORMED -> FacesMessage.ERR_MALFORMED
    else -> FacesMessage.ERR_GENERIC
}

private fun loadPreview(context: android.content.Context, face: BundledFace): ImageBitmap? =
    runCatchingCancellable {
        context.assets.open(face.previewAsset).use {
            // The preview is 450 px; the page shows it at about 90 dp.
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 2 })?.asImageBitmap()
        }
    }.getOrNull()

/** Stateless page: what the screenshot tests render. */
@Composable
fun WatchFacesContent(ui: WatchFacesUi, onPress: (String) -> Unit) {
    val listState = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    val language = LocalConfiguration.current.locales[0].language
    ScreenScaffold(scrollState = listState) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding.withPageIndicatorRoom()) {
            item {
                ListHeader(Modifier.fillMaxWidth().transformedHeight(this, spec), transformation = SurfaceTransformation(spec)) {
                    Text(stringResource(R.string.faces_title))
                }
            }
            val msg = ui.message
            if (msg != null) {
                item {
                    WearStatusCard(this, spec) {
                        Text(
                            stringResource(msg.text, ui.messageFace),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (msg.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
            if (!ui.supported) {
                item {
                    Text(
                        stringResource(R.string.faces_unsupported),
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    )
                }
            } else {
                item {
                    Text(
                        stringResource(R.string.faces_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    )
                }
                ui.rows.forEach { row ->
                    item(key = "face-${row.face.id}") {
                        val busy = ui.busyId == row.face.id
                        // One stock Card per face = one tap target: preview, name, status, and the action as its last line.
                        Card(
                            onClick = { onPress(row.face.id) },
                            enabled = ui.busyId == null && row.state != FaceState.ACTIVE,
                            modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                            transformation = SurfaceTransformation(spec),
                        ) {
                            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                if (row.preview != null) {
                                    Image(row.preview, contentDescription = null, modifier = Modifier.size(88.dp).clip(CircleShape))
                                }
                                Text(row.face.name(language), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
                                stateText(row.state)?.let {
                                    Text(stringResource(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                if (row.state != FaceState.ACTIVE) {
                                    Text(
                                        stringResource(if (busy) R.string.faces_busy else actionText(row.state)),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@StringRes
private fun stateText(state: FaceState): Int? = when (state) {
    FaceState.NOT_INSTALLED -> null
    FaceState.INSTALLED -> R.string.faces_state_installed
    FaceState.ACTIVE -> R.string.faces_state_active
    FaceState.UPDATE_AVAILABLE -> R.string.faces_state_update
}

@StringRes
private fun actionText(state: FaceState): Int = when (state) {
    FaceState.NOT_INSTALLED -> R.string.faces_action_install
    FaceState.INSTALLED -> R.string.faces_action_use
    FaceState.ACTIVE -> R.string.faces_state_active
    FaceState.UPDATE_AVAILABLE -> R.string.faces_action_update
}
