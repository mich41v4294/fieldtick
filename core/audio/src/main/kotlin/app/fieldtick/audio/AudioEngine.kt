package app.fieldtick.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import app.fieldtick.audio.synth.Earcon
import app.fieldtick.audio.synth.SonificationSynth
import app.fieldtick.model.SoundMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.random.Random

/** Where the continuous tick stream is currently heard. */
enum class OutputRoute { NONE, SPEAKER, BLUETOOTH, BLE_AUDIO, WIRED, USB, HEARING_AID, OTHER }

/**
 * Observable engine state.
 * @property running the render thread is running and the track is playing.
 * @property route current output route of the tick stream.
 * @property headsetConnected some headset-type output exists.
 * @property ticksSuspended ticks/tones are paused because the headset went away (see
 *   [AudioEngine.suspendTicksWhenHeadsetLost]); earcons still play.
 * @property muted the user muted ticks/tones.
 * @property underruns AudioTrack underrun count since start (diagnostics).
 */
data class AudioEngineState(
    val running: Boolean = false,
    val route: OutputRoute = OutputRoute.NONE,
    val headsetConnected: Boolean = false,
    val ticksSuspended: Boolean = false,
    val muted: Boolean = false,
    val sampleRate: Int = 0,
    val underruns: Int = 0,
)

/**
 * Android audio output for [SonificationSynth]: one continuously running, low-latency
 * [AudioTrack] fed by a high-priority render thread.
 *
 * ## Design
 * - **Always playing.** Between ticks the thread writes zeros; the track is never paused,
 *   stopped or volume-muted while the engine runs. Bluetooth earbuds therefore never enter
 *   their idle state and clip the first tick. It also keeps this app the most recent *active
 *   player*, which is what routes earbud buttons to our MediaSession
 *   ([HeadsetButtonController]).
 * - **No audio focus.** The track mixes with music. It is never ducked or faded by the system
 *   (those apply only to focus holders), and the synth ducks itself while speech plays.
 * - **Usage.** Default `USAGE_MEDIA`/`CONTENT_TYPE_SONIFICATION`. The originally planned
 *   `USAGE_ASSISTANCE_SONIFICATION` maps to `STREAM_SYSTEM`, which on phones is aliased to the
 *   ring stream and **muted whenever the phone is on vibrate/silent** (AudioService
 *   `STREAM_VOLUME_ALIAS_VOICE`, `MODE_RINGER_STREAMS_AFFECTED`). A prospector with the phone
 *   on vibrate in a pocket would hear nothing. `USAGE_MEDIA` follows the earbud/media volume
 *   and ignores the ringer mode. The usage is a constructor parameter for experimentation.
 * - **Device changes.** An [AudioDeviceCallback] tracks headsets. If the last headset goes
 *   away while the engine runs, ticks and tones are suspended rather than suddenly blaring
 *   from the speaker in a pocket ([suspendTicksWhenHeadsetLost]); they resume when a headset
 *   returns. Earcons (alarms) keep playing on whatever output is left. If the track dies
 *   (`ERROR_DEAD_OBJECT`, e.g. audio server restart), it is rebuilt.
 * - **Phone-speaker alarms.** [playEarcon] with `alsoOnSpeaker = true` plays the earcon a second
 *   time through a short-lived `USAGE_ALARM` track pinned to the built-in speaker (alarm
 *   volume, works in DND "alarms only"). When the main stream is itself on the speaker (no
 *   earbuds) the earcon plays **only** on that alarm track: the main stream is at the speaker's
 *   media volume, which may be low or zero, and "alarms on the phone speaker" promises alarm
 *   volume. If the alarm track can't be created, the main stream plays it as before.
 *
 * ## Threading
 * All public methods are thread-safe. Parameter calls only enqueue commands for the synth.
 * [start]/[stop]/[release] are serialised by an internal lock. The track is owned by the
 * render thread; device callbacks run on an internal handler thread.
 *
 * ## Lifecycle
 * [start] when a survey session begins (from the foreground service), [stop] when it ends,
 * [release] when the owner is destroyed. After [release] the instance can't be restarted.
 */
