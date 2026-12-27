package app.fieldtick.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Playback of the note [noteId] (null = nothing loaded). */
data class PlaybackState(
    val noteId: Long? = null,
    val playing: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
)

/**
 * Plays one voice note at a time through [MediaPlayer] with transient audio focus. [hold] is on while a note plays so
 * the app's ticks and routine speech do not talk over it (alarms still sound); it is released on pause, end and error.
 */
class VoiceNotePlayer(
    context: Context,
    private val scope: CoroutineScope,
    private val hold: (Boolean) -> Unit,
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private val lock = Any()
    private var player: MediaPlayer? = null
    private var focus: AudioFocusRequest? = null
    private var ticker: Job? = null

    /** Starts (or resumes, when [noteId] is the loaded note) playback. Returns false when the file cannot be played. */
    fun play(noteId: Long, file: File, knownDurationMs: Long): Boolean = synchronized(lock) {
        val current = player
        if (current != null && _state.value.noteId == noteId) return startLocked(current)
        releaseLocked()
        val p = MediaPlayer()
        try {
            p.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            p.setDataSource(file.absolutePath)
            p.prepare()
            p.setOnCompletionListener { onCompleted() }
            p.setOnErrorListener { _, _, _ -> onFailed(); true }
        } catch (e: Throwable) {
            runCatching { p.release() }
            return false
        }
        player = p
        _state.value = PlaybackState(noteId, false, 0, p.duration.toLong().takeIf { it > 0 } ?: knownDurationMs)
        return startLocked(p)
    }

    fun pause() {
        synchronized(lock) {
            val p = player ?: return
            runCatching { if (p.isPlaying) p.pause() }
            _state.value = _state.value.copy(playing = false, positionMs = positionOf(p))
            endPlayLocked()
        }
    }

    fun seekTo(positionMs: Long) {
        synchronized(lock) {
            val p = player ?: return
            val target = positionMs.coerceIn(0L, _state.value.durationMs)
            runCatching { p.seekTo(target.toInt()) }
            _state.value = _state.value.copy(positionMs = target)
        }
    }

    /** Stops and forgets the loaded note (it was deleted, the screen closed, or a recording starts). */
    fun stop() {
        synchronized(lock) { releaseLocked() }
    }

    private fun positionOf(p: MediaPlayer): Long =
        runCatching { p.currentPosition.toLong() }.getOrDefault(_state.value.positionMs)

    private fun startLocked(p: MediaPlayer): Boolean {
        if (focus == null) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setOnAudioFocusChangeListener { change ->
                    if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause()
                }
                .build()
            if (audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) focus = request
        }
        val s = _state.value
        // Pressing Play on a note that ended starts it again from the beginning.
        if (s.durationMs > 0 && s.positionMs >= s.durationMs - 50) runCatching { p.seekTo(0) }
        try {
            p.start()
        } catch (e: Throwable) {
            releaseLocked()
            return false
        }
        hold(true)
        _state.value = _state.value.copy(playing = true, positionMs = positionOf(p))
        ticker?.cancel()
        ticker = scope.launch {
            while (true) {
                delay(TICK_MS)
                synchronized(lock) {
                    val cur = player ?: return@launch
                    if (!_state.value.playing) return@launch
                    _state.value = _state.value.copy(positionMs = positionOf(cur))
                }
            }
        }
        return true
    }

    private fun onCompleted() {
        synchronized(lock) {
            _state.value = _state.value.copy(playing = false, positionMs = _state.value.durationMs)
            endPlayLocked()
        }
    }

    private fun onFailed() {
        synchronized(lock) { releaseLocked() }
    }

    /** Playback paused or ended: the loaded note stays (so Play resumes), focus and the ticks come back. */
    private fun endPlayLocked() {
        ticker?.cancel()
        ticker = null
        focus?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
        focus = null
        hold(false)
    }

    private fun releaseLocked() {
        endPlayLocked()
        player?.let { p ->
            runCatching { p.reset() }
            runCatching { p.release() }
        }
        player = null
        _state.value = PlaybackState()
    }

    private companion object {
        const val TICK_MS = 200L
    }
}
