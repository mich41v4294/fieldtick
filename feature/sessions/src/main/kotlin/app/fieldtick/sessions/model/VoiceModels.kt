package app.fieldtick.sessions.model

import androidx.compose.runtime.Immutable

/** One recorded voice note of a find, as the list shows it. */
@Immutable
data class VoiceNoteUi(
    val id: Long,
    /** The user's title; blank shows the recording time instead. */
    val label: String,
    val createdAtMs: Long,
    val durationMs: Long,
)

/** What the recorder button of this find is doing. */
@Immutable
sealed interface VoiceRecorderUi {
    data object Idle : VoiceRecorderUi

    /** [level] is 0..1 (the loudness meter), [maxMs] the hard length limit. */
    data class Recording(val elapsedMs: Long, val level: Float, val maxMs: Long) : VoiceRecorderUi

    /** The take is being attached to the find. */
    data object Saving : VoiceRecorderUi
}

/** Playback position of the loaded note. */
@Immutable
data class VoicePlaybackUi(
    val noteId: Long? = null,
    val playing: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
)

/**
 * Voice notes of a find. A null [FindDetailUiState.voice] means the host does not offer voice notes (previews, tests): the
 * block is then not shown at all.
 */
@Immutable
data class VoiceUiState(
    val notes: List<VoiceNoteUi> = emptyList(),
    val recorder: VoiceRecorderUi = VoiceRecorderUi.Idle,
    val playback: VoicePlaybackUi = VoicePlaybackUi(),
    /** An audio-input detector is counting pulses from the microphone: recording would corrupt the survey. */
    val microphoneBusy: Boolean = false,
    /** Another find is being recorded right now. */
    val recordingElsewhere: Boolean = false,
    /** On-device speech recognition exists on this phone (otherwise the Transcribe action is hidden). */
    val canTranscribe: Boolean = false,
    /** The note being transcribed, if any. */
    val transcribingId: Long? = null,
)
