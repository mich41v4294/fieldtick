package app.fieldtick.ui.calibration

import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.RestoreReport
import app.fieldtick.detector.RestoreStatus
import app.fieldtick.detector.SettingGroup
import app.fieldtick.detector.calibration.BackupResult
import app.fieldtick.detector.calibration.CalibrationDeviceWrite
import app.fieldtick.detector.calibration.CalibrationOrigin
import app.fieldtick.detector.calibration.CalibrationPeakRecord
import app.fieldtick.detector.calibration.CalibrationRecord
import app.fieldtick.detector.calibration.CalibrationStore
import app.fieldtick.detector.calibration.CalibrationWriteDecision
import app.fieldtick.detector.calibration.DriftEntry
import app.fieldtick.detector.calibration.WriteRefusal
import app.fieldtick.engine.Spectrum
import app.fieldtick.engine.SurveyCommands
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.LinkState
import app.fieldtick.signal.calibration.CalibrationFit
import app.fieldtick.signal.calibration.CalibrationSession
import app.fieldtick.signal.calibration.DriftCheck
import app.fieldtick.signal.calibration.FitDegree
import app.fieldtick.signal.calibration.FitKept
import app.fieldtick.signal.calibration.OffsetShift
import app.fieldtick.signal.calibration.ReferenceSource
import app.fieldtick.signal.calibration.SpectrumReading
import app.fieldtick.spectrum.calibration.CalPeakUi
import app.fieldtick.spectrum.calibration.CalSourceUi
import app.fieldtick.spectrum.calibration.CalibrationActions
import app.fieldtick.spectrum.calibration.CalibrationPage
import app.fieldtick.spectrum.calibration.CalibrationUiState
import app.fieldtick.spectrum.calibration.CaptureUi
import app.fieldtick.spectrum.calibration.CurrentCalibrationUi
import app.fieldtick.spectrum.calibration.DeviceWriteUi
import app.fieldtick.spectrum.calibration.DriftUi
import app.fieldtick.spectrum.calibration.FitUi
import app.fieldtick.spectrum.calibration.HistoryItemUi
import app.fieldtick.spectrum.calibration.HistoryOrigin
import app.fieldtick.spectrum.calibration.ResidualUi
import app.fieldtick.spectrum.calibration.WriteDialog
import app.fieldtick.spectrum.calibration.WriteProblem
import app.fieldtick.spectrum.calibration.WriteResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** What the wizard needs from the connected detector. */
interface CalibrationDevice {
    val state: StateFlow<SurveyState>
    /** The accumulated spectrum, with the calibration currently in effect (the in-app one when applied). */
    suspend fun readAccumulated(): Result<Spectrum>
    suspend fun <R> execute(command: DetectorCommand<R>): Result<R>
}

class EngineCalibrationDevice(override val state: StateFlow<SurveyState>, private val commands: SurveyCommands) : CalibrationDevice {
    override suspend fun readAccumulated() = commands.readSpectrum(accumulated = true)
    override suspend fun <R> execute(command: DetectorCommand<R>) = commands.executeDetector(command)
}

/**
 * Drives the energy calibration wizard: reads the detector's accumulated spectrum while a source is measured,
 * keeps the [CalibrationSession], and applies the result in the app or (gated, confirmed) on the detector.
 */
