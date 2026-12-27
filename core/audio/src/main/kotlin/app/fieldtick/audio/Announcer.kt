package app.fieldtick.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import app.fieldtick.audio.speech.SpeechLanguage
import app.fieldtick.audio.speech.VoiceSupport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/** Speech priorities, lowest first. */
enum class SpeechPriority {
    /** Periodic readings: dropped if anything else is speaking or queued. */
    PERIODIC,
    /**
     * On-demand readings (earbud tap, watch, button): replace queued periodic/requested speech;
     * while an alarm is speaking they queue after it instead.
     */
    REQUESTED,
    /**
     * Alarms: flush everything less important and speak immediately; an alarm of the same or higher severity
     * that is already speaking finishes first (see [SpeechQueuePolicy]).
     */
    ALERT,
}

/** A TTS engine installed on the phone. */
data class TtsEngineInfo(val packageName: String, val label: String, val isDefault: Boolean)

/**
 * Observable announcer state.
 * @property ready TTS engine initialised.
 * @property failed TTS initialisation failed (no engine, or engine crashed).
 * @property enginePackage engine in use.
 * @property requestedLanguageTag the language asked for (null = phone default).
 * @property resolvedLanguage the phrase language actually in use; [SpeechLanguage.EN] when the
 *   requested one has no phrase table or the engine lacks the voice.
 * @property languageFallback true if the requested language couldn't be used.
 * @property speaking an utterance is in progress or queued.
 */
data class AnnouncerState(
    val ready: Boolean = false,
    val failed: Boolean = false,
    val enginePackage: String? = null,
    val requestedLanguageTag: String? = null,
    val resolvedLanguage: SpeechLanguage = SpeechLanguage.EN,
    val languageFallback: Boolean = false,
    val speaking: Boolean = false,
)

/**
 * Text-to-speech wrapper with priorities, language resolution and polite audio focus.
 *
 * - **Audio attributes:** `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE` / `CONTENT_TYPE_SPEECH`, which
 *   follows the media volume (STREAM_MUSIC alias) and ignores the ringer mode.
 * - **Focus:** `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` is held from the first queued utterance
 *   until the queue is empty, so music ducks during a phrase and comes back afterwards. Since
 *   Android 15 a focus request fails unless the app is in the foreground or runs a foreground
 *   service; speech then still plays, just without ducking.
 * - **Language:** [setLanguageTag] picks the requested language (null = phone locale) only if
 *   there is a phrase table *and* the engine has an installed offline voice for it. Otherwise
 *   it falls back to English, so a Czech phrase is never read by an English voice. Which engine has which
 *   voice differs per phone (GrapheneOS's own engine is English-only, Google's downloads voices on demand);
 *   [TtsVoiceProbe] finds out and the UI guides the user. See [state].
 * - **Priorities:** see [SpeechPriority] and [SpeechQueuePolicy].
 * - **Recovery:** an engine that fails to initialise, never answers `onInit` ([TtsRetryPolicy.INIT_TIMEOUT_MS]),
 *   dies mid-session (`speak()` returns ERROR) or hangs (an utterance's watchdog fires) is re-bound with
 *   [TtsRetryPolicy] backoff. Speech requested meanwhile waits like speech before the first init.
 *
 * ## Threading
 * Thread-safe. TTS callbacks arrive on a binder thread; `onDone` callbacks passed to [speak]
 * are invoked there, outside the internal lock.
 *
 * @param enginePackage TTS engine package, null = system default.
 */
