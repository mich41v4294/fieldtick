package app.fieldtick.audio

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.speech.tts.TextToSpeech
import android.util.Log
import app.fieldtick.audio.speech.EngineVoices
import app.fieldtick.audio.speech.SpeechLanguage
import app.fieldtick.audio.speech.VoiceFacts
import app.fieldtick.audio.speech.VoiceGuide
import app.fieldtick.audio.speech.VoiceSupport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * Every installed speech engine and what it can do for each phrase language.
 * @property currentEngine package of the engine FieldTick speaks with (selected or system default).
 * @property currentFailed that engine doesn't work (bind/init failure).
 */
data class TtsInventory(
    val engines: List<EngineVoices>,
    val currentEngine: String?,
    val currentFailed: Boolean = false,
)

/** What [this] engine can do for [language] (binder calls: not on the main thread). */
internal fun TextToSpeech.voiceSupport(language: SpeechLanguage): VoiceSupport {
    val code = runCatching { isLanguageAvailable(language.locale) }.getOrNull()
    val voices = runCatching { voices }.getOrNull()?.map { v ->
        VoiceFacts(
            matchesLanguage = v.locale?.speaks(language) == true,
            notInstalled = v.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) == true,
            networkRequired = v.isNetworkConnectionRequired,
        )
    }
    return VoiceGuide.classify(code, voices)
}

/** True if this locale is [lang] (also for engines reporting ISO 639-2 codes like "ces"). */
fun Locale.speaks(lang: SpeechLanguage): Boolean {
    val want = lang.locale
    if (language.equals(want.language, ignoreCase = true)) return true
    return runCatching { isO3Language.equals(want.isO3Language, ignoreCase = true) }.getOrDefault(false)
}

/**
 * Asks every installed speech engine which phrase languages it can speak, so the app can say "download the Czech
 * voice in X" / "use Y, it has Slovak" / "install an engine" instead of naming one engine for everybody.
 *
 * The engine in use is asked through the [Announcer] (already bound); every other engine is bound briefly with its
 * own `TextToSpeech` instance, all in parallel, and released again.
 */
class TtsVoiceProbe(context: Context) {
    private val appContext = context.applicationContext

    /** Installed engines as (package, label), without binding them. Needs the TTS_SERVICE `<queries>` entry. */
    fun installedEngines(): List<Pair<String, String>> = runCatching {
        val pm = appContext.packageManager
        pm.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), PackageManager.GET_META_DATA)
            .mapNotNull { ri -> ri.serviceInfo?.let { it.packageName to it.loadLabel(pm).toString() } }
            .distinctBy { it.first }
    }.getOrDefault(emptyList())

    /** Probes all engines; waits up to [READY_WAIT_MS] for [announcer] to bind first. */
    suspend fun inventory(announcer: Announcer, languages: List<SpeechLanguage> = SpeechLanguage.entries): TtsInventory = coroutineScope {
        val installed = installedEngines()
        val st = withTimeoutOrNull(READY_WAIT_MS) { announcer.state.first { it.ready || it.failed } } ?: announcer.state.value
        val current = st.enginePackage
        val currentSupport = if (st.ready) withContext(Dispatchers.IO) { announcer.voiceSupport(languages) } else emptyMap()
        val probes = installed.filter { it.first != current }.map { (pkg, label) -> async { probeEngine(pkg, label, languages) } }
        val currentEntry = current?.let { pkg ->
            EngineVoices(pkg, installed.firstOrNull { it.first == pkg }?.second ?: pkg, currentSupport)
        }
        TtsInventory(listOfNotNull(currentEntry) + probes.awaitAll(), current, currentFailed = st.failed)
    }

    /**
     * Binds [pkg] just long enough to ask it. If the engine can't be bound, `TextToSpeech` silently falls back to
     * the default engine; that's rare enough to accept (the result is then that engine's answer).
     */
    private suspend fun probeEngine(pkg: String, label: String, languages: List<SpeechLanguage>): EngineVoices {
        val init = CompletableDeferred<Int>()
        val tts = withContext(Dispatchers.Main) {
            runCatching { TextToSpeech(appContext, { status -> init.complete(status) }, pkg) }.getOrNull()
        } ?: return EngineVoices(pkg, label, emptyMap())
        try {
            val status = withTimeoutOrNull(PROBE_TIMEOUT_MS) { init.await() }
            if (status != TextToSpeech.SUCCESS) {
                Log.i(TAG, "engine $pkg did not initialise ($status)")
                return EngineVoices(pkg, label, emptyMap())
            }
            val support = withContext(Dispatchers.IO) { languages.associateWith { tts.voiceSupport(it) } }
            return EngineVoices(pkg, label, support)
        } finally {
            runCatching { tts.shutdown() }
        }
    }

    private companion object {
        const val TAG = "FieldTickTts"
        /** RHVoice cold start takes 1–3 s; an engine slower than this is reported as UNKNOWN. */
        const val PROBE_TIMEOUT_MS = 6_000L
        const val READY_WAIT_MS = 6_000L
    }
}
