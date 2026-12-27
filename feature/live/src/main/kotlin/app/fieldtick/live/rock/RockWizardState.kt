package app.fieldtick.live.rock

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.DoseRateUnit

/*
 * UI model of the guided "Standard rock measurement" (FieldTick Rock Protocol v1). The app's ViewModel maps the
 * survey engine onto it; this module stays free of engine/signal types (enum names mirror `RockFlag`, `SourceHint`
 * and `HintConfidence` of :core:signal so the mapping is by name).
 */

enum class WizardStep { PREPARE, BACKGROUND, SEARCH, MEASURE, RESULT }

enum class WizardGeometry { SPECIMEN, OUTCROP }

/** Freshness of the background in force (mirrors `BackgroundCheck`). */
enum class WizardBackground { OK, MISSING, AUTO_ONLY, STALE }

/** Mirrors `RockFlag` by name. */
enum class WizardFlag(val blocking: Boolean) {
    CASE_ON(true), BACKGROUND_UNKNOWN(true), BACKGROUND_NOT_CAPTURED(true), BACKGROUND_STALE(true), TOO_SHORT(true), MOVED(true),
    INTERRUPTED(false), PRECISION_NOT_REACHED(false), NOT_SIGNIFICANT(false), HIGH_RATE(false), NOT_BAGGED(false),
    SPECTRUM_MISSING(false), OFF_HOT_SPOT(false),
}

/** Mirrors `SourceHint`. */
enum class WizardHint { NONE, POTASSIUM, URANIUM, THORIUM, URANIUM_THORIUM, CESIUM_137 }

/** Mirrors `HintConfidence`. */
enum class WizardHintConfidence { INSUFFICIENT, LOW, MEDIUM, HIGH }

@Immutable
data class WizardSpectrum(
    val hint: WizardHint,
    val confidence: WizardHintConfidence,
    /** Shares 0..1 of the fitted line signal; null when not fitted. */
    val uShare: Double? = null,
    val thShare: Double? = null,
    val kShare: Double? = null,
)

@Immutable
data class WizardRepeat(
    /** (this − first) / mean, percent. */
    val differencePct: Double,
    val reproducible: Boolean,
)

@Immutable
data class WizardResult(
    val netMicroSvH: Double,
    val netMicroSvHSigma: Double,
    val grossMicroSvH: Double,
    val netCps: Double,
    val netCpsSigma: Double,
    val ratio: Double?,
    val significance: Double,
    val accumulatedMs: Long,
    val deviceModel: String,
    /** Null while the compliance check waits for the spectrum. */
    val compliant: Boolean?,
    val flags: List<WizardFlag> = emptyList(),
    val spectrum: WizardSpectrum? = null,
    val spectrumPending: Boolean = false,
    val repeat: WizardRepeat? = null,
    /** e.g. "#2 of 14 standard measurements". */
    val rankText: String? = null,
    val saved: Boolean = false,
)

@Immutable
data class RockWizardUiState(
    val step: WizardStep = WizardStep.PREPARE,
    val connected: Boolean = true,
    /** Detector delivers spectra (driver capability SPECTRUM); otherwise spectroscopy is skipped. */
    val supportsSpectrum: Boolean = true,
    val deviceModel: String = "",
    /** Driver name + model of the detector, for "not supported by …"; null = unknown. */
    val detectorName: String? = null,
    val unit: DoseRateUnit = DoseRateUnit.MICRO_SV_H,
    val display: DisplayConfig = DisplayConfig(),
    val reduceMotion: Boolean = false,

    // ---- prepare ----
    val geometry: WizardGeometry = WizardGeometry.SPECIMEN,
    val caseRemoved: Boolean = false,
    val bagged: Boolean = false,
    val sensorMarkFound: Boolean = false,

    // ---- background ----
    val background: WizardBackground = WizardBackground.MISSING,
    val backgroundAgeMs: Long? = null,
    val backgroundCps: Double? = null,
    val backgroundMicroSvH: Double? = null,
    /** 0..1 while a capture runs, else null. */
    val backgroundCapture: Float? = null,
    val backgroundCaptureSeconds: Int = 60,

    // ---- live (search) ----
    val cps: Double? = null,
    val doseRateMicroSvH: Double? = null,
    val ratio: Double? = null,
    val sigma: Double? = null,
    /** Variometer intensity 0..1 (bar). */
    val intensity: Float = 0f,
    val peakCps: Double? = null,
    val peakRatio: Double? = null,

    // ---- measure ----
    val warmingUp: Boolean = false,
    val elapsedMs: Long = 0,
    val accumulatedMs: Long = 0,
    val targetMs: Long = 180_000,
    val maxMs: Long = 600_000,
    val progress: Float = 0f,
    val netCps: Double? = null,
    val netCpsSigma: Double? = null,
    val relErrPct: Double? = null,
    val targetRelErrPct: Double = 3.0,
    /** This run repeats an earlier placement. */
    val isRepeat: Boolean = false,

    // ---- result ----
    val result: WizardResult? = null,
    /** The name typed for this rock on the result step; blank keeps the default name. */
    val name: String = "",
    val error: String? = null,
) {
    val checklistDone: Boolean get() = caseRemoved && bagged && sensorMarkFound
}

/** Callbacks of [RockWizardScreen]. Defaults do nothing (previews, screenshots). */
@Stable
interface RockWizardActions {
    fun onBack() {}
    fun onHelp() {}
    fun onGeometry(geometry: WizardGeometry) {}
    fun onCaseRemoved(removed: Boolean) {}
    fun onBagged(bagged: Boolean) {}
    fun onSensorMarkFound(found: Boolean) {}
    fun onNext() {}
    fun onCaptureBackground() {}
    fun onCancelBackground() {}
    fun onSkipBackground() {}
    fun onResetPeak() {}
    fun onStartCounting() {}
    fun onStop() {}
    fun onCancelMeasurement() {}
    fun onRepeat() {}
    fun onOpenFind() {}
    fun onDone() {}
    fun onNameChange(name: String) {}
    fun onDiscard() {}
}
