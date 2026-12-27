package app.fieldtick.ui.checksource

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.data.CheckSourceRepository
import app.fieldtick.data.db.CheckRunRecord
import app.fieldtick.data.db.CheckSourceRecord
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.LinkState
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.signal.CheckPhase
import app.fieldtick.signal.CheckProgress
import app.fieldtick.signal.CheckResult
import app.fieldtick.signal.CheckSourceRunner
import app.fieldtick.signal.CheckSourceHistory
import app.fieldtick.signal.DriftState
import app.fieldtick.signal.RateEstimate
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the check-source screens need from storage (production: [CheckSourceRepository]; tests: a fake). */
interface CheckSourcePort {
    val sources: Flow<List<CheckSourceRecord>>
    val allRuns: Flow<List<CheckRunRecord>>
    suspend fun source(id: Long): CheckSourceRecord?
    suspend fun runs(sourceId: Long): List<CheckRunRecord>
    suspend fun addSource(name: String, note: String, halfLifeDays: Double?): Long?
    suspend fun updateSource(id: Long, name: String, note: String, halfLifeDays: Double?): Boolean
    suspend fun deleteSource(id: Long): Boolean
    suspend fun saveRun(run: CheckRunRecord): Long
    suspend fun deleteRun(id: Long): Boolean
    suspend fun recentBackground(driver: String, key: String, simulated: Boolean): CheckRunRecord?
}

class RepositoryCheckSourcePort(private val repo: CheckSourceRepository) : CheckSourcePort {
    override val sources get() = repo.observeSources()
    override val allRuns get() = repo.observeAllRuns()
    override suspend fun source(id: Long) = repo.source(id)
    override suspend fun runs(sourceId: Long) = repo.runs(sourceId)
    override suspend fun addSource(name: String, note: String, halfLifeDays: Double?) = repo.addSource(name, note, halfLifeDays)
    override suspend fun updateSource(id: Long, name: String, note: String, halfLifeDays: Double?) = repo.updateSource(id, name, note, halfLifeDays)
    override suspend fun deleteSource(id: Long) = repo.deleteSource(id)
    override suspend fun saveRun(run: CheckRunRecord) = repo.saveRun(run)
    override suspend fun deleteRun(id: Long) = repo.deleteRun(id)
    override suspend fun recentBackground(driver: String, key: String, simulated: Boolean) =
        repo.recentBackground(driver, key, simulated, REUSABLE_BACKGROUND_MAX_AGE_MS)
}

/** The detector the app is connected to right now, as far as a check run cares. */
internal fun SurveyState.connectedDetector(): DetectorChoice? {
    val d = device ?: return null
    if (link.state != LinkState.CONNECTED) return null
    return DetectorChoice(d.driverId, d.storageKey, d.model, d.simulated, tail = null)
}

// ---- sources list and a source's history -------------------------------------------------------------------------

data class SourceCardUi(
    val source: CheckSourceRecord,
    val runCount: Int,
    val lastRunWallMs: Long?,
    /** The newest run on at least one detector is flagged. */
    val flagged: Boolean,
)

data class DetailUi(val source: CheckSourceRecord, val history: HistoryUi)

data class CheckSourceUiState(
    val loaded: Boolean = false,
    val sources: List<SourceCardUi> = emptyList(),
    val prefs: UiPrefs = UiPrefs(),
    val settings: CheckSourceSettings = CheckSourceSettings.from(UiPrefs()),
    /** Connected detector (null = none): enables "Run check". */
    val connected: DetectorChoice? = null,
    /** Set in detail mode; null while the source does not exist (deleted). */
    val detail: DetailUi? = null,
    val detailMissing: Boolean = false,
)

data class CsvExport(val fileName: String, val text: String)

