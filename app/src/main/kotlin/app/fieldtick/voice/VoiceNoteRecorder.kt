package app.fieldtick.voice

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Why a recording could not be started. */
enum class VoiceStartError { BUSY, MICROPHONE_IN_USE, FAILED }

/** The microphone side of a recording: a thin port over `MediaRecorder` so the state machine is testable. */
interface AudioCapture {
    /** Called on an arbitrary thread when the capture ended by itself (limit reached) or was interrupted. */
    fun setListener(listener: Listener?)

    /** Starts writing to [file]. Throws when the microphone cannot be opened. */
    fun start(file: File)

    /** Finalises [start]'s file. Throws when nothing usable was recorded. */
    fun stop()

    /** Frees everything; safe to call more than once and after a failed [start]. */
    fun release()

    /** Peak amplitude since the last call, 0..32767. */
    fun amplitude(): Int

    interface Listener {
        /** The hard length limit of the encoder was reached. */
        fun onLimit()

        /** Another app took the microphone or a call came in, or the encoder failed. */
        fun onInterrupted()
    }
}

/** What the recorder is doing. */
sealed interface RecorderState {
    data object Idle : RecorderState

    data class Recording(val findId: Long, val elapsedMs: Long, val level: Float) : RecorderState

    /** The recording is closed and being attached to the find. */
    data class Saving(val findId: Long) : RecorderState
}

/** One-shot results for the UI. */
sealed interface RecorderEvent {
    data class Saved(val findId: Long, val noteId: Long, val durationMs: Long, val limitReached: Boolean) : RecorderEvent
    data class TooShort(val findId: Long) : RecorderEvent
    data class Failed(val findId: Long) : RecorderEvent
}

/**
 * Records one voice note at a time and attaches it to a find.
 *
 * - Audio goes to `<name>.part` and is renamed to its final name only when the encoder finished cleanly, so a crash
 *   never leaves a half file under a real name (the orphan cleanup removes stale `.part` files).
 * - [hold] is switched on for the whole recording (the app pauses its ticks and routine speech: the microphone would
 *   record them) and always switched off again, whatever ends the recording.
 * - Stops by itself at [maxMs], when the encoder reports its limit, or when the capture is interrupted (the take
 *   so far is kept). A take shorter than [minMs] is dropped (an accidental tap).
 */
class VoiceNoteRecorder(
    private val scope: CoroutineScope,
    private val newCapture: () -> AudioCapture,
    private val newFile: () -> File,
    private val commit: suspend (findId: Long, audio: File, durationMs: Long) -> Long?,
    private val hold: (Boolean) -> Unit,
    private val clockMs: () -> Long,
    private val maxMs: Long = MAX_MS,
    private val minMs: Long = MIN_MS,
    private val tickMs: Long = TICK_MS,
) {
    private val _state = MutableStateFlow<RecorderState>(RecorderState.Idle)
    val state: StateFlow<RecorderState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<RecorderEvent>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<RecorderEvent> = _events.asSharedFlow()

    private val lock = Any()
    private var capture: AudioCapture? = null
    private var part: File? = null
    private var startedAt = 0L
    private var ticker: Job? = null

    val isRecording: Boolean get() = _state.value is RecorderState.Recording

    /** Starts recording for [findId]. Returns null on success. */
    fun start(findId: Long): VoiceStartError? = synchronized(lock) {
        if (_state.value !is RecorderState.Idle) return VoiceStartError.BUSY
        val target = newFile()
        val partFile = File(target.parentFile, target.name + ".part")
        val c = newCapture()
        hold(true)
        try {
            c.setListener(object : AudioCapture.Listener {
                override fun onLimit() = finish(limit = true)
                override fun onInterrupted() = finish(limit = false)
            })
            c.start(partFile)
        } catch (e: Throwable) {
            runCatching { c.release() }
            partFile.delete()
            hold(false)
            return VoiceStartError.FAILED
        }
        capture = c
        part = partFile
        startedAt = clockMs()
        _state.value = RecorderState.Recording(findId, 0, 0f)
        ticker = scope.launch {
            while (true) {
                delay(tickMs)
                val elapsed = clockMs() - startedAt
                if (elapsed >= maxMs) {
                    finish(limit = true)
                    return@launch
                }
                val level = (runCatching { c.amplitude() }.getOrDefault(0) / 32767f).coerceIn(0f, 1f)
                _state.update { s -> if (s is RecorderState.Recording) s.copy(elapsedMs = elapsed, level = level) else s }
            }
        }
        null
    }

    /** Ends the recording and keeps it (unless it is too short). No-op when idle. */
    fun stop() = finish(limit = false)

    /** Ends the recording and throws the take away. */
    fun cancel() {
        synchronized(lock) {
            if (_state.value !is RecorderState.Recording) return
            runCatching { capture?.stop() }
            part?.delete()
            closeLocked()
            _state.value = RecorderState.Idle
        }
    }

    private fun finish(limit: Boolean) {
        val findId: Long
        val partFile: File
        val duration: Long
        synchronized(lock) {
            val cur = _state.value as? RecorderState.Recording ?: return
            partFile = part ?: return
            findId = cur.findId
            duration = (clockMs() - startedAt).coerceIn(0L, maxMs)
            val ok = try {
                capture?.stop()
                true
            } catch (e: Throwable) {
                false
            }
            closeLocked()
            if (!ok || duration < minMs) {
                partFile.delete()
                _state.value = RecorderState.Idle
                _events.tryEmit(if (ok) RecorderEvent.TooShort(findId) else RecorderEvent.Failed(findId))
                return
            }
            _state.value = RecorderState.Saving(findId)
        }
        scope.launch {
            val final = File(partFile.parentFile, partFile.name.removeSuffix(".part"))
            val noteId = try {
                if (partFile.renameTo(final)) commit(findId, final, duration) else null
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                null
            }
            if (noteId == null) {
                partFile.delete()
                final.delete()
            }
            _state.value = RecorderState.Idle
            _events.tryEmit(
                if (noteId != null) RecorderEvent.Saved(findId, noteId, duration, limitReached = limit) else RecorderEvent.Failed(findId),
            )
        }
    }

    /** Stops the ticker, frees the capture and gives the speakers back; call with [lock] held. */
    private fun closeLocked() {
        ticker?.cancel()
        ticker = null
        capture?.let { c ->
            c.setListener(null)
            runCatching { c.release() }
        }
        capture = null
        part = null
        hold(false)
    }

    companion object {
        const val MAX_MS = 120_000L
        const val MIN_MS = 600L
        const val TICK_MS = 100L
    }
}
