package app.fieldtick.audiopulse.ui

import app.fieldtick.audiopulse.FeedbackAction
import app.fieldtick.audiopulse.InputMode
import app.fieldtick.audiopulse.Polarity
import app.fieldtick.audiopulse.ScopeSnapshot
import app.fieldtick.audiopulse.ThresholdCalibrator
import app.fieldtick.audiopulse.TubePresets

/** Kind of input, for the picker's icon and wording. */
enum class InputOptionKind { BUILT_IN_MIC, USB_ADAPTER, USB_AUDIO_INTERFACE, WIRED_HEADSET, LINE }

/** One input in the picker. [rates] e.g. "48 kHz" or "44.1–192 kHz"; null = any. */
data class InputOption(val id: Int, val name: String, val kind: InputOptionKind, val rates: String? = null)

enum class MicPermission { GRANTED, NOT_ASKED, DENIED }

/** A known line the user marks in the spectrum. */
data class PhaPeakUi(val channel: Double?, val energyKeV: Double, val label: String)

/** Pulse-height mode: the accumulated histogram and the two-peak calibration. */
data class PhaUi(
    val counts: LongArray? = null,
    val seconds: Double = 0.0,
    val peak1: PhaPeakUi = PhaPeakUi(null, 661.7, "Cs-137"),
    val peak2: PhaPeakUi = PhaPeakUi(null, 1460.8, "K-40"),
    /** E(ch) coefficients once both peaks are marked. */
    val calibration: List<Double>? = null,
    val pileUpPct: Double? = null,
) {
    override fun equals(other: Any?): Boolean =
        other is PhaUi && counts.contentEquals(other.counts) && seconds == other.seconds && peak1 == other.peak1 &&
            peak2 == other.peak2 && calibration == other.calibration && pileUpPct == other.pileUpPct

    override fun hashCode(): Int = counts.contentHashCode() * 31 + peak1.hashCode() * 7 + peak2.hashCode()
}

/** Live view of the input while the setup screen listens. */
data class LiveUi(
    val scope: ScopeSnapshot? = null,
    val peakDbfs: Double? = null,
    val rmsDbfs: Double? = null,
    val clipping: Boolean = false,
    val cps: Double? = null,
    val cpsErrPct: Double? = null,
    /** What AUTO learned (or the fixed polarity). */
    val polarity: Polarity? = null,
    val silent: Boolean = false,
    /** Our own ticks are being counted (FeedbackGuard). */
    val feedbackDetected: Boolean = false,
    val sampleRate: Int? = null,
)

/**
 * Everything the setup screen shows. Stateless: the app's view model builds it from the settings,
 * the device list and the `AudioInputMonitor`.
 */
data class AudioPulseSetupUiState(
    val permission: MicPermission = MicPermission.GRANTED,
    val inputs: List<InputOption> = emptyList(),
    val selectedInputId: Int? = null,
    val mode: InputMode = InputMode.WIRED_PULSES,
    val polarity: Polarity = Polarity.AUTO,
    val thresholdSigma: Double = 6.0,
    /** A calibrated absolute threshold in use (full scale); null = adaptive k·σ. */
    val fixedThreshold: Float? = null,
    /** Picked tube preset; null = custom factor. */
    val tubeId: String? = TubePresets.DEFAULT.id,
    val customCpmPerMicroSvH: Double = 175.0,
    /** Spectrum mode: the scintillator's Cs-137 sensitivity, cps per µSv/h; null = not set (required). */
    val scintillatorSensitivity: Double? = null,
    val monitoring: Boolean = false,
    val live: LiveUi = LiveUi(),
    val calibrationProgress: Double? = null,
    val calibration: ThresholdCalibrator.Result? = null,
    /** Tick sounds vs. the input, from FeedbackRules. */
    val feedbackAction: FeedbackAction = FeedbackAction.OK,
    val pha: PhaUi = PhaUi(),
)

/** User actions; the app's view model implements them. */
interface AudioPulseSetupActions {
    fun back() {}
    fun requestPermission() {}
    fun selectInput(id: Int) {}
    fun setMode(mode: InputMode) {}
    fun setPolarity(polarity: Polarity) {}
    fun setThresholdSigma(k: Double) {}
    fun useAdaptiveThreshold() {}
    fun startMonitoring() {}
    fun stopMonitoring() {}
    fun calibrateThreshold() {}
    fun cancelCalibration() {}
    fun applyCalibratedThreshold() {}
    fun selectTube(id: String?) {}
    fun setCustomFactor(cpmPerMicroSvH: Double) {}
    fun setScintillatorSensitivity(cpsPerMicroSvH: Double) {}
    fun markPeak(index: Int, channel: Double) {}
    fun setPeakEnergy(index: Int, energyKeV: Double) {}
    fun resetSpectrum() {}
    fun openTickSettings() {}
}

object NoAudioPulseSetupActions : AudioPulseSetupActions