/** Sources list ([sourceId] = null) or one source's history; both share the settings. */
class CheckSourceViewModel(
    private val port: CheckSourcePort,
    survey: StateFlow<SurveyState>,
    private val prefs: Flow<UiPrefs>,
    private val updatePrefs: suspend ((UiPrefs) -> UiPrefs) -> Unit,
    private val sourceId: Long?,
    private val nowWallMs: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val selectedDetector = MutableStateFlow<String?>(null)
    private val _exports = Channel<CsvExport>(Channel.BUFFERED)
    val exports: Flow<CsvExport> = _exports.receiveAsFlow()

    val state: StateFlow<CheckSourceUiState> = combine(
        port.sources, port.allRuns, prefs, survey.map { it.connectedDetector() }, selectedDetector,
    ) { sources, runs, p, connected, selected ->
        val settings = CheckSourceSettings.from(p)
        val bySource = runs.groupBy { it.sourceId }
        val cards = sources.map { s ->
            val mine = bySource[s.id].orEmpty()
            val flagged = mine.groupBy { DetectorChoice.idOf(it.deviceDriver, it.deviceKey, it.simulated) }.values.any { group ->
                CheckSourceHistory.evaluate(group.map(CheckSourceModel::point), s.halfLifeDays, settings.drift).lastOrNull()?.flagged == true
            }
            SourceCardUi(s, mine.size, mine.maxOfOrNull { it.wallMs }, flagged)
        }
        val detail = sourceId?.let { id ->
            sources.firstOrNull { it.id == id }?.let { s ->
                DetailUi(s, CheckSourceModel.build(s, bySource[id].orEmpty(), selected, connected?.id, settings.drift))
            }
        }
        CheckSourceUiState(true, cards, p, settings, connected, detail, detailMissing = sourceId != null && detail == null)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, CheckSourceUiState())

    fun selectDetector(id: String) { selectedDetector.value = id }

    fun addSource(name: String, note: String, halfLifeDays: Double?, onAdded: (Long) -> Unit = {}) {
        viewModelScope.launch { port.addSource(name, note, halfLifeDays)?.let(onAdded) }
    }

    fun updateSource(id: Long, name: String, note: String, halfLifeDays: Double?) {
        viewModelScope.launch { port.updateSource(id, name, note, halfLifeDays) }
    }

    fun deleteSource(id: Long) { viewModelScope.launch { port.deleteSource(id) } }

    fun deleteRun(id: Long) { viewModelScope.launch { port.deleteRun(id) } }

    fun update(transform: (UiPrefs) -> UiPrefs) { viewModelScope.launch { updatePrefs(transform) } }

    /** CSV of one source (or, with null, all) ready to be written to a file the user picks. */
    fun exportCsv(forSource: Long? = sourceId) {
        viewModelScope.launch {
            val settings = state.value.settings
            val sources = port.sources.first().filter { forSource == null || it.id == forSource }
            val runs = port.allRuns.first()
            val name = if (forSource != null && sources.size == 1) sources.single().name.filter { it.isLetterOrDigit() }.take(24).ifEmpty { "source" } else "all"
            _exports.send(CsvExport("fieldtick-check-source-$name-${java.time.LocalDate.ofEpochDay(nowWallMs() / 86_400_000L)}.csv", CheckSourceCsv.build(sources, runs, settings.drift)))
        }
    }

    companion object {
        fun factory(app: FieldTickApp, sourceId: Long?): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val g = app.graph
                val port = LazyPort { RepositoryCheckSourcePort(g.dataAsync().checkSources) }
                CheckSourceViewModel(port, g.state, g.uiPrefs.prefs, { t -> g.uiPrefs.update(t) }, sourceId)
            }
        }
    }
}

/** Resolves the data layer on first use, off the main thread (see [app.fieldtick.AppGraph.dataAsync]). */
internal class LazyPort(private val create: suspend () -> CheckSourcePort) : CheckSourcePort {
    override val sources: Flow<List<CheckSourceRecord>> = flow { emitAll(create().sources) }
    override val allRuns: Flow<List<CheckRunRecord>> = flow { emitAll(create().allRuns) }
    override suspend fun source(id: Long) = create().source(id)
    override suspend fun runs(sourceId: Long) = create().runs(sourceId)
    override suspend fun addSource(name: String, note: String, halfLifeDays: Double?) = create().addSource(name, note, halfLifeDays)
    override suspend fun updateSource(id: Long, name: String, note: String, halfLifeDays: Double?) = create().updateSource(id, name, note, halfLifeDays)
    override suspend fun deleteSource(id: Long) = create().deleteSource(id)
    override suspend fun saveRun(run: CheckRunRecord) = create().saveRun(run)
    override suspend fun deleteRun(id: Long) = create().deleteRun(id)
    override suspend fun recentBackground(driver: String, key: String, simulated: Boolean) = create().recentBackground(driver, key, simulated)
}

// ---- a guided run ----------------------------------------------------------------------------------------------

enum class RunStep { NO_DETECTOR, READY, BACKGROUND, PLACE_SOURCE, SOURCE, RESULT, SAVED }

data class ReusableBackground(val record: CheckRunRecord, val ageMs: Long)

data class CheckRunUiState(
    val step: RunStep = RunStep.NO_DETECTOR,
    val loaded: Boolean = false,
    val source: CheckSourceRecord? = null,
    val detector: DetectorChoice? = null,
    val reusable: ReusableBackground? = null,
    val progress: CheckProgress? = null,
    val targetPercent: Double = 3.0,
    val maxMinutes: Int = 10,
    /** The detector link dropped while counting; readings resume when it is back. */
    val waitingForDetector: Boolean = false,
    /** The detector's data stream restarted mid-run, so the run was dropped (readings would not be continuous). */
    val interrupted: Boolean = false,
    val temperatureC: Double? = null,
    val batteryPct: Int? = null,
    val result: CheckResult? = null,
    /** After saving: how this run compares with the reference. */
    val saved: HistoryRow? = null,
    val referenceRuns: Int = 3,
    val runsOnDetector: Int = 0,
)

