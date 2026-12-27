package app.fieldtick.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Build
import java.io.File

/**
 * [AudioCapture] over [MediaRecorder]: mono AAC in an MPEG-4 container (`.m4a`) at speech quality (16 kHz, 32 kbit/s,
 * about 0.25 MB per minute). No location is ever written into the file.
 *
 * The capture holds transient audio focus while it runs, so music apps pause instead of ending up in the recording,
 * and ends the take when focus is lost for good (a phone call, an alarm clock, another recorder).
 */
class MediaRecorderCapture(
    context: Context,
    private val maxMs: Long = VoiceNoteRecorder.MAX_MS,
) : AudioCapture {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private var recorder: MediaRecorder? = null
    private var focus: AudioFocusRequest? = null
    @Volatile private var listener: AudioCapture.Listener? = null

    override fun setListener(listener: AudioCapture.Listener?) {
        this.listener = listener
    }

    override fun start(file: File) {
        file.parentFile?.mkdirs()
        requestFocus()
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(appContext) else @Suppress("DEPRECATION") MediaRecorder()
        recorder = r
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(SAMPLE_RATE)
            r.setAudioEncodingBitRate(BIT_RATE)
            r.setMaxDuration(maxMs.toInt() + LIMIT_SLACK_MS)
            r.setOutputFile(file.absolutePath)
            r.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) listener?.onLimit()
            }
            r.setOnErrorListener { _, _, _ -> listener?.onInterrupted() }
            r.prepare()
            r.start()
        } catch (e: Throwable) {
            release()
            throw e
        }
    }

    override fun stop() {
        recorder?.stop()
    }

    override fun release() {
        recorder?.let { r ->
            runCatching { r.reset() }
            runCatching { r.release() }
        }
        recorder = null
        focus?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
        focus = null
    }

    override fun amplitude(): Int = runCatching { recorder?.maxAmplitude ?: 0 }.getOrDefault(0)

    private fun requestFocus() {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    listener?.onInterrupted()
                }
            }
            .build()
        // A refused request (an active call) must not block a note: the recording then simply shares the microphone.
        if (audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) focus = request
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val BIT_RATE = 32_000

        /** The encoder limit sits just above ours so the app's own timer ends the take first. */
        private const val LIMIT_SLACK_MS = 1_000
    }
}
