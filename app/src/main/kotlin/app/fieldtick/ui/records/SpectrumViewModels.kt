package app.fieldtick.ui.records

import androidx.lifecycle.viewModelScope
import app.fieldtick.R
import app.fieldtick.detector.DEFAULT_DRIVER
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.spectrum.R as SpR
import app.fieldtick.data.db.SpectrumSnapshot
import app.fieldtick.data.db.calibrationProvenance
import app.fieldtick.data.db.SpectrumSummary
import app.fieldtick.data.storage.FileStore
import app.fieldtick.detector.Capability
import app.fieldtick.engine.SurveyState
import app.fieldtick.export.ExportSpectrum
import app.fieldtick.importer.ImportErrorCode
import app.fieldtick.importer.ImportException
import app.fieldtick.importer.ImportStrings
import app.fieldtick.importer.SpectrumImport
import app.fieldtick.model.LinkState
import app.fieldtick.engine.Spectrum
import app.fieldtick.sessions.format.SessionFormat
import app.fieldtick.signal.spectrum.IsotopeHint
import app.fieldtick.signal.spectrum.KuthDefaults
import app.fieldtick.signal.spectrum.KuthGeometry
import app.fieldtick.signal.spectrum.KuthReference
import app.fieldtick.signal.spectrum.KuthSensitivity
import app.fieldtick.signal.spectrum.KuthWindows
import app.fieldtick.signal.spectrum.EnergyCalibration
import app.fieldtick.signal.spectrum.SpectrumData
import app.fieldtick.spectrum.CalibrationBadge
import app.fieldtick.spectrum.SnapshotItem
import app.fieldtick.spectrum.SpectrumActions
import app.fieldtick.spectrum.SpectrumAnalysis
import app.fieldtick.spectrum.SpectrumAnalysisResult
import app.fieldtick.spectrum.SpectrumExportFormat
import app.fieldtick.spectrum.SpectrumListActions
import app.fieldtick.spectrum.SpectrumListUiState
import app.fieldtick.spectrum.SpectrumMode
import app.fieldtick.spectrum.SpectrumSeries
import app.fieldtick.spectrum.SpectrumSource
import app.fieldtick.spectrum.SpectrumUiState
import app.fieldtick.spectrum.SpectrumViewOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** Runs the CPU-heavy analysis; injectable so tests can count calls. */
fun interface SpectrumAnalyzer {
    fun analyze(spectrum: SpectrumSeries, background: SpectrumSeries?, subtractForPeaks: Boolean): SpectrumAnalysisResult

    /** Same with the K/U/Th [kuth] sensitivity (user calibration or rough default); analyzers that ignore it just forward. */
    fun analyze(spectrum: SpectrumSeries, background: SpectrumSeries?, subtractForPeaks: Boolean, kuth: KuthSensitivity?): SpectrumAnalysisResult =
        analyze(spectrum, background, subtractForPeaks)

    companion object {
        val Default: SpectrumAnalyzer = object : SpectrumAnalyzer {
            override fun analyze(spectrum: SpectrumSeries, background: SpectrumSeries?, subtractForPeaks: Boolean) =
                SpectrumAnalysis.analyze(spectrum, background, subtractForPeaks)

            override fun analyze(spectrum: SpectrumSeries, background: SpectrumSeries?, subtractForPeaks: Boolean, kuth: KuthSensitivity?) =
                SpectrumAnalysis.analyze(spectrum, background, subtractForPeaks, kuthSensitivity = kuth)
        }
    }
}

/** Localised labels the ViewModels put into plotted series / default names. */
data class SpectrumLabels(
    val current: String = "This spectrum",
    val background: String = "Background",
    /** Prefix of default snapshot names ("Spectrum 23 Dec 14:05" / "Spektrum 23. 12. 14:05"). */
    val snapshotPrefix: String = "Spectrum",
    val locale: Locale = Locale.getDefault(),
    /** `java.time` pattern of the date in default snapshot names (per locale, from resources). */
    val datePattern: String = "d MMM HH:mm",
)