class AudioEngine(
    context: Context,
    private val tickUsage: Int = AudioAttributes.USAGE_MEDIA,
    /** Suspend ticks/tones (not earcons) when the last headset disconnects mid-session. */
    @Volatile var suspendTicksWhenHeadsetLost: Boolean = true,
    random: Random = Random.Default,
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)

    /** Output sample rate (the device's native rate, so the fast mixer path can be used). */
    val sampleRate: Int = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
        ?.toIntOrNull()?.takeIf { it in 8_000..192_000 } ?: 48_000
    private val framesPerBurst: Int = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)
        ?.toIntOrNull()?.takeIf { it in 16..8_192 } ?: 240

    /** The synthesiser; exposed for diagnostics (divider, tick counts). */
    val synth = SonificationSynth(sampleRate, random)

    private val _state = MutableStateFlow(AudioEngineState(sampleRate = sampleRate))
    val state: StateFlow<AudioEngineState> = _state.asStateFlow()

    private val lock = Any()
    private var renderThread: Thread? = null
    @Volatile private var running = false
    /** Incremented on every start/stop; a render thread exits as soon as its token is stale. */
    @Volatile private var renderGeneration = 0
    /** The render thread's current track, so [stop] can unblock a pending blocking write. */
    @Volatile private var currentTrack: AudioTrack? = null
    private val muteLock = Any()
    @Volatile private var recreateTrack = false
    @Volatile private var released = false
    @Volatile private var userMuted = false
    @Volatile private var headsetLost = false
    @Volatile private var ticksDeferred = false
    @Volatile private var voiceHold = false
    private var callbackThread: HandlerThread? = null
    private var callbackHandler: Handler? = null
    private var alarmTrack: AudioTrack? = null

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = onDevicesChanged()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = onDevicesChanged()
    }

    private val routingListener = AudioRouting.OnRoutingChangedListener { router ->
        _state.update { it.copy(route = routeOf(router.routedDevice)) }
    }

    // ---- lifecycle -------------------------------------------------------------------------

    /** Starts the output (idempotent). Call from the foreground service. */
    fun start(): Unit = synchronized(lock) {
        check(!released) { "released" }
        if (running) return
        running = true
        val ht = HandlerThread("FieldTickAudioCb").also { it.start() }
        callbackThread = ht
        callbackHandler = Handler(ht.looper)
        audioManager.registerAudioDeviceCallback(deviceCallback, callbackHandler)
        headsetLost = false
        _state.update { it.copy(headsetConnected = hasHeadset(), ticksSuspended = false) }
        applyMute()
        // Nothing queued while stopped may play in a burst now.
        synth.discardPendingInput()
        val gen = ++renderGeneration
        renderThread = Thread({ renderLoop(gen) }, "FieldTickAudio").also { it.start() }
    }

    /** Stops output and releases the track (idempotent). Scheduled ticks are dropped. */
    fun stop(): Unit = synchronized(lock) {
        if (!running) return
        running = false
        renderGeneration++
        // A blocking write() isn't interruptible; pausing the track makes it return.
        try { currentTrack?.pause() } catch (_: IllegalStateException) {}
        renderThread?.let { t ->
            t.interrupt()
            try { t.join(2_000) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        }
        renderThread = null
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
        releaseAlarmTrack()
        callbackThread?.quitSafely()
        callbackThread = null
        callbackHandler = null
        synth.reset()
        _state.update { it.copy(running = false, route = OutputRoute.NONE) }
    }

    /** Stops and frees everything. The engine can't be used afterwards. */
    fun release() {
        stop()
        released = true
    }

    // ---- control (any thread) --------------------------------------------------------------

    fun setMode(mode: SoundMode) = synth.setMode(mode)

    /** Tick/tone volume 0..1 (relative to the media volume). */
    fun setVolume(volume: Float) = synth.setVolume(volume)

    /** Feeds a reading to the synth; see [SonificationSynth.update]. */
    fun update(rateCps: Double, countsInInterval: Long?, intensity: Double, intervalMs: Long) =
        synth.update(rateCps, countsInInterval, intensity, intervalMs)

    /** Ducks ticks/tones while speech plays. */
    fun setDucked(ducked: Boolean) = synth.setDucked(ducked)

    /**
     * Silences ticks/tones because another device (the watch speaker) plays them; earcons still play. Not the
     * user's mute: [AudioEngineState.muted] is unaffected. Idempotent and cheap (call per reading).
     */
    fun setTicksDeferred(deferred: Boolean) {
        if (deferred == ticksDeferred) return
        ticksDeferred = deferred
        applyMute()
    }

    /**
     * Silences ticks/tones while the app records or plays a voice note (the microphone would pick them up). Not the
     * user's mute: [AudioEngineState.muted] is unaffected. Alarms use their own track and still sound.
     */
    fun setVoiceNoteHold(hold: Boolean) {
        if (hold == voiceHold) return
        voiceHold = hold
        applyMute()
    }

    /** Mutes ticks and tones (earcons still play). */
    fun mute() { userMuted = true; applyMute() }

    fun unmute() { userMuted = false; applyMute() }

    val isMuted: Boolean get() = userMuted

    /**
     * Plays an earcon in the main stream; with [alsoOnSpeaker], also through the built-in
     * speaker at alarm volume (skipped when the main stream is already on the speaker).
     */
    fun playEarcon(kind: Earcon, alsoOnSpeaker: Boolean = false) {
        if (alsoOnSpeaker && running) {
            val onSpeaker = _state.value.route == OutputRoute.SPEAKER
            // Main stream already on the speaker: alarm volume instead of (not on top of) media volume.
            if (playOnSpeaker(kind) && onSpeaker) return
        }
        synth.playEarcon(kind)
    }

    /** Duration of [kind] in ms (to sequence speech after it). */
    fun earconDurationMs(kind: Earcon): Long = synth.earconDurationMs(kind)

    // ---- internals -------------------------------------------------------------------------

    private fun applyMute() = synchronized(muteLock) {
        // Locked so that concurrent callers can't enqueue mute commands out of order.
        val suspended = headsetLost && suspendTicksWhenHeadsetLost
        synth.setMuted(userMuted || suspended || ticksDeferred || voiceHold)
        _state.update { it.copy(muted = userMuted, ticksSuspended = suspended) }
    }

    private fun onDevicesChanged() {
        val has = hasHeadset()
        val had = _state.value.headsetConnected
        if (had && !has) headsetLost = true
        if (has) headsetLost = false
        _state.update { it.copy(headsetConnected = has) }
        applyMute()
    }

    private fun hasHeadset(): Boolean =
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { isHeadset(it.type) }

    /**
     * The render thread. A crash (any throwable but the stop interrupt) releases the track and restarts rendering
     * after a short backoff, within a [RenderRestartBudget]: otherwise one bad write would leave the ticks (and
     * the earcons) dead for the rest of the survey while everything else looks started. When the budget is
     * spent the state reports `running = false` (the app surfaces that as "audio off").
     */
    private fun renderLoop(gen: Int) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val budget = RenderRestartBudget()
        while (running && gen == renderGeneration) {
            val crash = renderUntilStopped(gen) ?: return
            Log.e(TAG, "render thread crashed", crash)
            val wait = budget.onCrash(android.os.SystemClock.elapsedRealtime())
            if (wait == null) {
                Log.e(TAG, "render thread crashed too often; audio output stays off")
                return
            }
            try {
                Thread.sleep(wait)
            } catch (_: InterruptedException) {
                return
            }
            if (running && gen == renderGeneration) Log.w(TAG, "restarting the render thread loop")
        }
    }

    /** Renders until stopped (returns null) or until something throws (returns it). Always releases the track. */
    private fun renderUntilStopped(gen: Int): Throwable? {
        val block = blockFrames()
        val buf = FloatArray(block)
        var track: AudioTrack? = null
        try {
            while (running && gen == renderGeneration) {
                if (track == null || recreateTrack) {
                    track?.let { releaseTrack(it) }
                    track = null
                    currentTrack = null
                    recreateTrack = false
                    track = createTrack(block)
                    currentTrack = track
                    if (track == null) {
                        Thread.sleep(RETRY_MS)
                        continue
                    }
                    _state.update { it.copy(running = true, route = routeOf(track.routedDevice)) }
                }
                synth.render(buf, 0, block)
                val written = track.write(buf, 0, block, AudioTrack.WRITE_BLOCKING)
                if (written < 0) {
                    Log.w(TAG, "AudioTrack.write error $written; rebuilding track")
                    recreateTrack = true
                    if (written != AudioTrack.ERROR_DEAD_OBJECT) Thread.sleep(RETRY_MS)
                } else {
                    val u = track.underrunCount
                    if (u != _state.value.underruns) _state.update { it.copy(underruns = u) }
                }
            }
            return null
        } catch (_: InterruptedException) {
            return null // stop() requested
        } catch (t: Throwable) {
            return t
        } finally {
            currentTrack = null
            track?.let { runCatching { releaseTrack(it) } }
            if (gen == renderGeneration) _state.update { it.copy(running = false) }
        }
    }

    private fun blockFrames(): Int {
        // ~5 ms, rounded up to whole bursts so the fast mixer is fed evenly.
        val target = sampleRate / 200
        val bursts = maxOf(1, (target + framesPerBurst - 1) / framesPerBurst)
        return bursts * framesPerBurst
    }

    private fun createTrack(block: Int): AudioTrack? = try {
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val minBytes = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        // About 40 ms of buffer: robust against scheduling hiccups with the screen off, while
        // still far below Bluetooth's own 150–250 ms.
        val bytes = maxOf(minBytes, block * 4 * 4, sampleRate / 25 * 4)
        AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(tickUsage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            .setAudioFormat(format)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setBufferSizeInBytes(bytes)
            .build()
            .also { t ->
                if (t.state != AudioTrack.STATE_INITIALIZED) {
                    t.release()
                    throw IllegalStateException("AudioTrack not initialised")
                }
                t.addOnRoutingChangedListener(routingListener, callbackHandler)
                t.play()
            }
    } catch (e: Exception) {
        Log.w(TAG, "AudioTrack creation failed", e)
        null
    }

    private fun releaseTrack(t: AudioTrack) {
        try {
            t.removeOnRoutingChangedListener(routingListener)
            t.pause()
            t.flush()
            t.stop()
        } catch (_: IllegalStateException) {
        } finally {
            t.release()
        }
    }

    /** Plays [kind] on a `USAGE_ALARM` track pinned to the built-in speaker. Returns true if it started. */
    private fun playOnSpeaker(kind: Earcon): Boolean = synchronized(lock) {
        if (!running) return false // stop() won the race; nothing would release the track
        val speaker = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER } ?: return false
        releaseAlarmTrack()
        val pcm = synth.earconPcm(kind)
        try {
            val t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(pcm.size * 4)
                .build()
            if (t.state == AudioTrack.STATE_NO_STATIC_DATA || t.state == AudioTrack.STATE_INITIALIZED) {
                t.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
                t.setPreferredDevice(speaker)
                t.play()
                alarmTrack = t
                // Released after it finished, or by stop() if that comes first.
                val delay = pcm.size * 1000L / sampleRate + 300
                callbackHandler?.postDelayed({ synchronized(lock) { if (alarmTrack === t) releaseAlarmTrack() } }, delay)
                true
            } else {
                t.release()
                false
            }
        } catch (e: Exception) {
            Log.w(TAG, "speaker alarm failed", e)
            false
        }
    }

    private fun releaseAlarmTrack() {
        alarmTrack?.let {
            try { it.stop() } catch (_: IllegalStateException) {}
            it.release()
        }
        alarmTrack = null
    }

    companion object {
        private const val TAG = "FieldTickAudio"
        private const val RETRY_MS = 500L

        /** True for output device types the user wears (headphones, earbuds, hearing aids). */
        fun isHeadset(type: Int): Boolean = type in HEADSET_TYPES

        private val HEADSET_TYPES = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_HEARING_AID,
        )

        /** Maps a routed device to an [OutputRoute]. */
        fun routeOf(d: AudioDeviceInfo?): OutputRoute = if (d == null) OutputRoute.NONE else routeOfType(d.type)

        private fun routeOfType(type: Int): OutputRoute = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> OutputRoute.SPEAKER
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> OutputRoute.BLUETOOTH
            AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> OutputRoute.BLE_AUDIO
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> OutputRoute.WIRED
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> OutputRoute.USB
            AudioDeviceInfo.TYPE_HEARING_AID -> OutputRoute.HEARING_AID
            else -> OutputRoute.OTHER
        }
    }
}
