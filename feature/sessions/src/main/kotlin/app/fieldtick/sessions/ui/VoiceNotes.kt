package app.fieldtick.sessions.ui

import app.fieldtick.designsystem.FtAlertDialog
import android.os.SystemClock
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.sessions.R
import app.fieldtick.sessions.format.SessionFormat
import app.fieldtick.sessions.model.VoiceNoteUi
import app.fieldtick.sessions.model.VoicePlaybackUi
import app.fieldtick.sessions.model.VoiceRecorderUi
import app.fieldtick.sessions.model.VoiceUiState
import app.fieldtick.sessions.ui.common.SectionTitle
import app.fieldtick.sessions.ui.common.currentLocale
import app.fieldtick.sessions.ui.common.tabular
import app.fieldtick.sessions.ui.theme.LocalDisplayZone
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton

/** Callbacks of the voice notes block; all default to no-ops. */
@Stable
interface VoiceNoteActions {
    /** Start recording for this find (the host asks for the microphone permission first when needed). */
    fun onVoiceRecordStart() {}

    /** Stop and keep the recording. */
    fun onVoiceRecordStop() {}
    fun onVoicePlay(id: Long) {}
    fun onVoicePause() {}
    fun onVoiceSeek(positionMs: Long) {}
    fun onVoiceRename(id: Long, label: String) {}

    /** Confirmed by the user. */
    fun onVoiceDelete(id: Long) {}

    /** Turns the note into text on the device and appends it to the find's note. */
    fun onVoiceTranscribe(id: Long) {}
}

/** The voice notes of a find: a record button plus the list of recordings with playback. */
@Composable
fun VoiceNotesBlock(voice: VoiceUiState, actions: VoiceNoteActions, modifier: Modifier = Modifier) {
    Column(modifier) {
        SectionTitle(stringResource(R.string.st_voice_title))
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                VoiceRecorderPanel(voice, actions)
                if (voice.notes.isEmpty()) {
                    Text(
                        stringResource(R.string.st_voice_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    for (note in voice.notes) {
                        VoiceNoteRow(note, voice, actions)
                    }
                }
            }
        }
    }
}