internal object SpectrumSeriesFactory {
    fun liveTime(s: SpectrumSnapshot): Double = s.liveTimeS?.takeIf { it > 0 } ?: s.realTimeS

    /** Analysis form of a stored spectrum: its stored (lower-edge) coefficients become the channel-centre calibration. */
    fun data(s: SpectrumSnapshot): SpectrumData? =
        if (s.counts.isEmpty() || liveTime(s) <= 0) null
        else SpectrumData.fromCounts(s.counts, liveTime(s), EnergyCalibration.fromStored(s.calibrationCoefficients()))

    fun series(prefix: String, s: SpectrumSnapshot, label: String): SpectrumSeries? =
        data(s)?.let { SpectrumSeries("$prefix-${s.id}", 1, it, label, s.realTimeS) }

    fun deviceLabel(model: String?, serial: String?): String? {
        val m = SessionFormat.shortModel(model, serial)
        return listOfNotNull(m, serial?.ifBlank { null }).distinct().joinToString(" · ").ifBlank { null }
    }

    fun defaultName(labels: SpectrumLabels, wallMs: Long, zone: ZoneId): String {
        val formatter = runCatching { DateTimeFormatter.ofPattern(labels.datePattern, labels.locale) }
            .getOrElse { DateTimeFormatter.ofPattern("d MMM HH:mm", labels.locale) } // a broken translation
        return labels.snapshotPrefix + " " + formatter.format(Instant.ofEpochMilli(wallMs).atZone(zone))
    }
}

/** Detector firmware recorded with session [sessionId] (null when unknown or the session is gone). */
internal suspend fun sessionFirmware(store: RecordsStore, sessionId: Long): String? =
    store.observeSession(sessionId).first()?.firmware?.trim()?.ifEmpty { null }

// =================================================================================================
// Spectrum (live device spectrum or a stored snapshot)
// =================================================================================================

