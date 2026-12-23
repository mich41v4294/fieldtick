package app.fieldtick.audiopulse.android

import app.fieldtick.audiopulse.AudioPulseConfig
import app.fieldtick.audiopulse.AudioPulseProcessor
import app.fieldtick.audiopulse.IntervalResult
import app.fieldtick.audiopulse.PcmBlock
import app.fieldtick.audiopulse.PcmSource
import app.fieldtick.audiopulse.PcmSourceEvent
import app.fieldtick.audiopulse.ScopeSnapshot
import app.fieldtick.audiopulse.ThresholdCalibrator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The setup screen's engine: listens to a [PcmSource] with a given configuration **outside** a
 * survey session, so the user can see the waveform against the threshold, the level, the live rate,
 * and run "calibrate threshold". Restart it ([start] again) after changing the configuration.
 *
 * State updates come from the capture thread at most every [scopeEveryMs] (scope) and once per
 * reading interval (rate); collect [state] on the main thread.
 */
class AudioInputMonitor(private val scopeEveryMs: Int = 100) {
    data class State(
        val running: Boolean = false,
        val inputName: String? = null,
        val sampleRate: Int = 0,
        val scope: ScopeSnapshot? = null,
        val last: IntervalResult? = null,
        /** Calibration in progress: 0..1; null when not calibrating. */
        val calibrationProgress: Double? = null,
        val calibration: ThresholdCalibrator.Result? = null,
        val lostReason: String? = null,
        val silencedByPlatform: Boolean = false,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var source: PcmSource? = null
    @Volatile private var processor: AudioPulseProcessor? = null
    @Volatile private var calibrator: ThresholdCalibrator? = null
    private var sinceScope = 0L

    fun start(source: PcmSource, config: AudioPulseConfig) {
        stop()
        this.source = source
        val p = AudioPulseProcessor(source.sampleRate, config) { r -> _state.value = _state.value.copy(last = r) }
        processor = p
        _state.value = State(running = true, inputName = source.inputName, sampleRate = source.sampleRate)
        source.start(::onBlock) { e ->
            when (e) {
                is PcmSourceEvent.Lost -> _state.value = _state.value.copy(running = false, lostReason = e.reason)
                is PcmSourceEvent.Silenced -> _state.value = _state.value.copy(silencedByPlatform = e.silenced)
                is PcmSourceEvent.RouteChanged -> Unit
            }
        }
    }

    /** Listens to the background for [durationS] with the current configuration, then proposes a threshold. */
    fun calibrate(config: AudioPulseConfig, durationS: Double = 30.0) {
        val src = source ?: return
        calibrator = ThresholdCalibrator(src.sampleRate, config, durationS)
        _state.value = _state.value.copy(calibrationProgress = 0.0, calibration = null)
    }

    fun cancelCalibration() {
        calibrator = null
        _state.value = _state.value.copy(calibrationProgress = null)
    }

    private fun onBlock(b: PcmBlock) {
        val p = processor ?: return
        p.process(b)
        calibrator?.let { c ->
            c.process(b.samples, b.size)
            if (c.done) {
                calibrator = null
                _state.value = _state.value.copy(calibrationProgress = null, calibration = c.result())
            } else {
                _state.value = _state.value.copy(calibrationProgress = c.progress)
            }
        }
        sinceScope += b.size
        if (sinceScope * 1000 >= scopeEveryMs.toLong() * p.sampleRate) {
            sinceScope = 0
            _state.value = _state.value.copy(scope = p.scope())
        }
    }

    fun stop() {
        source?.stop()
        source = null
        processor = null
        calibrator = null
        if (_state.value.running) _state.value = _state.value.copy(running = false, calibrationProgress = null)
    }
}
