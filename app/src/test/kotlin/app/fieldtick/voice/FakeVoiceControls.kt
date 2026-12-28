package app.fieldtick.voice

import app.fieldtick.data.db.VoiceNote
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** Test double for [VoiceControls]; records the calls and lets a test drive the state. */
class FakeVoiceControls : VoiceControls {
    override val recorder = MutableStateFlow<RecorderState>(RecorderState.Idle)
    override val playback = MutableStateFlow(PlaybackState())
    override val events = MutableSharedFlow<RecorderEvent>(extraBufferCapacity = 8)
    val busy = MutableStateFlow(false)
    override val microphoneBusy: Flow<Boolean> = busy
    override var canTranscribe: Boolean = true

    var startResult: VoiceStartError? = null
    var playResult = true
    var transcript: Result<String> = Result.success("yellow stain")
    val started = mutableListOf<Long>()
    var stops = 0
    var cancels = 0
    var pauses = 0
    var playbackStops = 0
    val played = mutableListOf<Long>()
    val seeks = mutableListOf<Long>()

    override suspend fun startRecording(findId: Long): VoiceStartError? {
        started += findId
        if (startResult == null) recorder.value = RecorderState.Recording(findId, 0, 0f)
        return startResult
    }

    override fun stopRecording() { stops++; recorder.value = RecorderState.Idle }

    override fun cancelRecording() { cancels++; recorder.value = RecorderState.Idle }

    override suspend fun play(note: VoiceNote): Boolean {
        played += note.id
        if (playResult) playback.value = PlaybackState(note.id, true, 0, note.durationMs)
        return playResult
    }

    override fun pause() { pauses++; playback.value = playback.value.copy(playing = false) }
    override fun seek(positionMs: Long) { seeks += positionMs }
    override fun stopPlayback() { playbackStops++; playback.value = PlaybackState() }
    override suspend fun transcribe(note: VoiceNote, locale: Locale): Result<String> = transcript
}
