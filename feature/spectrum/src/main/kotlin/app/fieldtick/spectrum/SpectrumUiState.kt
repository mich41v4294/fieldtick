package app.fieldtick.spectrum

import androidx.compose.runtime.Immutable
import app.fieldtick.signal.spectrum.HintConfidence
import app.fieldtick.signal.spectrum.IsotopeHint
import app.fieldtick.signal.spectrum.IsotopeIdentification
import app.fieldtick.signal.spectrum.KuthGeometry
import app.fieldtick.signal.spectrum.KuthResult
import app.fieldtick.signal.spectrum.Peak
import app.fieldtick.signal.spectrum.Series
import app.fieldtick.signal.spectrum.SourceHint
import app.fieldtick.signal.spectrum.SpectrumData

/**
 * A spectrum ready to plot. [SpectrumData] holds `DoubleArray`s (no structural equality), so identity for
 * recomposition and plot pre-computation is `id` + `version`: bump [version] whenever the counts change
 * (e.g. on every device refresh), keep it when only unrelated UI state changes.
 */
@Immutable
class SpectrumSeries(
    val id: String,
    val version: Long,
    val data: SpectrumData,
    /** Shown in the legend, e.g. "This spectrum", "Background · 1 h", "Monazite pebble". */
    val label: String,
    /** Wall-clock accumulation time, s (device "duration"); null if unknown — live time is then used. */
    val realTimeS: Double? = null,
) {
    override fun equals(other: Any?): Boolean = other is SpectrumSeries && other.id == id && other.version == version
    override fun hashCode(): Int = id.hashCode() * 31 + version.hashCode()
    override fun toString(): String = "SpectrumSeries($id@$version, $label)"
}

/**
 * What the screen shows: the connected detector's spectrum (source / auto-refresh / reset / save controls), or a
 * stored [SNAPSHOT] (read-only: export and share only; the subtitle describes the snapshot).
 */
enum class SpectrumMode { LIVE, SNAPSHOT }

/** Which device spectrum is shown. */
enum class SpectrumSource { ACCUMULATED, SINCE_RESET }

enum class YScale { LINEAR, LOG }

/** Y unit: raw counts per channel, or count rate per keV (live-time and bin-width normalised). */
enum class YUnit { COUNTS, CPS_PER_KEV }

enum class SpectrumExportFormat(val label: String, val extension: String) {
    RADIACODE_XML("RadiaCode XML", "xml"),
    N42("N42 (ANSI)", "n42"),
    CSV("CSV", "csv"),
}

/** Series that can be toggled as marker groups in the plot (in chip order). */
val MarkerSeries: List<Series> = listOf(Series.U238, Series.TH232, Series.K40, Series.CS137, Series.AM241)

/** View options; persisted by the integration layer (they survive navigation). */
@Immutable
data class SpectrumViewOptions(
    val yScale: YScale = YScale.LOG,
    val yUnit: YUnit = YUnit.COUNTS,
    /** Resolution-adaptive moving average (window ≈ ½ FWHM). */
    val smooth: Boolean = false,
    /** Overlay the background spectrum (live-time normalised). */
    val showBackground: Boolean = true,
    /** Plot (current − background); requires a background with the same channel count. */
    val subtractBackground: Boolean = false,
    /** Overlay the compare snapshot when one is selected. */
    val showCompare: Boolean = true,
    val markers: Set<Series> = setOf(Series.U238, Series.TH232, Series.K40),
    val showPeaks: Boolean = true,
    /** Shade the K 1370–1570, U 1660–1860 and Th 2410–2810 keV windows. */
    val showRois: Boolean = false,
)

/**
 * Results of the (CPU-heavy) analysis, computed by the integration layer off the main thread — see
 * [SpectrumAnalysis.analyze]. [basedOnVersion] is the [SpectrumSeries.version] it was computed from.
 */
@Immutable
data class SpectrumAnalysisResult(
    val hint: IsotopeHint?,
    val peaks: List<Peak>,
    /** True when the hint was computed on the background-subtracted spectrum (recommended). */
    val hintBackgroundSubtracted: Boolean,
    /** True when the peaks were searched on the background-subtracted spectrum. */
    val peaksBackgroundSubtracted: Boolean,
    val basedOnVersion: Long,
    /** Chain identification (null when not computed). INDICATIVE. */
    val identification: IsotopeIdentification? = null,
    /** K/U/Th concentration estimate; null without a background or a usable calibration. INDICATIVE. */
    val kuth: KuthResult? = null,
    /** Rough default or user calibration is in use (see [KuthResult.calibration]); false = no sensitivity available. */
    val kuthAvailable: Boolean = false,
)

/** An in-app energy calibration on the spectrum: its version and date, and whether it is stale. */
@Immutable
data class CalibrationBadge(
    val version: Int?,
    /** When the in-app calibration was made, epoch ms; null = unknown. */
    val madeWallMs: Long?,
    /** The detector's own coefficients have changed since it was made, so it may no longer fit. */
    val stale: Boolean,
)

