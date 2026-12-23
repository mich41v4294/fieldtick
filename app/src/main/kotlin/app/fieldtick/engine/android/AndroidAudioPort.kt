package app.fieldtick.engine.android

import android.content.Context
import app.fieldtick.audio.AudioAlert
import app.fieldtick.audio.AudioDemo
import app.fieldtick.audio.Announcer
import app.fieldtick.audio.AudioOutputs
import app.fieldtick.audio.AudioReading
import app.fieldtick.audio.media.HeadsetGesture
import app.fieldtick.engine.AudioPort
import app.fieldtick.engine.AudioStatus
import app.fieldtick.model.AudioConfig
import app.fieldtick.model.DoseRateUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * [AudioPort] over `core:audio`'s [AudioOutputs]. The outputs (TTS engine, audio thread, media session)
 * are created on the first [start] — i.e. the first survey started from a visible context — and kept
 * for the life of the process ([AudioOutputs.release] is terminal).
 */
class AndroidAudioPort(private val context: Context, private val scope: CoroutineScope) : AudioPort {
    private val lock = Any()
    @Volatile private var outputs: AudioOutputs? = null
    private var config = AudioConfig()
    private var unit = DoseRateUnit.MICRO_SV_H
    /** TTS engine package (null = system default), from the UI preferences. */
    private var ttsEngine: String? = null
    /** A survey asked for audio ([start]) and hasn't stopped it; auditions must not stop the outputs then. */
    @Volatile var surveyActive: Boolean = false
        private set
    private var demoJob: Job? = null
    private var statusJob: Job? = null
    private val _status = MutableStateFlow(AudioStatus())
    override val status: StateFlow<AudioStatus> = _status.asStateFlow()

    @Volatile override var onHeadsetGesture: ((HeadsetGesture) -> Unit)? = null

    private fun ensure(): AudioOutputs = synchronized(lock) {
        outputs ?: AudioOutputs(context.applicationContext, config, unit, ttsEngine, onHeadsetGesture = { g -> onHeadsetGesture?.invoke(g) })
            .also { o ->
                outputs = o
                statusJob = scope.launch {
                    combine(o.engineState, o.announcerState, o.headsetState) { e, a, h ->
                        AudioStatus(
                            running = e.running, muted = e.muted, outputRoute = e.route.name,
                            headsetConnected = e.headsetConnected, ticksSuspended = e.ticksSuspended,
                            ttsReady = a.ready, ttsFailed = a.failed, speechLanguage = a.resolvedLanguage.tag,
                            speechLanguageFallback = a.languageFallback, headsetButtonsActive = h.active,
                            otherMediaPlaying = h.otherMediaPlaying,
                        )
                    }.collect { _status.value = it }
                }
            }
    }

    override fun start() {
        surveyActive = true
        synchronized(lock) { demoJob?.cancel(); demoJob = null }
        ensure().start()
    }

    override fun stop() {
        surveyActive = false
        outputs?.stop()
    }

    /** Switches the TTS engine (null = system default). Applied now if speech exists, else at creation. */
    fun setTtsEngine(enginePackage: String?) {
        val o = synchronized(lock) {
            if (ttsEngine == enginePackage) return
            ttsEngine = enginePackage
            outputs
        }
        o?.announcer?.setEngine(enginePackage)
    }

    /** The speech engine (created on demand) — for listing engines and voices in Settings. */
    fun announcer(): Announcer = ensure().announcer

    /**
     * Runs an audition (sound mode demo, voice test, alarm preview) from a visible screen. When no survey
     * is running the outputs are stopped again afterwards, so earbud buttons go back to media apps.
     * @param block starts the demo and returns its job (or null for fire-and-forget speech).
     * @param holdMs for fire-and-forget output: how long to keep the outputs running.
     */
    fun audition(holdMs: Long = 8_000, block: (AudioDemo, AudioOutputs) -> Job?) {
        val o = ensure()
        val demo = AudioDemo(o, scope, restoreMode = synchronized(lock) { config.soundMode })
        synchronized(lock) { demoJob?.cancel() }
        val job = scope.launch {
            val inner = block(demo, o)
            if (inner != null) inner.join() else kotlinx.coroutines.delay(holdMs)
        }
        synchronized(lock) { demoJob = job }
        job.invokeOnCompletion {
            // A newer audition replaced this one: leave the outputs to it.
            if (synchronized(lock) { demoJob !== job && demoJob?.isActive == true }) return@invokeOnCompletion
            // Restore the user's config (the demo may have switched modes) and release the outputs if idle.
            val (c, u) = synchronized(lock) { config to unit }
            runCatching { o.applyConfig(c, u) }
            if (!surveyActive) runCatching { o.stop() }
        }
    }

    fun cancelAudition() {
        synchronized(lock) { demoJob?.cancel(); demoJob = null }
    }

    override fun applyConfig(config: AudioConfig, unit: DoseRateUnit) {
        synchronized(lock) {
            this.config = config
            this.unit = unit
        }
        outputs?.applyConfig(config, unit)
    }

    override fun onReading(r: AudioReading) { outputs?.onReading(r) }
    override fun onAlert(a: AudioAlert) {
        // Alerts are safety output: create the speech path even if ticks were never started.
        ensure().onAlert(a)
    }
    override fun announceNow(): Boolean = outputs?.announceNow() ?: false
    override fun setMuted(muted: Boolean) = ensure().setMuted(muted)
    override val isMuted: Boolean get() = outputs?.isMuted ?: false
    override fun onFindMarked(number: Int?) { outputs?.onFindMarked(number) }
    override fun onRockProgress(elapsedS: Int, relErrPct: Double?) { outputs?.onRockProgress(elapsedS, relErrPct) }
    override fun onRockSettled(doseRateMicroSvH: Double, backgroundRatio: Double?, relErrPct: Double?) {
        outputs?.onRockSettled(doseRateMicroSvH, backgroundRatio, relErrPct)
    }
    override fun setWatchCoverage(coverage: app.fieldtick.audio.WatchCoverage) { outputs?.setWatchCoverage(coverage) }

    override fun onRockPrompt(prompt: app.fieldtick.audio.speech.RockPrompt) {
        outputs?.onRockPrompt(prompt)
    }
}
