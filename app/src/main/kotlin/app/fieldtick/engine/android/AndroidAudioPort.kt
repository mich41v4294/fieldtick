package app.fieldtick.engine.android

import android.content.Context
import app.fieldtick.audio.AudioAlert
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
    private var statusJob: Job? = null
    private val _status = MutableStateFlow(AudioStatus())
    override val status: StateFlow<AudioStatus> = _status.asStateFlow()

    @Volatile override var onHeadsetGesture: ((HeadsetGesture) -> Unit)? = null

    private fun ensure(): AudioOutputs = synchronized(lock) {
        outputs ?: AudioOutputs(context.applicationContext, config, unit, onHeadsetGesture = { g -> onHeadsetGesture?.invoke(g) })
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

    override fun start() = ensure().start()
    override fun stop() { outputs?.stop() }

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
}
