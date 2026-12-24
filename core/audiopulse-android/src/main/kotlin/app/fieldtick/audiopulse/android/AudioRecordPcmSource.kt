package app.fieldtick.audiopulse.android

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.AudioTimestamp
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.Process
import androidx.annotation.RequiresPermission
import androidx.core.content.ContextCompat
import app.fieldtick.audiopulse.InputMode
import app.fieldtick.audiopulse.PcmBlock
import app.fieldtick.audiopulse.PcmSource
import app.fieldtick.audiopulse.PcmSourceEvent
import kotlin.math.max

/**
 * Captures mono PCM with `AudioRecord` on a dedicated high-priority thread.
 *
 * - **Audio source:** `UNPROCESSED` when the device declares it (no AGC, no high-pass, no noise
 *   suppression; CDD 5.11), else `VOICE_RECOGNITION` (AGC and noise reduction off by default,
 *   CDD 5.4.2). Never `MIC`/`DEFAULT`: their processing eats clicks.
 * - **Device:** `setPreferredDevice` to the picked input (USB-C adapter, wired headset); if the
 *   system later routes elsewhere, or the device is unplugged, the source reports
 *   [PcmSourceEvent.Lost] so a wired session never silently falls back to the phone's microphone.
 * - **Rate:** the first of [SampleRatePlanner.candidates] the platform accepts; the actual rate is
 *   [sampleRate].
 * - **Encoding:** float; 16-bit PCM if float is refused.
 * - **Overruns:** detected from `AudioRecord.getTimestamp` (frames captured vs. read) and reported as
 *   [PcmBlock.lostFrames].
 * - **Silencing:** the platform's "client silenced" flag (mic privacy toggle, concurrent capture) is
 *   forwarded as [PcmSourceEvent.Silenced]; the samples are zeros then, which the processor's silence
 *   detector also catches.
 *
 * Needs `RECORD_AUDIO` granted and, for capture in the background, a foreground service of type
 * `microphone` started while the app is in the foreground (Android 14+).
 */