class CalibrationController(
    private val scope: CoroutineScope,
    private val device: CalibrationDevice,
    private val store: CalibrationStore,
    private val clock: () -> Long = System::currentTimeMillis,
    private val pollMs: Long = 2_000,
) : CalibrationActions {
    private val _ui = MutableStateFlow(CalibrationUiState())
    val ui: StateFlow<CalibrationUiState> = _ui.asStateFlow()

    private var session: CalibrationSession? = null
    private var identity: DetectorIdentity? = null
    private var deviceCoefficients: List<Double>? = null
    /**
     * The detector's own coefficients as its spectrum frames report them (the provenance of the last read). Staleness is
     * judged against these, the same source [app.fieldtick.engine.SurveyEngine] compares with, so a calibration made
     * from a read never looks "outdated" just because the settings registers print the numbers differently.
     */
    private var spectrumDeviceCoefficients: List<Double>? = null
    private var queue: List<ReferenceSource> = emptyList()
    private var queueIndex = 0
    private var poll: Job? = null
    private var deviceKey: String? = null

    init {
        scope.launch { device.state.collect { onDeviceState(it) } }
        scope.launch { store.book.collect { refreshCurrent() } }
        scope.launch { store.saveFailed.collect { failed -> _ui.update { it.copy(saveFailed = failed) } } }
    }

    private fun connected(s: SurveyState) =
        s.isRunning && s.link.state == LinkState.CONNECTED && s.device?.has(Capability.SPECTRUM) == true

    private suspend fun onDeviceState(s: SurveyState) {
        val key = s.device?.storageKey
        val isConnected = connected(s)
        _ui.update {
            it.copy(
                connected = isConnected,
                noSpectrometer = s.isRunning && s.device != null && !s.device.has(Capability.SPECTRUM),
                deviceLabel = s.device?.let { d -> listOf(d.model, d.serial).filter { x -> x.isNotBlank() }.joinToString(" · ").ifBlank { null } },
            )
        }
        if (key != deviceKey || (!isConnected && session != null)) {
            poll?.cancel()
            session = null
            identity = null
            deviceCoefficients = null
            spectrumDeviceCoefficients = null
            deviceKey = key
            if (!isConnected) { _ui.update { it.copy(page = CalibrationPage.SOURCES, capture = null, peaks = emptyList(), fit = null) }; refreshCurrent(); return }
        }
        if (isConnected && session == null) load()
        refreshCurrent()
    }

    /** Reads the spectrum (for the channel count and the calibration in effect) and the detector's own coefficients. */
    private suspend fun load() {
        val sp = device.readAccumulated().getOrNull() ?: return
        if (sp.counts.isEmpty() || sp.a1 <= 0.0) return
        spectrumDeviceCoefficients = sp.provenance?.deviceCoefficients
        val caps = device.state.value.device?.capabilities
        if (caps != null && Capability.DIAGNOSTICS in caps) {
            device.execute(DetectorCommand.ReadSettingsSnapshot).getOrNull()?.let { snap ->
                identity = snap.identity
                deviceCoefficients = snap.settings.energyCalibration
            }
        }
        // The spectrum's stored (lower-edge) coefficients, a3 included, as the analysis' channel-centre calibration.
        val old = sp.calibration
        // The wizard fits at most a quadratic, also for a detector with a cubic calibration (its a3 is then replaced).
        val maxDegree = (caps?.spectrum?.calibrationDegree ?: 2).coerceIn(1, 2)
        session = CalibrationSession(sp.channels, old, maxDegree = maxDegree)
        _ui.update { it.copy(oldCoefficients = sp.coefficients, channels = sp.channels, cubicDetector = (caps?.spectrum?.calibrationDegree ?: 2) >= 3 || sp.a3 != 0.0) }
        refresh()
    }

    // ---- pages -------------------------------------------------------------------------------------------

    override fun onGoToPage(page: CalibrationPage) {
        if (page == CalibrationPage.FIT) _ui.update { it.copy(degree = session?.suggestedDegree() ?: FitDegree.LINEAR, chartSource = null) }
        _ui.update { it.copy(page = page) }
        refresh()
    }

    override fun onToggleSource(source: ReferenceSource) {
        _ui.update { st -> st.copy(sources = st.sources.map { if (it.source == source) it.copy(selected = !it.selected) else it }) }
    }

    override fun onContinueToMeasure() {
        queue = _ui.value.selectedSources
        if (queue.isEmpty()) return
        queueIndex = 0
        showCapture(running = false)
        _ui.update { it.copy(page = CalibrationPage.MEASURE, nothingMeasured = false) }
    }

    private fun showCapture(running: Boolean, progress: app.fieldtick.signal.calibration.CaptureProgress? = null, channelsChangedTo: Int? = progress?.channelsChangedTo) {
        val src = queue.getOrNull(queueIndex) ?: return
        _ui.update {
            it.copy(
                capture = CaptureUi(
                    src, queueIndex + 1, queue.size, running, progress?.elapsedS ?: 0.0, progress?.totalCounts ?: 0L, progress?.windowCounts ?: 0L,
                    (progress?.fraction ?: 0.0).toFloat(), progress?.ready == true, progress?.restarted == true,
                    channels = it.channels, channelsChangedTo = channelsChangedTo, earlierCaptures = session?.captured?.size ?: 0,
                ),
            )
        }
    }

    override fun onStartCapture() {
        val s = session ?: return
        val src = queue.getOrNull(queueIndex) ?: return
        poll?.cancel()
        poll = scope.launch {
            val first = device.readAccumulated().getOrNull() ?: return@launch
            // The detector now has another channel count than when the wizard read it: nothing can be measured until
            // the wizard starts over with the new size (onRestartCapture).
            if (first.counts.size != s.channels) { showCapture(running = false, channelsChangedTo = first.counts.size); return@launch }
            s.startCapture(src, SpectrumReading(first.counts, first.durationS.toDouble()))
            showCapture(running = true)
            while (isActive) {
                delay(pollMs)
                val r = device.readAccumulated().getOrNull() ?: continue
                val p = s.update(SpectrumReading(r.counts, r.durationS.toDouble())) ?: continue
                if (p.channelsChangedTo != null) {
                    // Counts and calibration no longer line up: stop instead of silently stalling.
                    showCapture(running = false, progress = p)
                    break
                }
                showCapture(running = true, progress = p)
            }
        }
    }

    /**
     * After the detector's channel count changed: drops the session (its captures have the old size), reads the
     * detector again and starts over with the first chosen source.
     */
    override fun onRestartCapture() {
        poll?.cancel()
        session = null
        queueIndex = 0
        _ui.update { it.copy(capture = null, peaks = emptyList(), fit = null, chartSource = null, chartCounts = null) }
        scope.launch {
            load()
            if (session == null) return@launch
            showCapture(running = false)
            _ui.update { it.copy(page = CalibrationPage.MEASURE) }
        }
    }

    override fun onRetrySave() {
        store.retrySave()
    }

    override fun onStopCapture() {
        val s = session ?: return
        if (_ui.value.capture?.channelsChangedTo != null) return
        poll?.cancel()
        // One last read so the capture includes everything up to the tap.
        scope.launch {
            device.readAccumulated().getOrNull()?.let { r -> s.update(SpectrumReading(r.counts, r.durationS.toDouble())) }
            s.finishCapture()
            advance()
        }
    }

    override fun onSkipSource() {
        advance()
    }

    private fun advance() {
        queueIndex++
        if (queueIndex < queue.size) {
            showCapture(running = false)
        } else {
            val first = session?.captured?.firstOrNull()
            val none = session?.captured?.isNotEmpty() != true
            _ui.update { it.copy(page = if (none) CalibrationPage.SOURCES else CalibrationPage.PEAKS, nothingMeasured = none, capture = null, chartSource = first, selectedPeak = null) }
        }
        refresh()
    }

    // ---- peaks -------------------------------------------------------------------------------------------

    override fun onSelectPeak(energyKeV: Double) {
        _ui.update { it.copy(selectedPeak = if (it.selectedPeak == energyKeV) null else energyKeV) }
        _ui.value.peaks.firstOrNull { it.energyKeV == energyKeV }?.source?.let { src -> if (_ui.value.chartSource != null) _ui.update { it.copy(chartSource = src) } }
        refresh()
    }

    override fun onTogglePeak(energyKeV: Double, enabled: Boolean) {
        session?.setEnabled(energyKeV, enabled)
        refresh()
    }

    override fun onPlacePeak(channel: Double) {
        val e = _ui.value.selectedPeak ?: return
        session?.place(e, channel)
        refresh()
    }

    override fun onResetPeak(energyKeV: Double) {
        session?.resetPeak(energyKeV)
        refresh()
    }

    override fun onChartSource(source: ReferenceSource?) {
        _ui.update { it.copy(chartSource = source) }
        refresh()
    }

    override fun onDegree(degree: FitDegree) {
        _ui.update { it.copy(degree = degree) }
        refresh()
    }

    // ---- state building ----------------------------------------------------------------------------------

    private fun refresh() {
        val s = session
        val st = _ui.value
        if (s == null) { refreshCurrent(); return }
        val peaks = s.peaks.map {
            CalPeakUi(it.line.energyKeV, it.line.nuclide, it.source, it.expectedChannel, it.channel, it.channelSigma, it.fit?.significance, it.enabled && it.channel != null, it.note, it.manual)
        }
        val selected = peaks.count { it.enabled }
        val canQuad = s.quadraticPossible()
        val degree = if (st.degree == FitDegree.QUADRATIC && !canQuad) FitDegree.LINEAR else st.degree
        val fit = s.fit(degree)
        val chartSources = s.captured.toList()
        val chartSource = st.chartSource?.takeIf { it in s.captured } ?: if (st.page == CalibrationPage.FIT) null else chartSources.firstOrNull()
        val counts = chartCounts(s, chartSource, chartSources)
        _ui.update {
            it.copy(
                sources = ReferenceSource.entries.map { r -> CalSourceUi(r, it.sources.firstOrNull { x -> x.source == r }?.selected == true, r in s.captured) },
                peaks = peaks, selectedCount = selected, canQuadratic = canQuad, degree = degree,
                fit = fit?.let(::fitUi), chartSources = chartSources, chartSource = chartSource, chartCounts = counts,
                device = deviceUi(fit, it.device),
            )
        }
        refreshCurrent()
    }

    private fun chartCounts(s: CalibrationSession, source: ReferenceSource?, all: List<ReferenceSource>): DoubleArray? {
        if (source != null) return s.capture(source)?.counts
        if (all.isEmpty()) return null
        // Each capture scaled to its own tallest channel (above the low-energy noise edge) so none drowns the others.
        val out = DoubleArray(s.channels)
        for (r in all) {
            val c = s.capture(r)?.counts ?: continue
            val m = (s.channels / 40 until c.size).maxOfOrNull { c[it] }?.takeIf { it > 0 } ?: continue
            for (i in out.indices) out[i] += c[i] / m
        }
        return out.map { it * 1000.0 }.toDoubleArray()
    }

    /** Shown, compared, stored and written in the detector's (stored, lower-edge) convention. */
    private fun fitUi(f: CalibrationFit): FitUi {
        val stored = (f.storedCoefficients + listOf(0.0, 0.0, 0.0, 0.0)).take(4)
        val sigma = f.storedCoefficientSigma
        val sigmaA0 = sigma.firstOrNull() ?: Double.NaN
        val oldA0 = _ui.value.oldCoefficients.firstOrNull() ?: Double.NaN
        // The offset moved a lot, or is poorly determined: said on the fit page (a kept a0 has σ 0 and never trips either).
        val keptA0 = f.kept == FitKept.GAIN_ONLY
        return FitUi(
            f.degree, stored, sigma,
            f.residuals.map { ResidualUi(it.point.label, it.point.energyKeV, it.point.channel, it.residualKeV, it.residualSigmas) },
            f.reducedChi2, f.rmsResidualKeV, f.ndf, f.warnings, f.kept,
            largeOffsetShift = !keptA0 && OffsetShift.isLargeShift(oldA0, stored[0], sigmaA0),
            uncertainOffset = !keptA0 && OffsetShift.isUncertain(sigmaA0),
        )
    }

    /** The fit's coefficients as stored and written: the detector's lower-edge convention (see EnergyCalibration.fromStored). */
    private fun fitCoefficients(f: CalibrationFit): List<Double> = f.storedCoefficients

    private fun deviceUi(fit: CalibrationFit?, prev: DeviceWriteUi): DeviceWriteUi {
        val caps = device.state.value.device?.capabilities
        val key = deviceKey
        // A detector with a cubic calibration is never written: the wizard's quadratic would have to zero its a3.
        val supported = caps != null && Capability.ENERGY_CALIBRATION_WRITE in caps && Capability.SETTINGS_BACKUP in caps &&
            (caps.spectrum?.calibrationDegree ?: 2) <= 2
        val original = key?.let { store.of(it).deviceOriginal }
        var problem: WriteProblem? = null
        if (supported && fit != null) {
            val id = identity
            problem = if (id == null) WriteProblem.UNIT_UNKNOWN else when (
                (CalibrationDeviceWrite.plan(caps, id, fitCoefficients(fit), _ui.value.channels, true, deviceCoefficients) as? CalibrationWriteDecision.Refused)?.reason
            ) {
                null -> null
                WriteRefusal.NOT_SUPPORTED -> WriteProblem.NOT_SUPPORTED
                WriteRefusal.UNIT_UNKNOWN -> WriteProblem.UNIT_UNKNOWN
                WriteRefusal.NO_BACKUP -> WriteProblem.NO_BACKUP
                WriteRefusal.DEGREE_UNSUPPORTED -> WriteProblem.DEGREE_UNSUPPORTED
                WriteRefusal.CUBIC_DEVICE -> WriteProblem.NOT_SUPPORTED
                else -> WriteProblem.INVALID
            }
            // A fit that points to a wrong peak is the actionable reason (it also explains a non-increasing axis).
            if (suspect(fit) && (problem == null || problem == WriteProblem.INVALID)) problem = WriteProblem.POOR_FIT
        }
        return prev.copy(supported = supported, problem = problem, deviceCoefficients = deviceCoefficients, original = original)
    }

    private fun refreshCurrent() {
        val key = deviceKey ?: return
        val book = store.of(key)
        val active = book.active
        val current = if (active == null) {
            CurrentCalibrationUi(0, deviceCoefficients ?: _ui.value.oldCoefficients)
        } else {
            val dev = deviceCoefficients
            CurrentCalibrationUi(
                active.version, active.coefficients, active.createdWallMs, active.peaks.size, active.rmsResidualKeV,
                deviceChanged = app.fieldtick.detector.calibration.isStale(active, spectrumDeviceCoefficients ?: dev),
            )
        }
        _ui.update {
            it.copy(
                current = current, canUndo = book.canUndo,
                history = book.history.map { h ->
                    HistoryItemUi(
                        h.id, h.version, h.createdWallMs,
                        when (h.origin) { CalibrationOrigin.WIZARD -> HistoryOrigin.APP; CalibrationOrigin.DEVICE_WRITE -> HistoryOrigin.DEVICE_WRITE; CalibrationOrigin.DEVICE_RESTORE -> HistoryOrigin.DEVICE_RESTORE },
                        h.peaks.size, h.rmsResidualKeV, h.coefficients, active?.id == h.id,
                    )
                },
                device = it.device.copy(original = book.deviceOriginal),
                drift = it.drift.copy(log = book.drift.reversed().map { d -> d.wallMs to d.offsetKeV }),
            )
        }
    }

    private fun sameCoefficients(a: List<Double>, b: List<Double>): Boolean = app.fieldtick.detector.calibration.sameCalibrationCoefficients(a, b)

    // ---- apply, undo, history ----------------------------------------------------------------------------

    private fun template(fit: CalibrationFit, origin: CalibrationOrigin): CalibrationRecord {
        val s = session!!
        return CalibrationRecord(
            id = "", version = 0, createdWallMs = 0, origin = origin, coefficients = fit.storedCoefficients,
            coefficientSigma = fit.storedCoefficientSigma.take(fit.storedCoefficients.size), channels = s.channels,
            peaks = fit.residuals.map { CalibrationPeakRecord(it.point.channel, it.point.channelSigma, it.point.energyKeV, it.point.label) },
            rmsResidualKeV = fit.rmsResidualKeV, rSquared = fit.rSquared, warnings = fit.warnings.map { it.name },
            sources = s.captured.map { it.id }, deviceCoefficients = spectrumDeviceCoefficients ?: deviceCoefficients,
        )
    }

    override fun onApply(anyway: Boolean) {
        val s = session ?: return
        val key = deviceKey ?: return
        val fit = s.fit(_ui.value.degree) ?: return
        if (CalibrationFitUiBlock.blocked(fit)) return
        if (!fit.good && !anyway) { _ui.update { it.copy(confirmPoorApply = true) }; return }
        val saved = store.apply(key, store.newRecord(key, template(fit, CalibrationOrigin.WIZARD)))
        _ui.update { it.copy(confirmPoorApply = false, appliedVersion = saved.active?.version) }
        refreshCurrent()
    }

    override fun onDismissPoorApply() { _ui.update { it.copy(confirmPoorApply = false) } }

    /** The snackbar for an applied calibration was shown. */
    fun onAppliedShown() { _ui.update { it.copy(appliedVersion = null) } }

    override fun onUndo() { deviceKey?.let { store.undo(it) }; refreshCurrent() }
    override fun onUseDetectorCalibration() { deviceKey?.let { store.useDeviceCalibration(it) }; refreshCurrent() }
    override fun onReactivate(id: String) { deviceKey?.let { store.reactivate(it, id) }; refreshCurrent() }

    // ---- writing to the detector -------------------------------------------------------------------------

    override fun onAskWrite() {
        val d = _ui.value.device
        if (!d.supported || d.problem != null || _ui.value.fit == null) return
        _ui.update { it.copy(device = it.device.copy(dialog = WriteDialog.WRITE, result = null)) }
    }

    override fun onAskRestore() {
        if (_ui.value.device.original == null) return
        _ui.update { it.copy(device = it.device.copy(dialog = WriteDialog.RESTORE, result = null)) }
    }

    override fun onDismissWriteDialog() { _ui.update { it.copy(device = it.device.copy(dialog = null)) } }

    override fun onClearResult() { _ui.update { it.copy(device = it.device.copy(result = null)) } }

    override fun onConfirmWrite() {
        // Only from the open, confirmed dialog, once: a stray or repeated call never writes.
        if (_ui.value.device.dialog != WriteDialog.WRITE || _ui.value.device.busy) return
        val s = session ?: return
        val key = deviceKey ?: return
        val id = identity ?: return
        val fit = s.fit(_ui.value.degree) ?: return
        if (suspect(fit)) { _ui.update { it.copy(device = it.device.copy(dialog = null)) }; return }
        val caps = device.state.value.device?.capabilities
        val shown = deviceCoefficients
        _ui.update { it.copy(device = it.device.copy(dialog = null, busy = true, result = null)) }
        fun fail() = _ui.update { it.copy(device = it.device.copy(busy = false, result = WriteResult.FAILED)) }
        if (shown == null) { fail(); return }
        scope.launch {
            // What the detector holds right now (the dialog's values may be minutes old) becomes the backup; if it is
            // not what the dialog showed, nothing is written and the dialog's values are refreshed.
            val snap = device.execute(DetectorCommand.ReadSettingsSnapshot).getOrNull()
            val before = snap?.takeIf { it.identity.serial == id.serial && it.identity.model == id.model }?.settings?.energyCalibration
            if (before == null || !sameCoefficients(before, shown)) {
                if (before != null) deviceCoefficients = before
                fail(); refresh(); return@launch
            }
            val decision = CalibrationDeviceWrite.plan(caps, id, fitCoefficients(fit), s.channels, confirmed = true, currentDeviceCoefficients = before, wallMs = clock())
            if (decision !is CalibrationWriteDecision.Allowed) { fail(); return@launch }
            // The original is saved (durably) first, so a write that is interrupted can still be undone.
            val backup = store.backupDeviceOriginal(key, before)
            if (backup == BackupResult.NOT_SAVED) { fail(); return@launch }
            val created = backup == BackupResult.CREATED
            val result = device.execute(decision.command).map(::calibrationOutcome).getOrDefault(WriteResult.FAILED)
            when (result) {
                WriteResult.WRITTEN -> {
                    store.recordDeviceWrite(key, store.newRecord(key, template(fit, CalibrationOrigin.DEVICE_WRITE).copy(coefficients = decision.coefficients)), before)
                    rereadDevice()
                }
                WriteResult.MISMATCH -> rereadDevice() // keep the backup: the detector may hold something else now
                else -> if (created) store.dropDeviceOriginal(key)
            }
            _ui.update { it.copy(device = it.device.copy(busy = false, result = result)) }
            refresh()
        }
    }

    override fun onConfirmRestore() {
        if (_ui.value.device.dialog != WriteDialog.RESTORE || _ui.value.device.busy) return
        val s = session ?: return
        val key = deviceKey ?: return
        val id = identity ?: return
        val original = store.of(key).deviceOriginal ?: return
        val caps = device.state.value.device?.capabilities
        _ui.update { it.copy(device = it.device.copy(dialog = null, busy = true, result = null)) }
        val decision = CalibrationDeviceWrite.planRestoreOriginal(caps, id, original, s.channels, confirmed = true, wallMs = clock())
        if (decision !is CalibrationWriteDecision.Allowed) {
            _ui.update { it.copy(device = it.device.copy(busy = false, result = WriteResult.FAILED)) }
            return
        }
        scope.launch {
            val result = device.execute(decision.command).map(::calibrationOutcome).getOrDefault(WriteResult.FAILED)
            if (result == WriteResult.WRITTEN) {
                val rec = CalibrationRecord(
                    id = "", version = 0, createdWallMs = 0, origin = CalibrationOrigin.DEVICE_RESTORE, coefficients = decision.coefficients, channels = s.channels,
                    deviceCoefficients = spectrumDeviceCoefficients ?: deviceCoefficients,
                )
                store.recordDeviceRestore(key, store.newRecord(key, rec))
                rereadDevice()
            }
            _ui.update { it.copy(device = it.device.copy(busy = false, result = if (result == WriteResult.WRITTEN) WriteResult.RESTORED else result)) }
            refresh()
        }
    }

    /** Written and read back = WRITTEN (or the values were already there); a read-back difference = MISMATCH. */
    private fun calibrationOutcome(r: RestoreReport): WriteResult {
        val cal = r.results.filter { it.group == SettingGroup.CALIBRATION }
        return when {
            cal.isEmpty() -> WriteResult.FAILED
            cal.any { it.status == RestoreStatus.MISMATCH } -> WriteResult.MISMATCH
            cal.any { it.status == RestoreStatus.FAILED || it.status == RestoreStatus.SKIPPED } -> WriteResult.FAILED
            else -> WriteResult.WRITTEN
        }
    }

    private suspend fun rereadDevice() {
        device.execute(DetectorCommand.ReadSettingsSnapshot).getOrNull()?.let { deviceCoefficients = it.settings.energyCalibration }
        device.readAccumulated().getOrNull()?.let { sp ->
            spectrumDeviceCoefficients = sp.provenance?.deviceCoefficients
            _ui.update { it.copy(oldCoefficients = sp.coefficients) }
        }
    }

    // ---- drift -------------------------------------------------------------------------------------------

    override fun onDriftCheck() {
        val key = deviceKey ?: return
        _ui.update { it.copy(drift = it.drift.copy(checking = true, noPeak = false)) }
        scope.launch {
            val sp = device.readAccumulated().getOrNull()
            val reading = sp?.takeIf { it.a1 > 0 }?.let {
                DriftCheck.measure(DoubleArray(it.counts.size) { i -> it.counts[i].toDouble() }, it.calibration)
            }
            if (reading == null) {
                _ui.update { it.copy(drift = it.drift.copy(checking = false, noPeak = true, measuredKeV = null, offsetKeV = null)) }
            } else {
                store.addDrift(key, DriftEntry(clock(), reading.offsetKeV, reading.measuredSigmaKeV, store.of(key).active?.version ?: 0))
                _ui.update {
                    it.copy(drift = it.drift.copy(checking = false, noPeak = false, measuredKeV = reading.measuredKeV, offsetKeV = reading.offsetKeV, sigmaKeV = reading.measuredSigmaKeV, drifted = reading.drifted))
                }
                refreshCurrent()
            }
        }
    }

    /** Back inside the wizard: to the previous page. False when already on the first page (the caller leaves the screen). */
    fun back(): Boolean {
        val page = _ui.value.page
        if (page == CalibrationPage.SOURCES) return false
        poll?.cancel()
        val target = when (page) {
            CalibrationPage.FIT -> CalibrationPage.PEAKS
            else -> CalibrationPage.SOURCES
        }
        _ui.update { it.copy(page = target, capture = if (target == CalibrationPage.SOURCES) null else it.capture, chartSource = if (target == CalibrationPage.PEAKS) session?.captured?.firstOrNull() else it.chartSource) }
        refresh()
        return true
    }

    /** Stops polling (screen left). */
    fun close() { poll?.cancel() }
}

private object CalibrationFitUiBlock {
    fun blocked(f: CalibrationFit) = app.fieldtick.signal.calibration.FitWarning.NOT_MONOTONIC in f.warnings
}

/** A fit whose warnings point to a wrong or misplaced peak (same rule as [FitUi.suspect]): never written to a detector. */
private fun suspect(f: CalibrationFit): Boolean = f.warnings.any {
    it == app.fieldtick.signal.calibration.FitWarning.NOT_MONOTONIC ||
        it == app.fieldtick.signal.calibration.FitWarning.LARGE_RESIDUAL ||
        it == app.fieldtick.signal.calibration.FitWarning.HIGH_CHI2 ||
        it == app.fieldtick.signal.calibration.FitWarning.IMPLAUSIBLE_OFFSET
}
