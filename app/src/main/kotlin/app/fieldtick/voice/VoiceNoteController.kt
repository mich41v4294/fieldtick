package app.fieldtick.voice

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.SystemClock
import app.fieldtick.data.FieldTickData
import app.fieldtick.data.db.VoiceNote
import app.fieldtick.data.storage.FileStore
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** What the records and Live screens need from voice notes. Implemented by [VoiceNoteController]; faked in tests. */
interface VoiceControls {
    val recorder: StateFlow<RecorderState>
    val playback: StateFlow<PlaybackState>
    val events: SharedFlow<RecorderEvent>

    /** True while an audio-input detector uses the microphone for its pulses (a recording would corrupt them). */
    val microphoneBusy: Flow<Boolean>

    /** On-device speech recognition exists on this phone. */
    val canTranscribe: Boolean

    suspend fun startRecording(findId: Long): VoiceStartError?
    fun stopRecording()

    /** Ends the running take and throws it away (Undo on the quick-capture panel). No-op when idle. */
    fun cancelRecording()
    suspend fun play(note: VoiceNote): Boolean
    fun pause()
    fun seek(positionMs: Long)
    fun stopPlayback()

    /** The text of [note], recognised on this device. */
    suspend fun transcribe(note: VoiceNote, locale: Locale = Locale.getDefault()): Result<String>
}

/**
 * One per process: owns the microphone recording and the playback so a take survives screen changes (the sheet after
 * "Mark find" and the find screen share it). While a note is recorded or played, the app's ticks and routine speech
 * are held back; alarms are not.
 *
 * Recording only works while the app is visible (Android silences background microphone use): when the last activity
 * stops, a running recording is saved as it is and playback is paused.
 */
class VoiceNoteController(
    app: Application,
    private val scope: CoroutineScope,
    private val data: suspend () -> FieldTickData,
    private val setHold: (Boolean) -> Unit,
    override val microphoneBusy: Flow<Boolean>,
    private val busyNow: () -> Boolean,
    private val transcriber: OnDeviceTranscriber = OnDeviceTranscriber(app),
) : VoiceControls {
    private var recordHold = false
    private var playHold = false

    @Volatile private var files: FileStore? = null

    private fun applyHold() = setHold(recordHold || playHold)

    private val recorderImpl = VoiceNoteRecorder(
        scope = scope,
        newCapture = { MediaRecorderCapture(app) },
        newFile = { checkNotNull(files) { "voice store not ready" }.newVoiceNoteFile() },
        commit = { findId, audio, durationMs -> data().voiceNotes.add(findId, audio, durationMs)?.id },
        hold = { on -> recordHold = on; applyHold() },
        clockMs = SystemClock::elapsedRealtime,
    )

    private val player = VoiceNotePlayer(app, scope) { on -> playHold = on; applyHold() }

    override val recorder: StateFlow<RecorderState> get() = recorderImpl.state
    override val playback: StateFlow<PlaybackState> get() = player.state
    override val events: SharedFlow<RecorderEvent> get() = recorderImpl.events
    override val canTranscribe: Boolean get() = transcriber.isAvailable()

    init {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            private var started = 0
            override fun onActivityStarted(activity: Activity) { started++ }
            override fun onActivityStopped(activity: Activity) {
                started = (started - 1).coerceAtLeast(0)
                if (started == 0) {
                    recorderImpl.stop()
                    player.pause()
                }
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    override suspend fun startRecording(findId: Long): VoiceStartError? {
        if (busyNow()) return VoiceStartError.MICROPHONE_IN_USE
        files = data().files
        // Playback first: it releases its hold, then the recording takes its own.
        player.stop()
        return recorderImpl.start(findId)
    }

    override fun stopRecording() = recorderImpl.stop()
    override fun cancelRecording() = recorderImpl.cancel()

    override suspend fun play(note: VoiceNote): Boolean {
        if (recorderImpl.isRecording) return false
        val d = data()
        val file = d.voiceNotes.file(note) ?: return false
        return player.play(note.id, file, note.durationMs)
    }

    override fun pause() = player.pause()
    override fun seek(positionMs: Long) = player.seekTo(positionMs)
    override fun stopPlayback() = player.stop()

    override suspend fun transcribe(note: VoiceNote, locale: Locale): Result<String> {
        val file = data().voiceNotes.file(note) ?: return Result.failure(TranscribeException(TranscribeFailure.FAILED))
        return transcriber.transcribe(file, locale)
    }
}
