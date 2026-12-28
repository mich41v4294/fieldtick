package app.fieldtick.spectrum.calibration

import androidx.compose.runtime.Immutable
import app.fieldtick.signal.calibration.FitDegree
import app.fieldtick.signal.calibration.FitKept
import app.fieldtick.signal.calibration.FitWarning
import app.fieldtick.signal.calibration.PeakNote
import app.fieldtick.signal.calibration.ReferenceSource

/** Pages of the energy calibration wizard, in order; [HISTORY] is reached from the first page. */
enum class CalibrationPage { SOURCES, MEASURE, PEAKS, FIT, HISTORY }

@Immutable
data class CalSourceUi(val source: ReferenceSource, val selected: Boolean, val captured: Boolean)

@Immutable
data class CaptureUi(
    val source: ReferenceSource,
    /** 1-based position among the chosen sources, and their number. */
    val index: Int,
    val of: Int,
    val running: Boolean,
    val elapsedS: Double,
    val totalCounts: Long,
    val windowCounts: Long,
    /** 0..1 towards a clear anchor peak. */
    val fraction: Float,
    val ready: Boolean,
    val restarted: Boolean,
    /** Channel count the wizard works with. */
    val channels: Int = 0,
    /**
     * The detector now reports this many channels instead of [channels] (its spectrum resolution was changed): the
     * capture cannot go on and has to be restarted ([CalibrationActions.onRestartCapture]). Null = unchanged.
     */
    val channelsChangedTo: Int? = null,
    /** Sources already captured in this run (a restart discards them, they have the old channel count). */
    val earlierCaptures: Int = 0,
    /**
     * The capture runs but the detector is not connected: nothing is read and the time does not advance until it is
     * back (the detector's own accumulation time drives [elapsedS]). Stopping keeps what was gathered.
     */
    val paused: Boolean = false,
)

@Immutable
data class CalPeakUi(
    val energyKeV: Double,
    val nuclide: String,
    val source: ReferenceSource?,
    /** Channel the current calibration predicts. */
    val expectedChannel: Double?,
    val channel: Double?,
    val channelSigma: Double?,
    val significance: Double?,
    val enabled: Boolean,
    val note: PeakNote?,
    val manual: Boolean,
)

@Immutable
data class ResidualUi(val label: String, val energyKeV: Double, val channel: Double, val residualKeV: Double, val sigmas: Double)

@Immutable
data class FitUi(
    val degree: FitDegree,
    /** a0, a1, a2 (and a3 of a cubic base; a2 = 0 when linear and the base has none), in the detector's (stored, lower-edge) convention like [CalibrationUiState.oldCoefficients]. */
    val coefficients: List<Double>,
    val sigma: List<Double>,
    val residuals: List<ResidualUi>,
    /** χ² per degree of freedom (NaN when the fit is exactly determined). */
    val reducedChi2: Double,
    val rmsKeV: Double,
    val ndf: Int,
    val warnings: Set<FitWarning>,
    /** Terms of the current calibration the peaks did not change (see [FitKept]); explained on the fit page. */
    val kept: FitKept = FitKept.NOTHING,
    /** The fitted offset (a0) moved by more than max(5 keV, 2σ) from the detector's current one: check the peak picks. */
    val largeOffsetShift: Boolean = false,
    /** σ(a0) is above 5 keV: the offset is poorly determined (typically two peaks only). */
    val uncertainOffset: Boolean = false,
) {
    /** A warning that makes the calibration unusable. */
    val blocked: Boolean get() = FitWarning.NOT_MONOTONIC in warnings

    /** Warnings that point to a wrong or misplaced peak: such a fit is not written to a detector. */
    val suspect: Boolean get() = blocked || FitWarning.LARGE_RESIDUAL in warnings || FitWarning.HIGH_CHI2 in warnings || FitWarning.IMPLAUSIBLE_OFFSET in warnings
}

enum class HistoryOrigin { APP, DEVICE_WRITE, DEVICE_RESTORE }

@Immutable
data class HistoryItemUi(
    val id: String,
    val version: Int,
    val wallMs: Long,
    val origin: HistoryOrigin,
    val peaks: Int,
    val rmsKeV: Double,
    val coefficients: List<Double>,
    val active: Boolean,
)

@Immutable
data class CurrentCalibrationUi(
    /** 0 = the detector's own calibration. */
    val version: Int,
    val coefficients: List<Double>,
    val wallMs: Long? = null,
    val peaks: Int = 0,
    val rmsKeV: Double? = null,
    /** The detector reports different coefficients than when this was made. */
    val deviceChanged: Boolean = false,
)

enum class WriteDialog { WRITE, RESTORE }

/** Why the fit cannot be written now; [DISCONNECTED] = the detector of this run is not connected (nothing is sent). */
enum class WriteProblem { NOT_SUPPORTED, UNIT_UNKNOWN, NO_BACKUP, DEGREE_UNSUPPORTED, INVALID, POOR_FIT, DISCONNECTED }

/**
 * Outcome of a write or restore. [UNCONFIRMED]: the connection dropped while writing (or reading back), so the detector
 * may or may not hold the new values; nothing was recorded, the backup is kept, and the detector is read and compared
 * as soon as it is back ([CalibrationActions.onCheckWrite] tries again). Not dismissible and blocks further writes.
 */
enum class WriteResult { WRITTEN, RESTORED, FAILED, MISMATCH, UNCONFIRMED }