/**
 * @param snapshotId null = the connected detector's spectrum (refreshed every `autoRefreshS` while the
 *   screen is visible — see [setVisible] — and the detector is connected); otherwise a stored snapshot.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SpectrumViewModel(
    private val snapshotId: Long?,
    private val store: RecordsStore,
    private val device: SpectrumDevice,
    private val prefs: RecordsPrefs,
    private val files: FileStore,
    appScope: CoroutineScope,
    dispatchers: RecordsDispatchers = RecordsDispatchers(),
    private val analyzer: SpectrumAnalyzer = SpectrumAnalyzer.Default,
    private val labels: SpectrumLabels = SpectrumLabels(),
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val clock: () -> Long = System::currentTimeMillis,
) : RecordsViewModel(appScope, dispatchers), SpectrumActions {

    private class LiveRead(val spectrum: Spectrum, val accumulated: Boolean, val readAtWallMs: Long, val version: Long)

    private val visible = MutableStateFlow(false)
    private val refreshTrigger = MutableStateFlow(0)
    private val live = MutableStateFlow<LiveRead?>(null)
    private val snapshot = MutableStateFlow<SpectrumSnapshot?>(null)
    private val background = MutableStateFlow<SpectrumSnapshot?>(null)
    private val compare = MutableStateFlow<SpectrumSnapshot?>(null)
    private val analysis = MutableStateFlow<SpectrumAnalysisResult?>(null)
    private val analyzing = MutableStateFlow(false)
    private val busy = MutableStateFlow(false)
    private var version = 0L
    private var failureReported = false

    /** Number of analyses started (diagnostics / tests). */
    @Volatile var analysisRuns: Int = 0
        private set

    val isLive: Boolean get() = snapshotId == null

    private val connected: Flow<Boolean> = device.state.map { isConnected(it) }.distinctUntilChanged()

    private val serial: Flow<String?> = if (snapshotId == null) {
        // The detector's storage key: backgrounds are per unit (and per driver), never shared across detectors.
        device.state.map { it.device?.storageKey?.ifBlank { null } }.distinctUntilChanged()
    } else {
        snapshot.map { it?.deviceKey?.ifBlank { null } ?: it?.deviceSerial?.ifBlank { null } }.distinctUntilChanged()
    }

    private val currentSeries: StateFlow<SpectrumSeries?> = combine(live, snapshot) { l, s ->
        if (snapshotId == null) {
            l?.let { r ->
                val sp = r.spectrum
                SpectrumSeries(
                    "live", r.version,
                    SpectrumData.fromCounts(sp.counts, sp.durationS.toDouble(), sp.calibration),
                    labels.current, sp.durationS.toDouble(),
                )
            }
        } else {
            s?.let { SpectrumSeriesFactory.series("snap", it, it.name.ifBlank { labels.current }) }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val backgroundSeries: StateFlow<SpectrumSeries?> = background.map { b ->
        b?.let { SpectrumSeriesFactory.series("bg", it, labels.background + (it.name.ifBlank { null }?.let { n -> " · $n" } ?: "")) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val compareSeries: StateFlow<SpectrumSeries?> = compare.map { c ->
        c?.let { SpectrumSeriesFactory.series("cmp", it, it.name.ifBlank { labels.snapshotPrefix }) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private data class Chrome(
        val live: Boolean,
        val deviceLabel: String?,
        val highContrast: Boolean,
        val snapshotWallMs: Long? = null,
        val snapshotName: String? = null,
        val noSpectrometer: Boolean = false,
    )

    private val chrome: Flow<Chrome> = combine(device.state, snapshot, store.settings) { st, snap, settings ->
        if (snapshotId == null) {
            Chrome(
                isConnected(st), st.device?.let { SpectrumSeriesFactory.deviceLabel(it.model, it.serial) }, settings.display.sunlightMode,
                noSpectrometer = st.isRunning && st.device?.capabilities?.let { Capability.SPECTRUM !in it } == true,
            )
        } else {
            Chrome(
                false, snap?.let { SpectrumSeriesFactory.deviceLabel(it.deviceModel, it.deviceSerial) }, settings.display.sunlightMode,
                snap?.endWallMs, snap?.let { it.name.trim().ifEmpty { SpectrumSeriesFactory.defaultName(labels, it.endWallMs, zone) } },
            )
        }
    }

    private data class AnalysisInput(
        val spectrum: SpectrumSeries?,
        val background: SpectrumSeries?,
        val subtract: Boolean,
        val kuthReferences: String,
        val kuthGeometry: KuthGeometry,
        val model: String?,
    )

    private data class Plot(
        val spectrum: SpectrumSeries?,
        val background: SpectrumSeries?,
        val compare: SpectrumSeries?,
        val analysis: SpectrumAnalysisResult?,
        val analyzing: Boolean,
    )

    /** The in-app energy calibration of the shown spectrum (live read or saved snapshot), for the chip above the plot. */
    private val calibrationBadge: Flow<CalibrationBadge?> = combine(live, snapshot) { l, s ->
        val p = if (snapshotId == null) l?.spectrum?.provenance else s?.calibrationProvenance
        p?.takeIf { it.isInApp }?.let { CalibrationBadge(it.inAppVersion, it.inAppCreatedWallMs, it.stale) }
    }.distinctUntilChanged()

    val state: StateFlow<SpectrumUiState> = combine(
        combine(currentSeries, backgroundSeries, compareSeries, analysis, analyzing, ::Plot),
        prefs.spectrum,
        chrome,
        busy,
        calibrationBadge,
    ) { p, pr, c, b, cal ->
        SpectrumUiState(
            spectrum = p.spectrum,
            background = p.background,
            compare = p.compare,
            source = pr.source,
            view = pr.view,
            // While the next version is being analysed keep showing the previous result (versions only grow):
            // dropping it collapsed the hint card on every auto-refresh, which made the screen's scroll jump.
            analysis = p.analysis?.takeIf { p.spectrum != null && it.basedOnVersion <= p.spectrum.version },
            analyzing = p.analyzing,
            autoRefreshS = pr.autoRefreshS,
            live = c.live,
            deviceLabel = c.deviceLabel,
            highContrast = c.highContrast,
            busy = b,
            defaultSnapshotName = SpectrumSeriesFactory.defaultName(labels, clock(), zone),
            mode = if (snapshotId == null) SpectrumMode.LIVE else SpectrumMode.SNAPSHOT,
            snapshotWallMs = c.snapshotWallMs,
            snapshotName = c.snapshotName,
            noSpectrometer = c.noSpectrometer,
            kuthReferences = KuthReference.decodeAll(pr.kuthReferences).size,
            kuthGeometry = pr.kuthGeometry,
            calibration = cal,
        )
    }.stateIn(
        viewModelScope, SharingStarted.Eagerly,
        SpectrumUiState(
            source = prefs.spectrum.value.source, view = prefs.spectrum.value.view,
            mode = if (snapshotId == null) SpectrumMode.LIVE else SpectrumMode.SNAPSHOT,
        ),
    )

    init {
        if (snapshotId != null) {
            launchUi(R.string.rec_error_load) {
                val s = store.spectrum(snapshotId)
                if (s == null) message(R.string.rec_spectrum_not_found) else snapshot.value = s
            }
        } else {
            viewModelScope.launch { refreshLoop() }
        }
        // Background: the latest background spectrum of this detector (none when viewing the background itself).
        viewModelScope.launch {
            combine(serial, store.observeSpectra(), snapshot) { ser, list, snap ->
                if (snap?.isBackground == true) null else latestBackgroundId(list, ser)
            }.distinctUntilChanged().collectLatest { id ->
                background.value = id?.let { store.spectrum(it) }?.takeIf { it.id != snapshotId }
            }
        }
        // Compare overlay (selected in the snapshot list).
        viewModelScope.launch {
            combine(prefs.spectrum.map { it.compareId }.distinctUntilChanged(), store.observeSpectra().map { l -> l.mapTo(HashSet()) { it.id } }) { id, ids ->
                id?.takeIf { it in ids && it != snapshotId }
            }.distinctUntilChanged().collectLatest { id -> compare.value = id?.let { store.spectrum(it) } }
        }
        // Analysis: once per (spectrum version, background, subtraction) on the compute dispatcher.
        viewModelScope.launch {
            combine(
                currentSeries, backgroundSeries, prefs.spectrum.map { it.view.subtractBackground }.distinctUntilChanged(),
                prefs.spectrum.map { it.kuthReferences to it.kuthGeometry }.distinctUntilChanged(),
                chrome.map { it.deviceLabel?.substringBefore(" · ") }.distinctUntilChanged(),
            ) { s, b, sub, cal, model ->
                AnalysisInput(s, b, sub, cal.first, cal.second, model)
            }.distinctUntilChanged().collectLatest { (s, b, sub, refs, geo, model) ->
                if (s == null) {
                    analysis.value = null
                    analyzing.value = false
                    return@collectLatest
                }
                analyzing.value = true
                try {
                    analysisRuns++
                    val r = withContext(dispatchers.compute) {
                        runCatching {
                            // User calibration when the references determine it, else the rough default of this model.
                            val sens = KuthSensitivity.fromReferences(KuthReference.decodeAll(refs), geo) ?: KuthDefaults.forModel(model)
                            analyzer.analyze(s, b, sub, sens)
                        }.getOrNull()
                    }
                    analysis.value = r
                } finally {
                    analyzing.value = false
                }
            }
        }
    }

    /** Called by the route on lifecycle start/stop: the detector is only polled while the screen is visible. */
    fun setVisible(visible: Boolean) { this.visible.value = visible }

    private suspend fun refreshLoop() {
        combine(
            visible, connected,
            prefs.spectrum.map { it.source to it.autoRefreshS }.distinctUntilChanged(),
            refreshTrigger,
        ) { v, c, sa, _ -> Triple(v, c, sa) }
            .collectLatest { (v, c, sa) ->
                val (source, autoS) = sa
                if (!v || !c) return@collectLatest
                while (true) {
                    refreshOnce(source)
                    if (autoS <= 0) break
                    delay(autoS * 1000L)
                }
            }
    }

    private suspend fun refreshOnce(source: SpectrumSource) {
        val accumulated = source == SpectrumSource.ACCUMULATED
        device.read(accumulated)
            .onSuccess { sp ->
                failureReported = false
                when {
                    sp.truncated || sp.counts.isEmpty() -> Unit // keep the last good spectrum
                    sp.durationS <= 0 -> live.value = null // just reset: nothing accumulated yet
                    else -> live.value = LiveRead(sp, accumulated, clock(), ++version)
                }
            }
            .onFailure { e ->
                if (!failureReported) {
                    failureReported = true
                    message(R.string.rec_spectrum_read_failed, e.message ?: "")
                }
            }
    }

    // ---- actions --------------------------------------------------------------------------------

    override fun onSourceChange(source: SpectrumSource) {
        if (source == prefs.spectrum.value.source) return
        live.value = null
        prefs.updateSpectrum { it.copy(source = source) }
    }

    override fun onViewChange(view: SpectrumViewOptions) = prefs.updateSpectrum { it.copy(view = view) }
    override fun onAutoRefreshChange(seconds: Int) = prefs.updateSpectrum { it.copy(autoRefreshS = seconds.coerceAtLeast(0)) }
    override fun onClearCompare() = prefs.updateSpectrum { it.copy(compareId = null) }

    override fun onAddKuthReference(kPercent: Double, uPpm: Double, thPpm: Double) {
        val sp = currentSeries.value ?: return
        val rates = KuthWindows.rates(sp.data, backgroundSeries.value?.data) ?: return
        val ref = KuthReference(rates.cps, rates.variance, kPercent, uPpm, thPpm, sp.label)
        prefs.updateSpectrum { it.copy(kuthReferences = KuthReference.encodeAll(KuthReference.decodeAll(it.kuthReferences) + ref)) }
    }

    override fun onClearKuthReferences() = prefs.updateSpectrum { it.copy(kuthReferences = "") }
    override fun onKuthGeometryChange(geometry: KuthGeometry) = prefs.updateSpectrum { it.copy(kuthGeometry = geometry) }

    override fun onResetSpectrum() {
        if (snapshotId != null) return message(R.string.rec_spectrum_live_only)
        launchUi(R.string.rec_spectrum_reset_failed) {
            device.reset().getOrThrow()
            live.value = null
            message(R.string.rec_spectrum_reset_done)
            refreshTrigger.update { it + 1 }
        }
    }

    override fun onSaveSnapshot(name: String, markAsBackground: Boolean) {
        if (snapshotId != null) return message(R.string.rec_spectrum_live_only)
        if (!busy.compareAndSet(false, true)) return
        val finalName = name.trim().ifEmpty { state.value.defaultSnapshotName }
        // The engine reads a fresh spectrum of the selected source (since reset / accumulated) and stores it.
        val accumulated = prefs.spectrum.value.source == SpectrumSource.ACCUMULATED
        launchApp(R.string.rec_spectrum_save_failed) {
            try {
                val id = device.saveSnapshot(finalName, markAsBackground, accumulated).getOrThrow()
                check(id > 0) { "not saved" }
                message(if (markAsBackground) R.string.rec_spectrum_saved_background else R.string.rec_spectrum_saved, finalName)
            } finally {
                busy.value = false
            }
        }
    }

    private fun liveSnapshot(r: LiveRead, st: SurveyState, name: String, isBackground: Boolean): SpectrumSnapshot {
        val sp = r.spectrum
        return SpectrumSnapshot(
            sessionId = st.recording.activeSessionId,
            startWallMs = r.readAtWallMs - sp.durationS * 1000,
            endWallMs = r.readAtWallMs,
            realTimeS = sp.durationS.toDouble(),
            a0 = sp.a0, a1 = sp.a1, a2 = sp.a2,
            counts = sp.counts,
            deviceSerial = st.device?.serial.orEmpty(),
            deviceModel = st.device?.model.orEmpty(),
            deviceDriver = st.device?.driverId ?: DEFAULT_DRIVER,
            deviceKey = st.device?.storageKey.orEmpty(),
            name = name,
            isBackground = isBackground,
        ).copy(a3 = sp.a3, calibration = sp.provenance)
    }

    /** The shown spectrum as an export model (with its background for viewers that subtract). */
    private fun currentExport(): ExportSpectrum? {
        val bg = background.value
        if (snapshotId != null) return snapshot.value?.let { RecordsExports.exportSpectrum(it, bg) }
        val r = live.value ?: return null
        val st = device.state.value
        return RecordsExports.exportSpectrum(liveSnapshot(r, st, state.value.defaultSnapshotName, false), bg)
    }

    override fun onExport(format: SpectrumExportFormat) = export(format, share = false)
    override fun onShare() = export(SpectrumExportFormat.RADIACODE_XML, share = true)

    private fun export(format: SpectrumExportFormat, share: Boolean) {
        val exported = currentExport() ?: return message(R.string.rec_spectrum_nothing)
        if (!busy.compareAndSet(false, true)) return
        launchApp(R.string.rec_error_export) {
            try {
                // Firmware: the live detector's, or that of the session the snapshot was taken in (N42 records it).
                val firmware = if (snapshotId == null) device.state.value.device?.firmware
                else snapshot.value?.sessionId?.let { sessionFirmware(store, it) }
                val analysisNote = app.fieldtick.spectrum.AnalysisNote.text(analysis.value)
                val sp = exported.copy(
                    firmware = firmware?.trim()?.ifEmpty { null },
                    note = listOf(exported.note.trim(), analysisNote.orEmpty()).filter { it.isNotEmpty() }.joinToString("\n"),
                )
                val file = withContext(dispatchers.io) { RecordsExports.writeSpectrum(files, format, sp, zone) }
                val mime = RecordsExports.spectrumMime(format, forSaf = !share)
                emit(if (share) RecordsEffect.ShareFile(file, mime, subject = sp.name) else RecordsEffect.SaveFile(file, mime))
            } finally {
                busy.value = false
            }
        }
    }

    internal companion object {
        /** A detector that reads spectra is connected (gated on the SPECTRUM capability, never on the brand). */
        fun isConnected(s: SurveyState): Boolean = s.isRunning && s.link.state == LinkState.CONNECTED &&
            s.device?.has(Capability.SPECTRUM) == true

        /** Latest background of the detector with storage key [key]; none when unknown (another unit's calibration differs). */
        fun latestBackgroundId(list: List<SpectrumSummary>, key: String?): Long? =
            if (key.isNullOrBlank()) null
            else list.filter { it.isBackground && it.keyOrSerial == key }.maxByOrNull { it.endWallMs }?.id
    }
}

// =================================================================================================
// Snapshot list
// =================================================================================================

@OptIn(ExperimentalCoroutinesApi::class)
class SpectrumListViewModel(
    private val store: RecordsStore,
    private val prefs: RecordsPrefs,
    private val files: FileStore,
    appScope: CoroutineScope,
    dispatchers: RecordsDispatchers = RecordsDispatchers(),
    private val labels: SpectrumLabels = SpectrumLabels(),
    private val zone: ZoneId = ZoneId.systemDefault(),
    /** Localises importer error messages and default spectrum names; null = English (unit tests). */
    private val importStrings: ImportStrings? = null,
) : RecordsViewModel(appScope, dispatchers), SpectrumListActions {
    /**
     * Isotope hints, keyed by (snapshot id, background id it was computed against), computed lazily off the
     * main thread. A new/changed background of a detector re-keys (and so recomputes) its snapshots' hints.
     */
    private val hints = MutableStateFlow<Map<Pair<Long, Long?>, IsotopeHint?>>(emptyMap())

    private fun hintKey(s: SpectrumSummary, list: List<SpectrumSummary>): Pair<Long, Long?> =
        s.id to (if (s.isBackground) null else SpectrumViewModel.latestBackgroundId(list, s.keyOrSerial))

    val state: StateFlow<SpectrumListUiState> = combine(
        store.observeSpectra(), prefs.spectrum.map { it.compareId }.distinctUntilChanged(), hints,
    ) { list, cmp, h ->
        val multiDevice = list.map { it.deviceSerial }.filter { it.isNotBlank() }.distinct().size > 1
        SpectrumListUiState(
            items = list.map { s ->
                SnapshotItem(
                    id = s.id.toString(),
                    name = s.name.ifBlank { SpectrumSeriesFactory.defaultName(labels, s.endWallMs, zone) },
                    wallMs = s.endWallMs,
                    durationS = s.realTimeS,
                    totalCounts = s.totalCounts.toDouble(),
                    hint = h[hintKey(s, list)]?.hint,
                    confidence = h[hintKey(s, list)]?.confidence,
                    isBackground = s.isBackground,
                    isCompared = s.id == cmp,
                    device = if (multiDevice) SpectrumSeriesFactory.deviceLabel(s.deviceModel, s.deviceSerial) else null,
                )
            },
            loading = false,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SpectrumListUiState(loading = true))

    init {
        viewModelScope.launch {
            store.observeSpectra().collectLatest { list ->
                for (s in list) {
                    val key = hintKey(s, list)
                    if (key in hints.value) continue
                    val hint = withContext(dispatchers.compute) {
                        runCatchingCancellable {
                            val sp = store.spectrum(s.id) ?: return@runCatchingCancellable null
                            FindDetailViewModel.classify(sp, key.second?.let { store.spectrum(it) })
                        }.getOrNull()
                    }
                    hints.update { it + (key to hint) }
                }
            }
        }
    }

    private fun idOf(id: String): Long? = id.toLongOrNull()

    /**
     * Imports spectra from a user-picked file (RadiaCode/BecqMoni XML or ANSI N42.42 — the same
     * formats as the Import Hub, via the shared [SpectrumImport] parser). Duplicates of an already
     * saved measurement (same background flag, end time, channel count and total counts) are skipped.
     *
     * @param openStream opens the picked document; null when the provider refuses it.
     */
    fun onSpectrumFilePicked(displayName: String, openStream: () -> InputStream?) {
        if (!importBusy.compareAndSet(false, true)) return
        launchApp(SpR.string.sp_import_failed) {
            try {
                val parsed = try {
                    val input = openStream()
                    if (input == null) {
                        message(SpR.string.sp_import_unreadable)
                        return@launchApp
                    }
                    input.use { withContext(dispatchers.io) { SpectrumImport.parse(it, importStrings) } }
                } catch (e: ImportException) {
                    val fixed = when (e.code) {
                        ImportErrorCode.TOO_LARGE -> SpR.string.sp_import_too_large
                        ImportErrorCode.XML_ENTITY_FORBIDDEN -> SpR.string.sp_import_unsafe
                        ImportErrorCode.UNSUPPORTED_FORMAT -> SpR.string.sp_import_unsupported
                        else -> null
                    }
                    if (fixed != null) message(fixed) else message(SpR.string.sp_import_failed, e.message ?: e.javaClass.simpleName)
                    return@launchApp
                }
                val existing = store.observeSpectra().first()
                // Also catch two identical measurements inside the same file.
                val seen = HashSet<String>()
                fun signature(spectrum: ExportSpectrum, isBackground: Boolean) =
                    "$isBackground|${spectrum.endWallMs}|${spectrum.counts.size}|${spectrum.totalCounts}"
                fun duplicate(spectrum: ExportSpectrum, isBackground: Boolean): Boolean {
                    val sig = signature(spectrum, isBackground)
                    val dup = sig in seen || existing.any {
                        it.isBackground == isBackground && it.endWallMs == spectrum.endWallMs &&
                            it.channels == spectrum.counts.size && it.totalCounts == spectrum.totalCounts
                    }
                    if (!dup) seen += sig
                    return dup
                }
                var saved = 0
                var duplicates = 0
                for (item in parsed.items) {
                    val driver = SpectrumImport.inferDriver(parsed.formatLabel, item.spectrum)
                    if (duplicate(item.spectrum, item.isBackground)) {
                        duplicates++
                    } else {
                        store.saveSpectrum(SpectrumImport.toSnapshot(item.spectrum, item.isBackground, displayName, driver, importStrings))
                        saved++
                    }
                    // A RadiaCode XML file may carry its background as a nested layer.
                    item.spectrum.background?.let { bg ->
                        if (duplicate(bg, true)) duplicates++ else {
                            store.saveSpectrum(SpectrumImport.toSnapshot(bg, true, displayName, driver, importStrings))
                            saved++
                        }
                    }
                }
                if (saved > 0) message(SpR.string.sp_import_done, saved.toString())
                if (duplicates > 0) message(SpR.string.sp_import_duplicates, duplicates.toString())
                if (saved == 0 && duplicates == 0) message(SpR.string.sp_import_empty)
            } finally {
                importBusy.set(false)
            }
        }
    }

    private val importBusy = AtomicBoolean(false)

    override fun onToggleCompare(id: String) {
        val n = idOf(id) ?: return
        prefs.updateSpectrum { it.copy(compareId = if (it.compareId == n) null else n) }
    }

    override fun onSetBackground(id: String) {
        val n = idOf(id) ?: return
        launchApp {
            if (store.setBackgroundSpectrum(n)) message(R.string.rec_spectrum_background_set)
        }
    }

    override fun onRename(id: String, newName: String) {
        val n = idOf(id) ?: return
        launchApp {
            val note = store.spectrum(n)?.note.orEmpty()
            store.renameSpectrum(n, newName.trim(), note)
        }
    }

    override fun onDelete(id: String) {
        val n = idOf(id) ?: return
        launchApp(R.string.rec_error_delete) {
            if (store.deleteSpectrum(n)) {
                if (prefs.spectrum.value.compareId == n) prefs.updateSpectrum { it.copy(compareId = null) }
                message(R.string.rec_spectrum_deleted)
            }
        }
    }

    override fun onExport(id: String, format: SpectrumExportFormat) {
        val n = idOf(id) ?: return
        launchApp(R.string.rec_error_export) {
            val sp = store.spectrum(n) ?: return@launchApp message(R.string.rec_spectrum_not_found)
            val bg = if (sp.isBackground) null else sp.keyOrSerial.takeIf { it.isNotBlank() }?.let { store.latestBackground(it) }
            val export = RecordsExports.exportSpectrum(
                if (sp.name.isBlank()) sp.copy(name = SpectrumSeriesFactory.defaultName(labels, sp.endWallMs, zone)) else sp,
                bg,
                firmware = sp.sessionId?.let { sessionFirmware(store, it) },
            )
            val file = withContext(dispatchers.io) { RecordsExports.writeSpectrum(files, format, export, zone) }
            emit(RecordsEffect.SaveFile(file, RecordsExports.spectrumMime(format, forSaf = true)))
        }
    }
}
