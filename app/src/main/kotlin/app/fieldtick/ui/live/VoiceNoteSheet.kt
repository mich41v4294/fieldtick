package app.fieldtick.ui.live

import app.fieldtick.designsystem.FtSnackbarHost
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.sessions.model.VoiceRecorderUi
import app.fieldtick.sessions.model.VoiceUiState
import app.fieldtick.sessions.ui.VoiceNoteActions
import app.fieldtick.sessions.ui.VoiceRecorderPanel
import app.fieldtick.voice.MicrophoneMessage
import app.fieldtick.voice.RecorderEvent
import app.fieldtick.voice.RecorderState
import app.fieldtick.voice.VoiceNoteRecorder
import app.fieldtick.voice.VoiceStartError
import app.fieldtick.voice.openMicrophoneSettings
import app.fieldtick.voice.rememberMicrophoneGate
import kotlinx.coroutines.launch
import app.fieldtick.designsystem.FtTonalButton

/**
 * "Add voice note" right after marking a find (Live and Map): the same record button as on the find screen, in a sheet
 * so the hands that just marked the spot can describe it before walking on. Notes land on the find [findId].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceNoteSheet(findId: Long, onDismiss: () -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    val capture = rememberVoiceCapture(findId, snackbar)
    val saved = capture.saved
    val ui = capture.ui
    val actions = capture.actions
    // Closing the sheet mid-take keeps what was said (the find has its notes list for the rest).
    val dismiss = { capture.stopIfRecording(); onDismiss() }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(app.fieldtick.sessions.R.string.st_voice_title), style = MaterialTheme.typography.headlineSmall)
            VoiceRecorderPanel(ui, actions)
            if (saved > 0) {
                Text(
                    stringResource(R.string.ft_voice_sheet_saved, saved),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
                FtTonalButton(onClick = dismiss) { Text(stringResource(R.string.ft_voice_sheet_done)) }
            }
            FtSnackbarHost(snackbar)
        }
    }
}

/** The voice recorder for one find, shared by [VoiceNoteSheet] and the quick-capture panel. */
@Stable
class VoiceCapture internal constructor(
    val ui: VoiceUiState,
    val actions: VoiceNoteActions,
    /** Notes saved on this find since it was shown. */
    val saved: Int,
    private val recording: Boolean,
    private val stop: () -> Unit,
    private val cancel: () -> Unit = {},
) {
    /** Keeps what was said so far when the take is still running (the find has its notes list for the rest). */
    fun stopIfRecording() { if (recording) stop() }

    /** Throws the running take away (Undo of the find it belongs to). */
    fun cancelIfRecording() { if (recording) cancel() }
}

/**
 * The recorder state and actions for [findId]: asks for the microphone just in time (the reason is shown in a
 * snackbar on [snackbar]), reports start and save problems there, and stops a running take for this find when the
 * composition for it goes away (another find, undo, closing).
 */
@Composable
fun rememberVoiceCapture(findId: Long, snackbar: SnackbarHostState): VoiceCapture {
    val context = LocalContext.current
    val voice = context.app.graph.voiceNotes
    val scope = rememberCoroutineScope()
    val recorder by voice.recorder.collectAsStateWithLifecycle()
    val busy by voice.microphoneBusy.collectAsStateWithLifecycle(false)
    var saved by rememberSaveable(findId) { mutableStateOf(0) }

    val needed = stringResource(R.string.rec_voice_permission_needed)
    val blocked = stringResource(R.string.rec_voice_permission_blocked)
    val settings = stringResource(R.string.rec_voice_open_settings)
    val allowed = stringResource(R.string.rec_voice_permission_granted)
    val micBusyText = stringResource(R.string.rec_voice_mic_busy)
    val startFailed = stringResource(R.string.rec_voice_error_start)
    val tooShort = stringResource(R.string.rec_voice_too_short)
    val saveFailed = stringResource(R.string.rec_voice_error_save)
    val gate = rememberMicrophoneGate { m ->
        scope.launch {
            when (m) {
                MicrophoneMessage.NEEDED -> snackbar.showSnackbar(needed)
                MicrophoneMessage.ALLOWED -> snackbar.showSnackbar(allowed)
                MicrophoneMessage.BLOCKED ->
                    if (snackbar.showSnackbar(blocked, actionLabel = settings) == SnackbarResult.ActionPerformed) openMicrophoneSettings(context)
            }
        }
    }
    LaunchedEffect(findId) {
        voice.events.collect { e ->
            when (e) {
                is RecorderEvent.Saved -> if (e.findId == findId) saved++
                is RecorderEvent.TooShort -> if (e.findId == findId) snackbar.showSnackbar(tooShort)
                is RecorderEvent.Failed -> if (e.findId == findId) snackbar.showSnackbar(saveFailed)
            }
        }
    }
    val mine = when (val r = recorder) {
        is RecorderState.Recording -> r.findId == findId
        is RecorderState.Saving -> r.findId == findId
        RecorderState.Idle -> false
    }
    val ui = VoiceUiState(
        recorder = when (val r = recorder) {
            is RecorderState.Recording -> if (mine) VoiceRecorderUi.Recording(r.elapsedMs, r.level, VoiceNoteRecorder.MAX_MS) else VoiceRecorderUi.Idle
            is RecorderState.Saving -> if (mine) VoiceRecorderUi.Saving else VoiceRecorderUi.Idle
            RecorderState.Idle -> VoiceRecorderUi.Idle
        },
        microphoneBusy = busy,
        recordingElsewhere = recorder !is RecorderState.Idle && !mine,
    )
    val actions = remember(findId) {
        object : VoiceNoteActions {
            override fun onVoiceRecordStart() = gate.run {
                scope.launch {
                    when (voice.startRecording(findId)) {
                        VoiceStartError.MICROPHONE_IN_USE -> snackbar.showSnackbar(micBusyText)
                        VoiceStartError.FAILED -> snackbar.showSnackbar(startFailed)
                        else -> Unit
                    }
                }
            }
            override fun onVoiceRecordStop() = voice.stopRecording()
        }
    }
    val recording = mine && recorder is RecorderState.Recording
    val currentRecording by androidx.compose.runtime.rememberUpdatedState(recording)
    androidx.compose.runtime.DisposableEffect(findId) {
        onDispose { if (currentRecording) voice.stopRecording() }
    }
    return VoiceCapture(ui, actions, saved, recording, stop = { voice.stopRecording() }, cancel = { voice.cancelRecording() })
}