@Immutable
data class DeviceWriteUi(
    /** The driver can write the calibration at all. */
    val supported: Boolean = false,
    /** Why the current fit cannot be written (null = it can, or there is no fit). */
    val problem: WriteProblem? = null,
    val deviceCoefficients: List<Double>? = null,
    /** The detector's coefficients before FieldTick first wrote to it; null = nothing to restore. */
    val original: List<Double>? = null,
    val dialog: WriteDialog? = null,
    val busy: Boolean = false,
    val result: WriteResult? = null,
)

@Immutable
data class DriftUi(
    val checking: Boolean = false,
    val measuredKeV: Double? = null,
    val offsetKeV: Double? = null,
    val sigmaKeV: Double? = null,
    val drifted: Boolean = false,
    val noPeak: Boolean = false,
    /** Earlier readings, newest first: wall time and offset. */
    val log: List<Pair<Long, Double>> = emptyList(),
)

@Immutable
data class CalibrationUiState(
    val page: CalibrationPage = CalibrationPage.SOURCES,
    /** Every source was skipped: the sources page says there is nothing to fit instead of silently starting over. */
    val nothingMeasured: Boolean = false,
    val deviceLabel: String? = null,
    val connected: Boolean = false,
    /**
     * The detector of this run lost its link (or the survey stopped) while the wizard holds its progress: the page,
     * sources, captures and peaks are kept and a banner says it waits for the detector. Detector actions are disabled.
     */
    val linkLost: Boolean = false,
    /**
     * Another detector than the one this run was measured with is connected (its label): its spectra are never mixed
     * in. The user can start over with it ([CalibrationActions.onStartOver]) or reconnect the first one.
     */
    val otherUnit: String? = null,
    /** The run was restored after FieldTick was closed (wall time it was last saved), for a banner with "Start over". */
    val resumedFromMs: Long? = null,
    val noSpectrometer: Boolean = false,
    val sources: List<CalSourceUi> = ReferenceSource.entries.map { CalSourceUi(it, selected = false, captured = false) },
    val capture: CaptureUi? = null,
    val peaks: List<CalPeakUi> = emptyList(),
    val selectedPeak: Double? = null,
    /** Chart: which source's capture is shown (null = all captures combined) and its counts per channel. */
    val chartSource: ReferenceSource? = null,
    val chartSources: List<ReferenceSource> = emptyList(),
    val chartCounts: DoubleArray? = null,
    val degree: FitDegree = FitDegree.LINEAR,
    val canQuadratic: Boolean = false,
    val fit: FitUi? = null,
    /** The calibration in force when the wizard opened (a0, a1, a2, and a3 for a cubic). */
    val oldCoefficients: List<Double> = listOf(0.0, 1.0, 0.0),
    /**
     * The detector's own calibration is cubic (KC761). The wizard fits at most a quadratic: applying it replaces all four
     * terms, so a3 becomes 0 in FieldTick (the detector keeps its own); it is never written to such a detector.
     */
    val cubicDetector: Boolean = false,
    val channels: Int = 1024,
    val current: CurrentCalibrationUi? = null,
    val canUndo: Boolean = false,
    val history: List<HistoryItemUi> = emptyList(),
    val device: DeviceWriteUi = DeviceWriteUi(),
    val drift: DriftUi = DriftUi(),
    val selectedCount: Int = 0,
    val busy: Boolean = false,
    /** Applying a fit that has warnings asks first. */
    val confirmPoorApply: Boolean = false,
    /** Set when a fit was applied (version), for the snackbar. */
    val appliedVersion: Int? = null,
    /**
     * The calibration file could not be saved: what was applied or undone holds only until FieldTick is closed. Shown
     * as an error banner with a retry ([CalibrationActions.onRetrySave]).
     */
    val saveFailed: Boolean = false,
) {
    val capturedAny: Boolean get() = sources.any { it.captured }
    /** The wizard holds a run of a detector that is not (or not the one) connected now. */
    val held: Boolean get() = linkLost || otherUnit != null
    /** Commands to the detector of this run can be sent now. */
    val detectorReady: Boolean get() = connected && !held
    val selectedSources: List<ReferenceSource> get() = sources.filter { it.selected }.map { it.source }
}

interface CalibrationActions {
    fun onBack() {}
    fun onToggleSource(source: ReferenceSource) {}
    fun onContinueToMeasure() {}
    fun onStartCapture() {}
    fun onStopCapture() {}
    fun onSkipSource() {}
    fun onSelectPeak(energyKeV: Double) {}
    fun onTogglePeak(energyKeV: Double, enabled: Boolean) {}
    fun onPlacePeak(channel: Double) {}
    fun onResetPeak(energyKeV: Double) {}
    fun onChartSource(source: ReferenceSource?) {}
    fun onGoToPage(page: CalibrationPage) {}
    fun onDegree(degree: FitDegree) {}
    fun onApply(anyway: Boolean = false) {}
    fun onDismissPoorApply() {}
    fun onUndo() {}
    fun onUseDetectorCalibration() {}
    fun onReactivate(id: String) {}
    fun onAskWrite() {}
    fun onAskRestore() {}
    fun onDismissWriteDialog() {}
    fun onConfirmWrite() {}
    fun onConfirmRestore() {}
    fun onDriftCheck() {}
    fun onClearResult() {}
    /** The detector's channel count changed during a capture: start the measurement over with the new size. */
    fun onRestartCapture() {}
    /** Try saving the calibration file again after [CalibrationUiState.saveFailed]. */
    fun onRetrySave() {}
    /** Drop this run (another detector is connected, or a restored run is not wanted) and start from the sources. */
    fun onStartOver() {}
    /** Read the detector again to settle an [WriteResult.UNCONFIRMED] write. */
    fun onCheckWrite() {}
    /** The "continued from earlier" note was read. */
    fun onDismissResumed() {}

    object None : CalibrationActions
}
