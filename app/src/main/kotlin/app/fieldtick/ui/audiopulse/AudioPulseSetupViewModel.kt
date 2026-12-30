package app.fieldtick.ui.audiopulse

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.audiopulse.AudioPulseConfig
import app.fieldtick.audiopulse.CalibrationPeak
import app.fieldtick.audiopulse.CountCalibration
import app.fieldtick.audiopulse.EnergyCalibration
import app.fieldtick.audiopulse.FeedbackRules
import app.fieldtick.audiopulse.InputMode
import app.fieldtick.audiopulse.Polarity
import app.fieldtick.audiopulse.TickOutputRoute
import app.fieldtick.audiopulse.TubePresets
import app.fieldtick.audiopulse.android.AudioInputDevices
import app.fieldtick.audiopulse.android.AudioInputInfo
import app.fieldtick.audiopulse.android.AudioInputMonitor
import app.fieldtick.audiopulse.android.AudioInputSettings
import app.fieldtick.audiopulse.android.AudioRecordPcmSource
import app.fieldtick.audiopulse.android.InputKind
import app.fieldtick.audiopulse.ui.AudioPulseSetupUiState
import app.fieldtick.audiopulse.ui.InputOption
import app.fieldtick.audiopulse.ui.InputOptionKind
import app.fieldtick.audiopulse.ui.LiveUi
import app.fieldtick.audiopulse.ui.MicPermission
import app.fieldtick.audiopulse.ui.PhaPeakUi
import app.fieldtick.audiopulse.ui.PhaUi
import app.fieldtick.detector.DetectorConfigStore
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.ui.connect.AudioConfigCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * ViewModel for WP-G's [app.fieldtick.audiopulse.ui.AudioPulseSetupScreen].
 *
 * Persists [AudioInputSettings] via WP-0's [DetectorConfigStore] and drives [AudioInputMonitor]
 * directly while the user configures threshold, polarity, tube factor, and calibration.
 */