sealed interface CheckRunEffect {
    data object Close : CheckRunEffect
}

/**
 * Drives one check run of [sourceId] over the survey engine without touching it: every new reading of the connected
 * detector is fed to a [CheckSourceRunner] (background → place the source → source → result), and a saved run is
 * compared with the source's reference.
 */
class CheckRunViewModel(
    private val port: CheckSourcePort,
    survey: StateFlow<SurveyState>,
    private val prefs: Flow<UiPrefs>,
    private val sourceId: Long,
    private val nowWallMs: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val _state = MutableStateFlow(CheckRunUiState())
    val state: StateFlow<CheckRunUiState> = _state

    private val _effects = Channel<CheckRunEffect>(Channel.BUFFERED)
    val effects: Flow<CheckRunEffect> = _effects.receiveAsFlow()

    private var runner: CheckSourceRunner? = null
    private var settings = CheckSourceSettings.from(UiPrefs())
    private var lastElapsed = Long.MIN_VALUE
    private var runDetector: DetectorChoice? = null
    private var reusedFrom: CheckRunRecord? = null
    private var backgroundFinishedWallMs = 0L
    private var latest: SurveyState = survey.value
    private var saving = false

    init {
        viewModelScope.launch { _state.update { it.copy(source = port.source(sourceId)) } }
        viewModelScope.launch { prefs.collect { p -> settings = CheckSourceSettings.from(p); refreshSettings() } }
        viewModelScope.launch { survey.collect { onSurvey(it) } }
    }

    private fun refreshSettings() = _state.update {
        it.copy(
            targetPercent = settings.config.targetRelativeUncertainty * 100.0,
            maxMinutes = (settings.config.sourceMaxMs / 60_000L).toInt(),
            referenceRuns = settings.drift.referenceRuns,
        )
    }

    private suspend fun onSurvey(s: SurveyState) {
        latest = s
        val connected = s.connectedDetector()
        val st = _state.value
        when (st.step) {
            RunStep.NO_DETECTOR, RunStep.READY -> {
                if (connected == null) {
                    _state.update { it.copy(step = RunStep.NO_DETECTOR, detector = null, reusable = null, loaded = true) }
                } else if (st.detector?.id != connected.id || st.step == RunStep.NO_DETECTOR) {
                    val reusable = port.recentBackground(connected.driver, connected.key, connected.simulated)
                        ?.let { ReusableBackground(it, (nowWallMs() - it.backgroundWallMs).coerceAtLeast(0)) }
                    val runs = port.runs(sourceId).count { DetectorChoice.idOf(it.deviceDriver, it.deviceKey, it.simulated) == connected.id }
                    _state.update { it.copy(step = RunStep.READY, detector = connected, reusable = reusable, runsOnDetector = runs, loaded = true) }
                }
            }
            RunStep.BACKGROUND, RunStep.PLACE_SOURCE, RunStep.SOURCE -> feed(s, connected)
            RunStep.RESULT, RunStep.SAVED -> Unit
        }
    }

    private fun feed(s: SurveyState, connected: DetectorChoice?) {
        val r = runner ?: return
        val same = connected != null && connected.id == runDetector?.id
        if (connected != null && !same) { // another detector took over: the run is no longer about the one it started with
            abort(interrupted = true)
            return
        }
        val reading = s.reading
        _state.update { it.copy(waitingForDetector = connected == null) }
        if (reading == null || connected == null) return
        if (reading.elapsedMs < lastElapsed) { // the survey restarted: its clock is not continuous with the run's
            abort(interrupted = true)
            return
        }
        if (reading.elapsedMs == lastElapsed) return
        lastElapsed = reading.elapsedMs
        val derived = s.device?.doseRateDerived == true
        val p = r.add(reading.elapsedMs, reading.cps, reading.cpsErrPct, if (derived) 0.0 else reading.doseRateMicroSvH)
        publish(p, s)
    }

    private fun publish(p: CheckProgress, s: SurveyState) {
        val step = when (p.phase) {
            CheckPhase.BACKGROUND -> RunStep.BACKGROUND
            CheckPhase.AWAIT_SOURCE -> RunStep.PLACE_SOURCE
            CheckPhase.SOURCE -> RunStep.SOURCE
            CheckPhase.DONE -> RunStep.RESULT
        }
        if (step == RunStep.PLACE_SOURCE && _state.value.step == RunStep.BACKGROUND) backgroundFinishedWallMs = nowWallMs()
        _state.update {
            it.copy(
                step = step, progress = p, result = p.result,
                temperatureC = s.device?.temperatureC ?: it.temperatureC, batteryPct = s.device?.batteryPct ?: it.batteryPct,
            )
        }
    }

    /** Starts: background first, or — [reuseBackground] — straight to "place the source". */
    fun start(reuseBackground: Boolean) {
        val st = _state.value
        val detector = st.detector ?: return
        if (st.step != RunStep.READY) return
        val reuse = if (reuseBackground) st.reusable?.record else null
        runDetector = detector
        reusedFrom = reuse
        lastElapsed = latest.reading?.elapsedMs ?: 0L
        runner = CheckSourceRunner(
            settings.config, startElapsedMs = lastElapsed,
            reusedBackground = reuse?.let { RateEstimate(it.backgroundCps, it.backgroundCpsSigma, 0.0, 0, it.backgroundDurationMs, 0.0) },
        )
        backgroundFinishedWallMs = reuse?.backgroundWallMs ?: 0L
        _state.update {
            it.copy(
                step = if (reuse != null) RunStep.PLACE_SOURCE else RunStep.BACKGROUND, progress = runner!!.progress, result = null,
                interrupted = false, waitingForDetector = false, saved = null,
            )
        }
    }

    /** The source is in place: count it. */
    fun beginSource() {
        val r = runner ?: return
        if (_state.value.step != RunStep.PLACE_SOURCE) return
        r.beginSource(lastElapsed)
        publish(r.progress, latest)
    }

    /** Ends the source count now; the result keeps the uncertainty reached so far. */
    fun finishNow() {
        val r = runner ?: return
        if (r.finish() != null) publish(r.progress, latest)
    }

    /** Throws the run away (nothing is saved). */
    fun cancel() {
        runner = null
        reload()
    }

    /** Back to the start screen (another run); looks the reusable background up again. */
    fun again() = reload()

    private fun reload() {
        _state.update { it.copy(step = RunStep.NO_DETECTOR, detector = null, progress = null, result = null, saved = null, interrupted = false, waitingForDetector = false) }
        viewModelScope.launch { onSurvey(latest) }
    }

    private fun abort(interrupted: Boolean) {
        runner = null
        reload()
        _state.update { it.copy(interrupted = interrupted) }
    }

    /** Back to the start screen after an aborted or discarded run. */
    fun close() { viewModelScope.launch { _effects.send(CheckRunEffect.Close) } }

    fun save() {
        val st = _state.value
        val result = st.result ?: return
        val detector = runDetector ?: return
        val source = st.source ?: return
        if (st.step != RunStep.RESULT || saving) return
        saving = true
        viewModelScope.launch {
            try {
                val now = nowWallMs()
                val bg = result.background
                val reused = reusedFrom
                val record = CheckRunRecord(
                    sourceId = source.id, deviceDriver = detector.driver, deviceKey = detector.key, deviceModel = detector.model,
                    simulated = detector.simulated, wallMs = now,
                    sourceCps = result.source.cps, sourceCpsSigma = result.source.sigma, sourceDurationMs = result.source.accumulatedMs,
                    backgroundCps = bg.cps, backgroundCpsSigma = bg.sigma,
                    backgroundDurationMs = reused?.backgroundDurationMs ?: bg.accumulatedMs,
                    backgroundWallMs = if (reused != null) reused.backgroundWallMs else backgroundFinishedWallMs.takeIf { it > 0 } ?: now,
                    backgroundReused = reused != null,
                    netCps = result.net.cps, netCpsSigma = result.net.sigma,
                    netDoseMicroSvH = result.net.doseMicroSvH, netDoseSigma = result.net.doseSigma,
                    stopReason = result.stopReason.name, targetRelativeUncertainty = settings.config.targetRelativeUncertainty,
                    temperatureC = st.temperatureC, batteryPct = st.batteryPct,
                )
                val id = port.saveRun(record)
                val history = CheckSourceModel.build(source, port.runs(sourceId), detector.id, detector.id, settings.drift)
                val row = history.rows.firstOrNull { it.run.id == id }
                runner = null
                _state.update { it.copy(step = RunStep.SAVED, saved = row, runsOnDetector = history.rows.size) }
            } finally {
                saving = false
            }
        }
    }

    companion object {
        fun factory(app: FieldTickApp, sourceId: Long): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val g = app.graph
                CheckRunViewModel(LazyPort { RepositoryCheckSourcePort(g.dataAsync().checkSources) }, g.state, g.uiPrefs.prefs, sourceId)
            }
        }
    }
}

/** True when a drift state is a flag (for wording and colours). */
val DriftState.isFlag: Boolean get() = this == DriftState.BELOW || this == DriftState.ABOVE