@Immutable
data class SpectrumUiState(
    /** The current device spectrum (accumulated or since-reset, per [source]); null before the first read. */
    val spectrum: SpectrumSeries? = null,
    val background: SpectrumSeries? = null,
    val compare: SpectrumSeries? = null,
    val source: SpectrumSource = SpectrumSource.ACCUMULATED,
    val view: SpectrumViewOptions = SpectrumViewOptions(),
    val analysis: SpectrumAnalysisResult? = null,
    /** True while analysis for the latest spectrum is running (a subtle progress hint is shown). */
    val analyzing: Boolean = false,
    /** Auto-refresh interval, s (one of [AutoRefreshChoices]); 0 = paused. */
    val autoRefreshS: Int = 10,
    /** Detector connected and spectrum refreshing. */
    val live: Boolean = false,
    /** Short device label, e.g. "RC-110 · RC-110-001234". */
    val deviceLabel: String? = null,
    /** Sunlight / high-contrast mode (DisplayConfig.sunlightMode): thicker lines, stronger grid. */
    val highContrast: Boolean = false,
    /** Busy flags for export / share / save so buttons show progress and don't double-fire. */
    val busy: Boolean = false,
    /** Pre-filled name in the "Save snapshot" dialog, e.g. "Spectrum 23 Dec 14:05". */
    val defaultSnapshotName: String = "",
    /** Live device spectrum or a stored snapshot. */
    val mode: SpectrumMode = SpectrumMode.LIVE,
    /** [SpectrumMode.SNAPSHOT]: when the snapshot was taken (end of accumulation), epoch ms; null = unknown. */
    val snapshotWallMs: Long? = null,
    /** [SpectrumMode.SNAPSHOT]: the snapshot's name (its default name when unnamed), shown as the title. */
    val snapshotName: String? = null,
    /** The connected detector has no spectrometer (live view unavailable; stored snapshots still open). */
    val noSpectrometer: Boolean = false,
    /** Number of K/U/Th reference samples the user has stored (0 = rough defaults). */
    val kuthReferences: Int = 0,
    val kuthGeometry: KuthGeometry = KuthGeometry.GROUND_2PI,
    /**
     * An in-app energy calibration is in use for this spectrum (live) or was when it was saved (snapshot); null = the
     * detector's own calibration (or not recorded). Shown as a chip above the plot only when set.
     */
    val calibration: CalibrationBadge? = null,
) {
    val isSnapshot: Boolean get() = mode == SpectrumMode.SNAPSHOT

    /**
     * The spectrum carries the "energy = channel number" marker (audio-input detector before its two-peak calibration):
     * the plot shows a channel axis instead of keV, there are no isotope hints, lines or peaks, and the energy
     * calibration is offered instead.
     */
    val uncalibrated: Boolean get() = spectrum?.data?.isUncalibrated == true

    /** Effective subtraction: requested and possible. */
    val subtractionAvailable: Boolean
        get() = spectrum != null && background != null && background.data.channels == spectrum.data.channels &&
            background.data.liveTimeS > 0 && spectrum.data.liveTimeS > 0

    companion object {
        val AutoRefreshChoices = listOf(5, 10, 30)
    }
}

/** Callbacks of [SpectrumScreen]. All have no-op defaults so previews/tests can pass [SpectrumActions.None]. */
interface SpectrumActions {
    fun onSourceChange(source: SpectrumSource) {}
    fun onViewChange(view: SpectrumViewOptions) {}
    fun onAutoRefreshChange(seconds: Int) {}
    /** Confirmed by the user in a dialog before this is called. */
    fun onResetSpectrum() {}
    fun onSaveSnapshot(name: String, markAsBackground: Boolean) {}
    fun onExport(format: SpectrumExportFormat) {}
    fun onShare() {}
    fun onOpenSnapshots() {}
    /** Opens the energy calibration wizard (live spectrum only). */
    fun onOpenCalibration() {}
    fun onClearCompare() {}

    /** Stores the current spectrum (minus background) as a K/U/Th reference sample of known concentration. */
    fun onAddKuthReference(kPercent: Double, uPpm: Double, thPpm: Double) {}
    fun onClearKuthReferences() {}
    fun onKuthGeometryChange(geometry: KuthGeometry) {}

    object None : SpectrumActions
}

// ---------------------------------------------------------------------------------------------
// Snapshot list
// ---------------------------------------------------------------------------------------------

@Immutable
data class SnapshotItem(
    val id: String,
    val name: String,
    val wallMs: Long,
    val durationS: Double,
    val totalCounts: Double,
    val hint: SourceHint? = null,
    val confidence: HintConfidence? = null,
    val isBackground: Boolean = false,
    val isCompared: Boolean = false,
    /** Optional detector label; shown when snapshots come from more than one device. */
    val device: String? = null,
)

@Immutable
data class SpectrumListUiState(
    val items: List<SnapshotItem> = emptyList(),
    val loading: Boolean = false,
)

interface SpectrumListActions {
    fun onBack() {}
    fun onOpen(id: String) {}
    /** Select (or deselect) this snapshot as the compare overlay. */
    fun onToggleCompare(id: String) {}
    fun onSetBackground(id: String) {}
    fun onRename(id: String, newName: String) {}
    /** Confirmed by the user in a dialog before this is called. */
    fun onDelete(id: String) {}
    fun onExport(id: String, format: SpectrumExportFormat) {}
    /** Opens the system file picker for importing spectrum files (RadiaCode XML / ANSI N42.42). */
    fun onImport() {}

    object None : SpectrumListActions
}