class AudioPulseSetupViewModel(
    private val app: FieldTickApp,
    private val devices: AudioInputDevices,
    private val configStore: suspend () -> DetectorConfigStore,
    private val configId: String = AudioConfigCodec.DEFAULT_CONFIG_ID,
) : ViewModel() {

    private val monitor = AudioInputMonitor()
    private val settings = MutableStateFlow(AudioInputSettings())
    private val permission = MutableStateFlow(MicPermission.NOT_ASKED)
    private val inputs = MutableStateFlow<List<AudioInputInfo>>(emptyList())
    private val selectedInputId = MutableStateFlow<Int?>(null)
    private val phaState = MutableStateFlow(PhaUi())

    val state: StateFlow<AudioPulseSetupUiState> = combine(
        permission,
        inputs,
        selectedInputId,
        settings,
        monitor.state,
        phaState,
    ) { arr ->
        val perm = arr[0] as MicPermission
        @Suppress("UNCHECKED_CAST")
        val devs = arr[1] as List<AudioInputInfo>
        val selId = arr[2] as Int?
        val cfg = arr[3] as AudioInputSettings
        val mon = arr[4] as AudioInputMonitor.State
        val pha = arr[5] as PhaUi

        val selected = devs.firstOrNull { it.id == selId }
        val builtIn = selected?.kind == InputKind.BUILT_IN_MIC
        val route = runCatching { devices.tickRoute() }.getOrDefault(TickOutputRoute.NONE)
        val feedbackAction = FeedbackRules.decide(cfg.processing.mode, route, builtIn)
        val last = mon.last
        val live = LiveUi(
            scope = mon.scope,
            peakDbfs = last?.level?.peakDbfs,
            rmsDbfs = last?.level?.rmsDbfs,
            clipping = (last?.level?.clippedSamples ?: 0) > 0,
            cps = last?.correctedCps,
            cpsErrPct = last?.relativeError?.let { it * 100.0 },
            polarity = mon.scope?.polarity ?: cfg.processing.polarity,
            silent = mon.silencedByPlatform || last?.silent == true,
            feedbackDetected = last?.feedbackSuspected == true,
            sampleRate = mon.sampleRate.takeIf { it > 0 },
        )
        AudioPulseSetupUiState(
            permission = perm,
            inputs = devs.map { it.toOption() },
            selectedInputId = selId,
            mode = cfg.processing.mode,
            polarity = cfg.processing.polarity,
            thresholdSigma = cfg.processing.thresholdSigma,
            fixedThreshold = cfg.processing.fixedThreshold,
            tubeId = cfg.tube?.id,
            customCpmPerMicroSvH = cfg.processing.calibration.cpmPerMicroSvH,
            scintillatorSensitivity = cfg.scintillatorSensitivity,
            monitoring = mon.running,
            live = live,
            calibrationProgress = mon.calibrationProgress,
            calibration = mon.calibration,
            feedbackAction = feedbackAction,
            pha = pha.copy(calibration = cfg.processing.pha.calibration?.coefficients),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AudioPulseSetupUiState())

    init {
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatchingCancellable { configStore().get(configId) }.getOrNull()
            }?.let(AudioConfigCodec::fromCustomConfig)
            if (saved != null) settings.value = saved
        }
        viewModelScope.launch {
            devices.changes().collect { list ->
                inputs.value = list
                val current = selectedInputId.value
                if (current == null || list.none { it.id == current }) {
                    // Prefer an external USB adapter/interface over the built-in mic when plugged in.
                    selectedInputId.value = list.firstOrNull { it.kind != InputKind.BUILT_IN_MIC }?.id
                        ?: list.firstOrNull()?.id
                }
            }
        }
    }

    fun setPermission(p: MicPermission) {
        permission.value = p
        if (p != MicPermission.GRANTED) monitor.stop()
    }

    fun selectInput(id: Int) {
        selectedInputId.value = id
        if (monitor.state.value.running) restartMonitoring()
    }

    fun setMode(mode: InputMode) {
        updateSettings { cur ->
            val next = AudioPulseConfig.defaults(mode).copy(
                calibration = cur.processing.calibration,
                pha = cur.processing.pha,
            )
            cur.copy(processing = next)
        }
    }

    fun setPolarity(polarity: Polarity) = updateSettings { it.copy(processing = it.processing.copy(polarity = polarity)) }

    fun setThresholdSigma(k: Double) = updateSettings {
        it.copy(processing = it.processing.copy(thresholdSigma = k.coerceIn(2.0, 50.0), fixedThreshold = null))
    }

    fun useAdaptiveThreshold() = updateSettings { it.copy(processing = it.processing.copy(fixedThreshold = null)) }

    fun selectTube(id: String?) = updateSettings { cur ->
        val preset = id?.let(TubePresets::byId)
        val cal = preset?.calibration ?: cur.processing.calibration
        cur.copy(tube = preset, processing = cur.processing.copy(calibration = cal))
    }

    fun setCustomFactor(cpmPerMicroSvH: Double) = updateSettings { cur ->
        cur.copy(tube = null, processing = cur.processing.copy(calibration = CountCalibration.custom(cpmPerMicroSvH)))
    }

    fun setScintillatorSensitivity(cpsPerMicroSvH: Double) = updateSettings { cur ->
        cur.copy(scintillatorSensitivity = cpsPerMicroSvH.takeIf { it.isFinite() && it > 0.0 })
    }

    fun startMonitoring() {
        if (permission.value != MicPermission.GRANTED) return
        val dev = selectedInputId.value?.let(devices::device)
        val src = AudioRecordPcmSource(app, settings.value.processing.mode, dev)
        monitor.start(src, settings.value.processing)
    }

    fun stopMonitoring() = monitor.stop()

    fun calibrateThreshold() {
        if (!monitor.state.value.running) return
        monitor.calibrate(settings.value.processing)
    }

    fun cancelCalibration() = monitor.cancelCalibration()

    fun applyCalibratedThreshold() {
        val result = monitor.state.value.calibration ?: return
        val thr = result.threshold.takeIf { it.isFinite() && it in 1e-5f..1f } ?: return
        updateSettings { it.copy(processing = it.processing.copy(fixedThreshold = thr)) }
    }

    fun markPeak(index: Int, channel: Double) {
        phaState.update { cur ->
            if (index == 1) cur.copy(peak1 = cur.peak1.copy(channel = channel))
            else cur.copy(peak2 = cur.peak2.copy(channel = channel))
        }
        recomputePhaCalibration()
    }

    fun setPeakEnergy(index: Int, energyKeV: Double) {
        phaState.update { cur ->
            if (index == 1) cur.copy(peak1 = cur.peak1.copy(energyKeV = energyKeV))
            else cur.copy(peak2 = cur.peak2.copy(energyKeV = energyKeV))
        }
        recomputePhaCalibration()
    }

    fun resetSpectrum() {
        phaState.update { PhaUi() }
        updateSettings { it.copy(processing = it.processing.copy(pha = it.processing.pha.copy(calibration = null))) }
    }

    private fun recomputePhaCalibration() {
        val p = phaState.value
        val c1 = p.peak1.channel ?: return
        val c2 = p.peak2.channel ?: return
        val cal = runCatching {
            EnergyCalibration.linear(
                CalibrationPeak(c1, p.peak1.energyKeV),
                CalibrationPeak(c2, p.peak2.energyKeV),
            )
        }.getOrNull() ?: return
        updateSettings { it.copy(processing = it.processing.copy(pha = it.processing.pha.copy(calibration = cal))) }
    }

    private fun restartMonitoring() {
        stopMonitoring()
        startMonitoring()
    }

    private fun updateSettings(transform: (AudioInputSettings) -> AudioInputSettings) {
        val next = transform(settings.value)
        settings.value = next
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { configStore().save(AudioConfigCodec.toCustomConfig(next, id = configId)) }
        }
        if (monitor.state.value.running) restartMonitoring()
    }

    override fun onCleared() {
        monitor.stop()
    }

    private fun AudioInputInfo.toOption(): InputOption {
        val optKind = when (kind) {
            InputKind.BUILT_IN_MIC -> InputOptionKind.BUILT_IN_MIC
            InputKind.USB_HEADSET -> InputOptionKind.USB_ADAPTER
            InputKind.USB_DEVICE -> InputOptionKind.USB_AUDIO_INTERFACE
            InputKind.WIRED_HEADSET -> InputOptionKind.WIRED_HEADSET
            InputKind.LINE -> InputOptionKind.LINE
        }
        val rateText = when {
            sampleRates.isEmpty() -> null
            sampleRates.size == 1 -> formatKhz(sampleRates.first())
            else -> "${formatKhz(sampleRates.min())}–${formatKhz(sampleRates.max())}"
        }
        return InputOption(id = id, name = name, kind = optKind, rates = rateText)
    }

    private fun formatKhz(hz: Int): String =
        if (hz % 1000 == 0) "${hz / 1000}\u00A0kHz"
        else String.format(java.util.Locale.getDefault(), "%.1f\u00A0kHz", hz / 1000.0)

    companion object {
        fun factory(app: FieldTickApp): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                AudioPulseSetupViewModel(
                    app = app,
                    devices = app.graph.audioInputDevices,
                    configStore = { app.graph.dataAsync().detectorConfigs },
                )
            }
        }
    }
}
