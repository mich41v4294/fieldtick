package app.fieldtick.voice

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Why a transcription produced no text. */
enum class TranscribeFailure { UNAVAILABLE, NO_SPEECH, LANGUAGE_UNAVAILABLE, FAILED }

/**
 * Turns a stored voice note into text **on the device only**.
 *
 * Android's on-device recognizer ([SpeechRecognizer.createOnDeviceSpeechRecognizer], API 31+) is the only recognizer
 * ever created here: the network-backed one is never used, so the recording never leaves the phone. Feeding a file
 * (instead of the live microphone) needs `EXTRA_AUDIO_SOURCE` (API 33+), so on older versions, and when the system has
 * no on-device recognizer, [isAvailable] is false and the UI hides the action.
 */
class OnDeviceTranscriber(context: Context) {
    private val appContext = context.applicationContext

    fun isAvailable(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext) }.getOrDefault(false)

    /** The recognised text, or the reason there is none. */
    suspend fun transcribe(audio: File, locale: Locale = Locale.getDefault()): Result<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !isAvailable()) return Result.failure(TranscribeException(TranscribeFailure.UNAVAILABLE))
        val pcm = File(appContext.cacheDir, "transcribe-${System.nanoTime()}.pcm")
        return try {
            val format = withContext(Dispatchers.IO) { decodeToPcm(audio, pcm) }
                ?: return Result.failure(TranscribeException(TranscribeFailure.FAILED))
            withContext(Dispatchers.Main) {
                withTimeout(TIMEOUT_MS) { recognize(pcm, format, locale) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e as? TranscribeException ?: TranscribeException(TranscribeFailure.FAILED, e))
        } finally {
            pcm.delete()
        }
    }

    private class PcmFormat(val sampleRate: Int, val channels: Int)

    /** Decodes [audio] (AAC in MP4) to raw 16-bit PCM in [out]. Returns the PCM format, or null when nothing decoded. */
    private fun decodeToPcm(audio: File, out: File): PcmFormat? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(audio.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            extractor.selectTrack(track)
            val inFormat = extractor.getTrackFormat(track)
            codec = MediaCodec.createDecoderByType(inFormat.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(inFormat, null, null, 0)
            codec.start()
            var rate = inFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = inFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var written = 0L
            FileOutputStream(out).use { sink ->
                while (true) {
                    if (!inputDone) {
                        val i = codec.dequeueInputBuffer(DEQUEUE_US)
                        if (i >= 0) {
                            val buf = codec.getInputBuffer(i)!!
                            val n = extractor.readSampleData(buf, 0)
                            if (n < 0) {
                                codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val o = codec.dequeueOutputBuffer(info, DEQUEUE_US)
                    when {
                        o >= 0 -> {
                            val buf = codec.getOutputBuffer(o)!!
                            val bytes = ByteArray(info.size)
                            buf.position(info.offset)
                            buf.get(bytes)
                            sink.write(bytes)
                            written += bytes.size
                            codec.releaseOutputBuffer(o, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                        }
                        o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val f = codec.outputFormat
                            rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    }
                }
            }
            return if (written > 0) PcmFormat(rate, channels) else null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    /** Must run on the main thread (SpeechRecognizer requirement). */
    @androidx.annotation.RequiresApi(33)
    private suspend fun recognize(pcm: File, format: PcmFormat, locale: Locale): Result<String> =
        suspendCancellableCoroutine { cont ->
            val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
            val fd = ParcelFileDescriptor.open(pcm, ParcelFileDescriptor.MODE_READ_ONLY)
            fun finish(result: Result<String>) {
                if (!cont.isActive) return
                runCatching { recognizer.destroy() }
                runCatching { fd.close() }
                cont.resume(result)
            }
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle?) {
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                    finish(if (text.isEmpty()) Result.failure(TranscribeException(TranscribeFailure.NO_SPEECH)) else Result.success(text))
                }

                override fun onError(error: Int) {
                    val why = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> TranscribeFailure.NO_SPEECH
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> TranscribeFailure.LANGUAGE_UNAVAILABLE
                        else -> TranscribeFailure.FAILED
                    }
                    finish(Result.failure(TranscribeException(why)))
                }

                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            cont.invokeOnCancellation {
                runCatching { recognizer.cancel() }
                runCatching { recognizer.destroy() }
                runCatching { fd.close() }
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale.toLanguageTag())
                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, fd)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, format.channels)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, format.sampleRate)
            recognizer.startListening(intent)
        }

    private companion object {
        const val DEQUEUE_US = 10_000L
        const val TIMEOUT_MS = 120_000L
    }
}

class TranscribeException(val reason: TranscribeFailure, cause: Throwable? = null) : Exception(reason.name, cause)