class Announcer(
    context: Context,
    enginePackage: String? = null,
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val lock = Any()
    private var tts: TextToSpeech? = null
    private var ready = false
    private var languageTag: String? = null
    private var languageApplied = false
    private var speechRate = 1.0f
    private val ids = AtomicLong()
    private val inFlight = LinkedHashMap<String, Utterance>()
    private var pendingBeforeReady: PendingSpeech? = null
    private var focusRequest: AudioFocusRequest? = null
    private var shutDown = false
    /** While true (a voice note is recorded or played) everything below [SpeechPriority.ALERT] is dropped. */
    private var voiceHold = false
    /** Settles utterances the engine never reports on (engine crash/unbind), see [speak]. */
    private val watchdog = Handler(Looper.getMainLooper())

    private class Utterance(val priority: SpeechPriority, val onDone: ((Boolean) -> Unit)?, val isLeadIn: Boolean, val severity: Int = 0)
    private class PendingSpeech(
        val text: (SpeechLanguage) -> String,
        val priority: SpeechPriority,
        val leadInMs: Long,
        val onDone: ((Boolean) -> Unit)?,
        val severity: Int = 0,
    )

    /** Consecutive failed (re)binds, for [TtsRetryPolicy]; reset by a successful init. */
    private var retryAttempt = 0
    private var retryScheduled = false

    private val _state = MutableStateFlow(AnnouncerState(enginePackage = enginePackage))
    val state: StateFlow<AnnouncerState> = _state.asStateFlow()

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    /** Called with `true` when speech starts and `false` when the queue drains (binder thread). */
    @Volatile var onSpeakingChanged: ((Boolean) -> Unit)? = null

    private var generation = 0
    private var requestedEngine: String? = enginePackage

    init {
        synchronized(lock) { initEngineLocked(enginePackage) }
    }

    /** Must hold [lock]: the init callback takes it too, so it can't observe a half-set [tts]. */
    private fun initEngineLocked(enginePackage: String?) {
        ready = false
        languageApplied = false
        requestedEngine = enginePackage
        val gen = ++generation
        retryScheduled = false
        _state.update { it.copy(ready = false, failed = false, enginePackage = enginePackage) }
        tts = TextToSpeech(appContext, { status -> onInit(gen, status) }, enginePackage)
        // An engine that never answers would otherwise hold queued (alarm) speech forever.
        watchdog.postDelayed({ onInitTimeout(gen) }, TtsRetryPolicy.INIT_TIMEOUT_MS)
    }

    private fun onInitTimeout(gen: Int) {
        val pending: PendingSpeech?
        synchronized(lock) {
            if (shutDown || gen != generation || ready || _state.value.failed) return
            Log.w(TAG, "TTS init timed out")
            _state.update { it.copy(ready = false, failed = true) }
            pending = pendingBeforeReady
            pendingBeforeReady = null
            scheduleRebindLocked()
        }
        pending?.onDone?.invoke(false)
    }

    /** Re-creates the engine after [TtsRetryPolicy.delayMs]; at most one rebind is scheduled at a time. */
    private fun scheduleRebindLocked() {
        if (shutDown || retryScheduled) return
        retryScheduled = true
        val gen = generation
        val delay = TtsRetryPolicy.delayMs(retryAttempt++)
        watchdog.postDelayed({ rebind(gen) }, delay)
    }

    private fun rebind(gen: Int) {
        val old: TextToSpeech?
        synchronized(lock) {
            if (shutDown || gen != generation) return
            retryScheduled = false
            // The engine answered after the init timeout (late onInit, same generation): keep the working engine.
            if (ready) return
            Log.i(TAG, "re-binding TTS engine ${requestedEngine ?: "(default)"}")
            old = tts
            tts = null
            // Speech already handed to the dead engine is settled by its watchdogs; new speech queues as pending.
            initEngineLocked(requestedEngine)
        }
        runCatching { old?.shutdown() }
    }

    private fun onInit(gen: Int, status: Int) {
        val pending: PendingSpeech?
        val ok: Boolean
        synchronized(lock) {
            // A late callback from an engine we already replaced or shut down: ignore.
            if (shutDown || gen != generation) return
            // On a bind failure the constructor reports ERROR synchronously, before [tts] is
            // assigned (same thread, re-entrant lock), hence the null check only for success.
            val engine = tts
            ok = status == TextToSpeech.SUCCESS && engine != null
            if (engine == null || !ok) {
                Log.w(TAG, "TTS init failed: $status")
                _state.update { it.copy(ready = false, failed = true) }
                scheduleRebindLocked()
            } else {
                retryAttempt = 0
                engine.setAudioAttributes(attributes)
                engine.setOnUtteranceProgressListener(progressListener)
                engine.setSpeechRate(speechRate)
                ready = true
                val pkg = requestedEngine ?: engine.defaultEngine
                _state.update { it.copy(ready = true, failed = false, enginePackage = pkg) }
                applyLanguageLocked()
            }
            pending = pendingBeforeReady
            pendingBeforeReady = null
        }
        pending?.let { p ->
            // The text is built now, in the language the engine resolved during init.
            if (ok) speak(p.priority, p.leadInMs, p.onDone, p.severity, p.text) else p.onDone?.invoke(false)
        }
    }

    /**
     * Requests a speech language (BCP-47, null = phone default) and returns the language the
     * phrases must now be built in.
     */
    fun setLanguageTag(tag: String?): SpeechLanguage = synchronized(lock) {
        // Engine calls are binder IPC (and may load a voice): skip them when nothing changed.
        if (tag != languageTag || !languageApplied) {
            languageTag = tag
            _state.update { it.copy(requestedLanguageTag = tag) }
            if (ready) applyLanguageLocked()
        }
        _state.value.resolvedLanguage
    }

    /** Speech rate multiplier (1.0 = normal), clamped to 0.5..2.5. */
    fun setSpeechRate(rate: Float): Unit = synchronized(lock) {
        val r = rate.takeIf { it.isFinite() }?.coerceIn(0.5f, 2.5f) ?: 1f
        if (r == speechRate) return
        speechRate = r
        if (ready) tts?.setSpeechRate(speechRate)
    }

    /** Switches TTS engine (null = system default). Queued speech is dropped. */
    fun setEngine(enginePackage: String?) {
        val old: TextToSpeech?
        val dropped: List<Utterance>
        synchronized(lock) {
            if (shutDown) return
            old = tts
            tts = null
            dropped = dropAllLocked()
            retryAttempt = 0
            initEngineLocked(enginePackage)
        }
        old?.shutdown()
        // Settle callers (alarm bookkeeping, ducking) exactly like stop() does.
        dropped.forEach { it.onDone?.invoke(false) }
        if (dropped.isNotEmpty()) onSpeakingChanged?.invoke(false)
    }

    private fun applyLanguageLocked() {
        val engine = tts ?: return
        val requested = languageTag?.let { Locale.forLanguageTag(it) } ?: Locale.getDefault()
        val wanted = SpeechLanguage.forTag(requested.toLanguageTag())
        // Only an installed offline voice counts (same rule as the Settings/setup guidance, see VoiceGuide.classify):
        // a network-only voice goes silent in the field, English is the better fallback.
        val usableLanguage: SpeechLanguage? = wanted?.takeIf {
            engine.voiceSupport(it) == VoiceSupport.READY &&
                engine.setLanguage(requested) >= TextToSpeech.LANG_AVAILABLE
        }
        val usable = usableLanguage != null
        val resolved = usableLanguage ?: run {
            val en = listOf(Locale.US, Locale.UK, Locale.ENGLISH).firstOrNull {
                engine.isLanguageAvailable(it) >= TextToSpeech.LANG_AVAILABLE
            } ?: Locale.US
            engine.setLanguage(en)
            SpeechLanguage.EN
        }
        // Falling back is only noteworthy if something other than English was asked for.
        val fallback = !usable && wanted != SpeechLanguage.EN
        languageApplied = true
        _state.update { it.copy(resolvedLanguage = resolved, languageFallback = fallback) }
    }

    /**
     * Re-applies the requested language, e.g. after the user downloaded a voice or installed an engine and came back
     * to the app ([setLanguageTag] skips the engine calls when the tag didn't change).
     */
    fun refreshLanguage(): Unit = synchronized(lock) {
        if (ready) applyLanguageLocked()
    }

    /** What the engine in use can do for each of [languages]; empty until it has bound. Binder IPC: not on main. */
    fun voiceSupport(languages: Collection<SpeechLanguage>): Map<SpeechLanguage, VoiceSupport> = synchronized(lock) {
        val engine = tts?.takeIf { ready } ?: return emptyMap()
        languages.associateWith { engine.voiceSupport(it) }
    }

    /** Installed TTS engines, for a settings screen. Empty until the engine has bound. */
    fun engines(): List<TtsEngineInfo> = synchronized(lock) {
        val engine = tts ?: return emptyList()
        val def = engine.defaultEngine
        engine.engines.map { TtsEngineInfo(it.name, it.label, it.name == def) }
    }

    /** Languages the current engine offers (all, not only those with phrase tables). */
    fun availableLanguages(): Set<Locale> = synchronized(lock) {
        if (!ready) return emptySet()
        try { tts?.availableLanguages.orEmpty() } catch (e: RuntimeException) { emptySet() }
    }

    /**
     * Speaks [text] with [priority].
     *
     * @param leadInMs silence before the text, in the same queue (e.g. the duration of the
     *   alarm earcon, so the phrase starts after it).
     * @param onDone called once with `true` when spoken, `false` when dropped, flushed or failed.
     * @param severity for [SpeechPriority.ALERT]: higher interrupts lower, never the other way round.
     * @return false if dropped immediately (lower priority than what's playing, or TTS failed).
     */
    fun speak(
        text: String,
        priority: SpeechPriority,
        leadInMs: Long = 0,
        onDone: ((Boolean) -> Unit)? = null,
        severity: Int = 0,
    ): Boolean = speak(priority, leadInMs, onDone, severity) { text }

    /**
     * Like [speak], but the text is built for the language actually in use at the moment it is
     * queued to the engine. Use this for phrases: speech requested before the engine finished
     * initialising is otherwise built in the wrong language.
     */
    fun speak(
        priority: SpeechPriority,
        leadInMs: Long = 0,
        onDone: ((Boolean) -> Unit)? = null,
        severity: Int = 0,
        text: (SpeechLanguage) -> String,
    ): Boolean {
        var rejected = false
        var becameSpeaking = false
        val flushed = ArrayList<Utterance>()
        synchronized(lock) {
            val engine = tts
            when {
                shutDown || _state.value.failed -> rejected = true
                voiceHold && priority < SpeechPriority.ALERT -> rejected = true
                !ready || engine == null -> {
                    // Keep only the most important request until the engine is up.
                    val p = pendingBeforeReady
                    if (p == null || priority > p.priority || (priority == p.priority && severity >= p.severity)) {
                        p?.let { flushed += Utterance(it.priority, it.onDone, false) }
                        pendingBeforeReady = PendingSpeech(text, priority, leadInMs, onDone, severity)
                    } else {
                        rejected = true
                    }
                    return@synchronized
                }
                else -> {
                    val queued = inFlight.values.filter { !it.isLeadIn }.map { SpeechQueuePolicy.InFlight(it.priority, it.severity) }
                    val mode = when (SpeechQueuePolicy.decide(priority, severity, queued)) {
                        SpeechQueuePolicy.Action.FLUSH -> TextToSpeech.QUEUE_FLUSH
                        SpeechQueuePolicy.Action.ADD -> TextToSpeech.QUEUE_ADD
                        SpeechQueuePolicy.Action.REJECT -> {
                            rejected = true
                            return@synchronized
                        }
                    }
                    if (mode == TextToSpeech.QUEUE_FLUSH) {
                        // The engine will report onStop for these; settle them now so callers
                        // aren't left waiting on an engine that may not call back.
                        flushed += inFlight.values.filter { !it.isLeadIn }
                        inFlight.clear()
                    }
                    becameSpeaking = inFlight.isEmpty()
                    if (becameSpeaking) requestFocusLocked()
                    val id = "u" + ids.incrementAndGet()
                    var queueMode = mode
                    if (leadInMs > 0) {
                        val leadId = id + "_lead"
                        inFlight[leadId] = Utterance(priority, null, isLeadIn = true)
                        engine.playSilentUtterance(leadInMs, queueMode, leadId)
                        queueMode = TextToSpeech.QUEUE_ADD
                    }
                    inFlight[id] = Utterance(priority, onDone, isLeadIn = false, severity = severity)
                    val params = Bundle()
                    val spokenText = text(_state.value.resolvedLanguage)
                    val r = engine.speak(spokenText, queueMode, params, id)
                    if (r != TextToSpeech.SUCCESS) {
                        inFlight.remove(id)
                        inFlight.remove(id + "_lead")
                        rejected = true
                        if (inFlight.isEmpty()) abandonFocusLocked()
                        becameSpeaking = false
                        // Typically the engine process died: TextToSpeech never reconnects by itself.
                        Log.w(TAG, "TTS speak failed ($r); re-binding the engine")
                        ready = false
                        _state.update { it.copy(ready = false) }
                        scheduleRebindLocked()
                    } else {
                        _state.update { it.copy(speaking = true) }
                        // If the engine dies or hangs, no onDone/onStop ever comes: ticks would
                        // stay ducked and alarm bookkeeping stuck for the rest of the session.
                        // Generous bound: lead-in + ~7 chars/s (slow rate) + queueing margin.
                        val timeout = leadInMs + spokenText.length * 150L + WATCHDOG_MARGIN_MS
                        watchdog.postDelayed({
                            finished(id + "_lead", false)
                            // Still unanswered: the engine hangs or died without telling us. Re-bind it.
                            if (finished(id, false)) synchronized(lock) { scheduleRebindLocked() }
                        }, timeout)
                    }
                }
            }
        }
        flushed.forEach { it.onDone?.invoke(false) }
        if (rejected) {
            onDone?.invoke(false)
            return false
        }
        if (becameSpeaking) onSpeakingChanged?.invoke(true)
        return true
    }

    /**
     * Holds back periodic and requested speech while a voice note is recorded or played; alarms still speak.
     * Turning the hold on also cuts the speech that is running now.
     */
    fun setVoiceNoteHold(hold: Boolean) {
        val wasHeld = synchronized(lock) { voiceHold.also { voiceHold = hold } }
        if (hold && !wasHeld) stop()
    }

    /** Stops speaking and drops the queue. */
    fun stop() {
        val dropped: List<Utterance>
        synchronized(lock) {
            dropped = dropAllLocked()
        }
        dropped.forEach { it.onDone?.invoke(false) }
        if (dropped.isNotEmpty()) onSpeakingChanged?.invoke(false)
    }

    /** Releases the engine. The instance can't be used afterwards. */
    fun shutdown() {
        stop()
        val engine: TextToSpeech?
        synchronized(lock) {
            shutDown = true
            engine = tts
            tts = null
            ready = false
            _state.update { it.copy(ready = false) }
        }
        watchdog.removeCallbacksAndMessages(null)
        engine?.shutdown()
    }

    /** Clears all queued speech; returns what was dropped so the caller can settle it unlocked. */
    private fun dropAllLocked(): List<Utterance> {
        val dropped = inFlight.values.filter { !it.isLeadIn } +
            listOfNotNull(pendingBeforeReady?.let { Utterance(it.priority, it.onDone, false) })
        inFlight.clear()
        pendingBeforeReady = null
        if (ready) tts?.stop()
        abandonFocusLocked()
        _state.update { it.copy(speaking = false) }
        return dropped
    }

    /** Settles utterance [id]; returns false if it was already settled. */
    private fun finished(id: String, success: Boolean): Boolean {
        val u: Utterance?
        var drained = false
        synchronized(lock) {
            u = inFlight.remove(id) ?: return false
            if (inFlight.isEmpty()) {
                drained = true
                abandonFocusLocked()
                _state.update { it.copy(speaking = false) }
            }
        }
        u?.onDone?.invoke(success)
        if (drained) onSpeakingChanged?.invoke(false)
        return true
    }

    private val progressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String) {}
        override fun onDone(utteranceId: String) { finished(utteranceId, true) }
        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String) { finished(utteranceId, false) }
        override fun onError(utteranceId: String, errorCode: Int) { finished(utteranceId, false) }
        override fun onStop(utteranceId: String, interrupted: Boolean) { finished(utteranceId, false) }
    }

    private fun requestFocusLocked() {
        if (focusRequest != null) return
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { /* speech is short; nothing to adapt */ }
            .build()
        val r = audioManager.requestAudioFocus(req)
        if (r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) focusRequest = req
        else Log.i(TAG, "speech focus not granted ($r); speaking without ducking")
    }

    private fun abandonFocusLocked() {
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    private companion object {
        const val TAG = "FieldTickTts"
        const val WATCHDOG_MARGIN_MS = 30_000L
    }
}