class AudioRecordPcmSource(
    context: Context,
    private val mode: InputMode,
    /** The picked input; null = system default (built-in microphone). */
    private val device: AudioDeviceInfo?,
    /** Read size, ms of audio per block. */
    private val blockMs: Int = 10,
) : PcmSource {
    private val app = context.applicationContext
    private val am = app.getSystemService(AudioManager::class.java)
    private val unprocessed = am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED)?.toBoolean() == true
    private val audioSource = if (unprocessed) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION
    private val kind = device?.let { AudioInputDevices.kindOf(it.type) } ?: InputKind.BUILT_IN_MIC

    @Volatile private var record: AudioRecord? = null
    @Volatile private var thread: Thread? = null
    @Volatile private var running = false
    @Volatile private var actualRate = 0
    @Volatile private var floatEncoding = true
    @Volatile private var requestedRate = 0
    private var events: (PcmSourceEvent) -> Unit = {}
    private val handler = Handler(Looper.getMainLooper())
    private var deviceCallback: AudioDeviceCallback? = null
    private var recordingCallback: AudioManager.AudioRecordingCallback? = null
    private val ts = AudioTimestamp()
    @Volatile private var lastTsFrame = 0L
    @Volatile private var lastTsNanos = 0L

    override val sampleRate: Int get() = actualRate.takeIf { it > 0 } ?: SampleRatePlanner.candidates(mode, device?.sampleRates?.toList().orEmpty()).first()
    override val inputName: String get() = device?.productName?.toString()?.takeIf { it.isNotBlank() && kind != InputKind.BUILT_IN_MIC } ?: kind.key
    override val inputKey: String get() = device?.let(AudioInputDevices::stableDeviceKey) ?: kind.key
    override val details: Map<String, String>
        get() = mapOf(
            "audio_source" to if (unprocessed) "UNPROCESSED" else "VOICE_RECOGNITION",
            "requested_rate" to "$requestedRate",
            "actual_rate" to "$actualRate",
            "device_rates" to (device?.sampleRates?.joinToString().takeUnless { it.isNullOrEmpty() } ?: "any"),
            "encoding" to if (floatEncoding) "float" else "pcm16",
        )

    override fun frameAt(monotonicNanos: Long): Long? {
        if (lastTsNanos == 0L || actualRate == 0) return null
        return lastTsFrame + (monotonicNanos - lastTsNanos) * actualRate / 1_000_000_000L
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    override fun start(sink: (PcmBlock) -> Unit, events: (PcmSourceEvent) -> Unit) {
        this.events = events
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            events(PcmSourceEvent.Lost("microphone permission not granted")); return
        }
        val rec = open() ?: run { events(PcmSourceEvent.Lost("the input refused every sample rate")); return }
        record = rec
        device?.let { rec.preferredDevice = it }
        watchRouting(rec)
        try {
            rec.startRecording()
        } catch (e: IllegalStateException) {
            events(PcmSourceEvent.Lost("could not start recording: ${e.message}")); rec.release(); record = null; return
        }
        val routed = runCatching { rec.routedDevice }.getOrNull()
        if (device != null && (routed == null || routed.id != device.id)) {
            events(PcmSourceEvent.Lost("the system moved capture away from $inputName"))
            runCatching { rec.stop() }
            rec.release()
            record = null
            return
        }
        running = true
        thread = Thread({ loop(rec, sink) }, "FieldTick-audio-in").apply { start() }
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    private fun open(): AudioRecord? {
        for (rate in SampleRatePlanner.candidates(mode, device?.sampleRates?.toList().orEmpty())) {
            for (enc in listOf(AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_16BIT)) {
                val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, enc)
                if (min <= 0) continue
                val bytesPerFrame = if (enc == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
                val rec = runCatching {
                    AudioRecord.Builder()
                        .setAudioSource(audioSource)
                        .setAudioFormat(AudioFormat.Builder().setEncoding(enc).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                        // ≥ 200 ms of buffer: the reader thread may be descheduled for a while.
                        .setBufferSizeInBytes(max(min * 4, rate / 5 * bytesPerFrame))
                        .build()
                }.getOrNull() ?: continue
                if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); continue }
                requestedRate = rate
                actualRate = rec.sampleRate
                floatEncoding = enc == AudioFormat.ENCODING_PCM_FLOAT
                return rec
            }
        }
        return null
    }

    private fun loop(rec: AudioRecord, sink: (PcmBlock) -> Unit) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val n = max(64, actualRate * blockMs / 1000)
        val f = FloatArray(n)
        val s = ShortArray(n)
        val capacity = rec.bufferSizeInFrames.toLong()
        var frame = 0L
        var lost = 0L
        while (running) {
            val got = if (floatEncoding) rec.read(f, 0, n, AudioRecord.READ_BLOCKING)
            else rec.read(s, 0, n, AudioRecord.READ_BLOCKING).also { k -> for (i in 0 until max(0, k)) f[i] = s[i] / 32768f }
            if (got < 0) {
                if (running) events(PcmSourceEvent.Lost(if (got == AudioRecord.ERROR_DEAD_OBJECT) "audio input died" else "read error $got"))
                break
            }
            if (got == 0) continue
            sink(PcmBlock(f, got, frame, lostFrames = lost))
            frame += got + lost
            lost = 0
            if (rec.getTimestamp(ts, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) {
                lastTsFrame = ts.framePosition
                lastTsNanos = ts.nanoTime
                // Frames the device captured that we haven't read, beyond what the buffer can hold, were lost.
                val behind = ts.framePosition - frame
                if (behind > capacity) lost = behind - capacity
            }
        }
    }

    private fun watchRouting(rec: AudioRecord) {
        val picked = device ?: return
        deviceCallback = object : AudioDeviceCallback() {
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                if (removedDevices.any { it.id == picked.id }) events(PcmSourceEvent.Lost("${inputName} was unplugged"))
            }
        }.also { am.registerAudioDeviceCallback(it, handler) }
        rec.addOnRoutingChangedListener({ r ->
            val routed = r.routedDevice
            if (routed == null || routed.id != picked.id) {
                events(PcmSourceEvent.RouteChanged(routed?.productName?.toString() ?: "system default"))
                events(PcmSourceEvent.Lost("the system moved capture away from ${inputName}"))
            }
        }, handler)
        recordingCallback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                val mine = configs.firstOrNull { it.clientAudioSessionId == rec.audioSessionId } ?: return
                events(PcmSourceEvent.Silenced(mine.isClientSilenced))
            }
        }.also { am.registerAudioRecordingCallback(it, handler) }
    }

    override fun stop() {
        running = false
        deviceCallback?.let { am.unregisterAudioDeviceCallback(it) }
        recordingCallback?.let { am.unregisterAudioRecordingCallback(it) }
        deviceCallback = null; recordingCallback = null
        val rec = record ?: return
        record = null
        runCatching { rec.stop() }
        thread?.takeIf { it !== Thread.currentThread() }?.join(500)
        thread = null
        rec.release()
    }
}