/** Record button, timer and level meter. Also used by the sheet that opens right after marking a find. */
@Composable
fun VoiceRecorderPanel(voice: VoiceUiState, actions: VoiceNoteActions, modifier: Modifier = Modifier) {
    val rec = voice.recorder
    val recording = rec is VoiceRecorderUi.Recording
    val blocked = voice.microphoneBusy || voice.recordingElsewhere || rec is VoiceRecorderUi.Saving
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        RecordButton(recording = recording, enabled = !blocked || recording, onStart = actions::onVoiceRecordStart, onStop = actions::onVoiceRecordStop)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            when {
                rec is VoiceRecorderUi.Recording -> {
                    Text(
                        stringResource(R.string.st_voice_timer, mmss(rec.elapsedMs), mmss(rec.maxMs)),
                        style = MaterialTheme.typography.titleMedium.tabular(),
                        color = MaterialTheme.colorScheme.error,
                    )
                    LinearProgressIndicator(
                        progress = { rec.level },
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "" },
                        color = MaterialTheme.colorScheme.error,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                    Text(
                        stringResource(R.string.st_voice_recording_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                rec is VoiceRecorderUi.Saving -> Text(stringResource(R.string.st_voice_saving), style = MaterialTheme.typography.bodyMedium)
                voice.microphoneBusy -> Text(
                    stringResource(R.string.st_voice_mic_busy),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                voice.recordingElsewhere -> Text(
                    stringResource(R.string.st_voice_elsewhere),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> {
                    Text(stringResource(R.string.st_voice_record), style = MaterialTheme.typography.titleSmall)
                    Text(
                        stringResource(R.string.st_voice_idle_hint, mmss(MAX_VOICE_MS)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * One button for both ways of recording: a tap starts and a second tap stops (gloves, TalkBack), and holding it
 * records only while it is held (push to talk). A hold is told from a tap by how long the press lasts.
 */
@Composable
private fun RecordButton(recording: Boolean, enabled: Boolean, onStart: () -> Unit, onStop: () -> Unit) {
    val size = if (LocalGloveMode.current) 88.dp else 72.dp
    val isRecording by rememberUpdatedState(recording)
    val start by rememberUpdatedState(onStart)
    val stop by rememberUpdatedState(onStop)
    val label = stringResource(if (recording) R.string.st_voice_stop_cd else R.string.st_voice_start_cd)
    val container = if (recording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    val content = if (recording) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary
    Surface(
        shape = CircleShape,
        color = if (enabled) container else MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = if (enabled) content else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .size(size)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(
                    onPress = {
                        if (isRecording) {
                            // A press on a running recording stops it when the finger lifts.
                            if (tryAwaitRelease()) stop()
                        } else {
                            start()
                            val down = SystemClock.uptimeMillis()
                            // Held for a while and let go: push to talk. A quick tap leaves the recording running.
                            if (tryAwaitRelease() && SystemClock.uptimeMillis() - down >= HOLD_MS) stop()
                        }
                    },
                )
            }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = label
                if (enabled) onClick { if (isRecording) stop() else start(); true }
            },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(if (recording) Icons.Rounded.Stop else Icons.Rounded.Mic, null, Modifier.size(size / 2))
        }
    }
}

@Composable
private fun VoiceNoteRow(note: VoiceNoteUi, voice: VoiceUiState, actions: VoiceNoteActions) {
    val locale = currentLocale()
    val zone = LocalDisplayZone.current
    val active = voice.playback.noteId == note.id
    val playing = active && voice.playback.playing
    var menu by remember { mutableStateOf(false) }
    var renaming by rememberSaveable(note.id) { mutableStateOf(false) }
    var deleting by rememberSaveable(note.id) { mutableStateOf(false) }
    val title = note.label.ifBlank { SessionFormat.dateTime(note.createdAtMs, locale, zone) }
    val transcribing = voice.transcribingId == note.id
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalIconButton(
                onClick = { if (playing) actions.onVoicePause() else actions.onVoicePlay(note.id) },
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    stringResource(if (playing) R.string.st_voice_pause_cd else R.string.st_voice_play_cd, title),
                )
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (transcribing) stringResource(R.string.st_voice_transcribing) else mmss(note.durationMs),
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.MoreVert, stringResource(R.string.st_voice_more_cd, title))
                }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.st_voice_rename)) },
                        leadingIcon = { Icon(Icons.Rounded.Edit, null) },
                        onClick = { menu = false; renaming = true },
                    )
                    if (voice.canTranscribe) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.st_voice_transcribe)) },
                            leadingIcon = { Icon(Icons.Rounded.TextFields, null) },
                            enabled = voice.transcribingId == null,
                            onClick = { menu = false; actions.onVoiceTranscribe(note.id) },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.st_delete)) },
                        leadingIcon = { Icon(Icons.Rounded.Delete, null) },
                        onClick = { menu = false; deleting = true },
                    )
                }
            }
        }
        if (active) PlaybackBar(voice.playback, actions)
    }
    if (renaming) VoiceRenameDialog(note.label, onDismiss = { renaming = false }) { actions.onVoiceRename(note.id, it); renaming = false }
    if (deleting) {
        FtAlertDialog(
            onDismissRequest = { deleting = false },
            icon = { Icon(Icons.Rounded.Delete, null) },
            title = { Text(stringResource(R.string.st_voice_delete_title)) },
            text = { Text(stringResource(R.string.st_voice_delete_body)) },
            confirmButton = { FtDialogConfirmButton(onClick = { deleting = false; actions.onVoiceDelete(note.id) }, destructive = true) { Text(stringResource(R.string.st_delete)) } },
            dismissButton = { FtDialogDismissButton(onClick = { deleting = false }) { Text(stringResource(R.string.st_cancel)) } },
        )
    }
}

@Composable
private fun PlaybackBar(p: VoicePlaybackUi, actions: VoiceNoteActions) {
    val duration = p.durationMs.coerceAtLeast(1L)
    // The slider follows playback, but while the finger is on it the finger wins.
    var dragging by remember { mutableStateOf<Float?>(null) }
    val value = dragging ?: (p.positionMs.toFloat() / duration).coerceIn(0f, 1f)
    val label = stringResource(R.string.st_voice_seek_cd)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(mmss(dragging?.let { (it * duration).toLong() } ?: p.positionMs), style = MaterialTheme.typography.labelSmall.tabular())
        Slider(
            value = value,
            onValueChange = { dragging = it },
            onValueChangeFinished = {
                dragging?.let { actions.onVoiceSeek((it * duration).toLong()) }
                dragging = null
            },
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp).semantics {
                contentDescription = label
                stateDescription = mmss((value * duration).toLong()) + " / " + mmss(p.durationMs)
            },
        )
        Text(mmss(p.durationMs), style = MaterialTheme.typography.labelSmall.tabular())
    }
}

@Composable
private fun VoiceRenameDialog(initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(initial) }
    FtAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.st_voice_rename)) },
        text = {
            OutlinedTextField(
                text, { text = it.take(80) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.st_voice_name)) },
            )
        },
        confirmButton = { FtDialogConfirmButton(onClick = { onSave(text.trim()) }) { Text(stringResource(R.string.st_save)) } },
        dismissButton = { FtDialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.st_cancel)) } },
    )
}

/** `m:ss` for timers and durations. */
internal fun mmss(ms: Long): String {
    val s = (ms.coerceAtLeast(0) + 500) / 1000
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}

/** A press this long (ms) counts as push-to-talk: letting go stops the recording. */
private const val HOLD_MS = 700L

/** The recorder's length limit, for the hint text (the real limit comes from the recorder). */
private const val MAX_VOICE_MS = 120_000L
