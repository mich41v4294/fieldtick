package app.fieldtick.wear.audio

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.util.Log
import app.fieldtick.audio.speech.SpeechLanguage
import java.util.Locale

/**
 * Text-to-speech on the watch. Wear OS 4+ ships a system TTS engine (Google's; on Galaxy watches the user can also
 * pick Samsung's), used through the ordinary [TextToSpeech] API.
 *
 * - **Language:** the watch's locale if a phrase table exists *and* the engine has the voice, else English; else
 *   whatever the engine speaks by default. Phrases are always built in [language], never Czech words for an
 *   English voice. Czech/Slovak are not among the 7 voices the Wear OS engine preloads.
 * - **No engine / init failure:** [ready] stays false and the speaker falls back to earcons only.
 * - **Attributes per utterance:** alarms use `USAGE_ALARM` (alarm volume, audible from the background and in
 *   DND "alarms only"), readings `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE` (media volume). The attributes are read
 *   when an utterance is queued, so switching them between `speak` calls is safe.
 * - Alarms flush the queue; readings are dropped while anything is speaking.
 *
 * Thread-safe enough for its single owner ([WatchAudio], under its lock); the init callback only flips flags.
 */
class WatchSpeech(context: Context) {
    @Volatile var ready = false
        private set
    @Volatile var language: SpeechLanguage = SpeechLanguage.EN
        private set
    private var shutDown = false
    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status -> onInit(status) }

    private fun onInit(status: Int) {
        if (shutDown) return
        if (status != TextToSpeech.SUCCESS) {
            Log.w(TAG, "watch TTS unavailable ($status): earcons only")
            return
        }
        language = runCatching { resolveLanguage() }.getOrDefault(SpeechLanguage.EN)
        ready = true
        Log.i(TAG, "watch TTS ready (${tts.defaultEngine}, $language)")
    }

    private fun resolveLanguage(): SpeechLanguage {
        val wanted = SpeechLanguage.forTag(Locale.getDefault().toLanguageTag())
        if (wanted != null && tts.isLanguageAvailable(wanted.locale) >= TextToSpeech.LANG_AVAILABLE &&
            tts.setLanguage(wanted.locale) >= TextToSpeech.LANG_AVAILABLE
        ) return wanted
        listOf(Locale.US, Locale.UK, Locale.ENGLISH).firstOrNull { tts.isLanguageAvailable(it) >= TextToSpeech.LANG_AVAILABLE }
            ?.let { tts.setLanguage(it) }
        return SpeechLanguage.EN
    }

    /** Speaks an alarm phrase now, cutting off anything else. */
    fun speakAlarm(text: (SpeechLanguage) -> String): Boolean = speak(text(language), ALARM, TextToSpeech.QUEUE_FLUSH)

    /** Speaks a reading if nothing else is speaking. */
    fun speakReading(text: (SpeechLanguage) -> String): Boolean {
        if (!ready || tts.isSpeaking) return false
        return speak(text(language), READING, TextToSpeech.QUEUE_ADD)
    }

    fun stopAlarm() {
        if (ready) runCatching { tts.stop() }
    }

    fun shutdown() {
        shutDown = true
        ready = false
        runCatching { tts.shutdown() }
    }

    private fun speak(text: String, attrs: AudioAttributes, mode: Int): Boolean {
        if (!ready || text.isBlank()) return false
        return runCatching {
            tts.setAudioAttributes(attrs)
            tts.speak(text, mode, null, "w" + System.nanoTime()) == TextToSpeech.SUCCESS
        }.getOrDefault(false)
    }

    private companion object {
        const val TAG = "FieldTickAudio"
        val ALARM: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val READING: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }
}
