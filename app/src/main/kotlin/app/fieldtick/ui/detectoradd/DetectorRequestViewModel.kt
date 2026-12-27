package app.fieldtick.ui.detectoradd

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.R
import app.fieldtick.capture.CaptureStash
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.model.feedback.GitHubIssues
import app.fieldtick.ui.connect.TextResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream

sealed interface DetectorRequestEvent {
    data class Message(val text: String) : DetectorRequestEvent
    /** Leave the flow and open the Connect sheet (the detector is already supported). */
    data object OpenConnect : DetectorRequestEvent
    /** Leave the flow and open the bug form (the user says it is supported but does not work). */
    data object OpenBugForm : DetectorRequestEvent
}

/** Drives the six steps; all device work goes through [port], all Android work through the small lambdas. */
class DetectorRequestViewModel(
    private val port: DetectorCapturePort,
    registry: DriverRegistry,
    experimentalDetectors: Flow<Boolean>,
    private val setExperimental: suspend (Boolean) -> Unit,
    private val stash: CaptureStash,
    private val openZip: (Uri) -> InputStream?,
    private val scheduleReminder: () -> Unit,
    private val text: TextResolver,
    private val handle: SavedStateHandle = SavedStateHandle(),
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val io: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
    /** How long a scan runs before it gives up and step 2 offers "Scan again". */
    private val discoverTimeoutMs: Long = DISCOVER_TIMEOUT_MS,
) : ViewModel() {
    private val entries = DetectorSupportCheck.entries(registry)
    @Volatile private var experimental = true

    private val _state = MutableStateFlow(restore())
    val state: StateFlow<DetectorRequestState> = _state.asStateFlow()

    private val events = Channel<DetectorRequestEvent>(Channel.BUFFERED)
    val effects: Flow<DetectorRequestEvent> = events.receiveAsFlow()

    private var discoverJob: Job? = null
    private var captureJob: Job? = null
    private var tickJob: Job? = null
    private var reviewJob: Job? = null

    init {
        viewModelScope.launch {
            experimentalDetectors.collect { on ->
                experimental = on
                _state.update { it.copy(precheck = precheck(it.query)) }
            }
        }
        viewModelScope.launch { refreshSaved() }
    }

    /** Step and answers survive process death; captured data does not (see [DetectorRequestLogic.resumeStep]). */
    private fun restore(): DetectorRequestState {
        val savedStep = handle.get<String>(KEY_STEP)?.let { runCatching { RequestStep.valueOf(it) }.getOrNull() } ?: RequestStep.START
        val transport = handle.get<String>(KEY_TRANSPORT)?.let { runCatching { RequestTransport.valueOf(it) }.getOrNull() }
        val step = DetectorRequestLogic.resumeStep(savedStep, transport != null, hasCapture = false)
        val query = handle.get<String>(KEY_QUERY).orEmpty()
        return DetectorRequestState(
            step = step,
            transport = transport,
            query = query,
            consent = handle.get<Boolean>(KEY_CONSENT) ?: false,
            resumed = savedStep != step,
        ).let { it.copy(precheck = precheckInitial(query)) }
    }

    private fun precheckInitial(query: String): SupportCheckResult = DetectorSupportCheck.check(query, entries, true)
    private fun precheck(query: String): SupportCheckResult = DetectorSupportCheck.check(query, entries, experimental)

    private fun persist(s: DetectorRequestState) {
        handle[KEY_STEP] = s.step.name
        handle[KEY_TRANSPORT] = s.transport?.name
        handle[KEY_QUERY] = s.query
        handle[KEY_CONSENT] = s.consent
    }

    private fun update(block: (DetectorRequestState) -> DetectorRequestState) {
        _state.update(block)
        persist(_state.value)
    }

    suspend fun refreshSaved() {
        val list = withContext(io) { stash.list().map(SavedRequests::of) }
        _state.update { it.copy(saved = list) }
    }

    // ---- step 1: check, transport, consent -------------------------------------------------------------

    fun setTransport(t: RequestTransport) = update { it.copy(transport = t) }

    fun setQuery(q: String) = update {
        val trimmed = q.take(MAX_QUERY)
        it.copy(query = trimmed, precheck = precheck(trimmed), precheckOverridden = false)
    }

    fun setConsent(on: Boolean) = update { it.copy(consent = on) }

    fun continueAnyway() = update { it.copy(precheckOverridden = true) }

    /** "It is supported but does not work": the bug form is the right place, not this flow. */
    fun requestBugForm() {
        events.trySend(DetectorRequestEvent.OpenBugForm)
    }

    fun connectSupported() {
        events.trySend(DetectorRequestEvent.OpenConnect)
    }

    /** "Turn on Experimental detectors" from the pre-check answer. */
    fun enableExperimental() {
        viewModelScope.launch {
            try {
                setExperimental(true)
                events.trySend(DetectorRequestEvent.Message(text.get(R.string.dreq_experimental_on)))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                events.trySend(DetectorRequestEvent.Message(text.get(R.string.dreq_generic_error)))
            }
        }
    }

    // ---- navigation --------------------------------------------------------------------------------------

    fun continueFlow() {
        val s = _state.value
        if (!DetectorRequestLogic.canContinue(s)) return
        when (s.step) {
            RequestStep.START -> { update { it.copy(step = RequestStep.DISCOVER, resumed = false) }; startDiscovery() }
            RequestStep.DISCOVER -> { stopDiscovery(); update { it.copy(step = RequestStep.CAPTURE) }; startCapture() }
            RequestStep.CAPTURE -> { update { it.copy(step = RequestStep.REVIEW, reviewLoading = true) }; loadReview() }
            RequestStep.REVIEW -> { update { it.copy(step = RequestStep.REPORT, report = ReportPhase.IDLE, written = null) }; writeZip() }
            RequestStep.REPORT -> update { it.copy(step = RequestStep.NEXT) }
            RequestStep.NEXT -> Unit
        }
    }

    /** System back / the arrow. Returns false when the flow itself should be left (the host decides). */
    fun back(): Boolean {
        val s = _state.value
        val prev = DetectorRequestLogic.previous(s.step) ?: return false
        if (s.step == RequestStep.NEXT) return false // finished: nothing to go back to, the host closes the flow
        when (s.step) {
            RequestStep.DISCOVER -> stopDiscovery()
            RequestStep.CAPTURE -> { stopCaptureJobs(); port.reset() }
            else -> Unit
        }
        update {
            when (s.step) {
                // Back from the capture throws it away and returns to the device list.
                RequestStep.CAPTURE -> it.copy(step = prev, selected = null, facts = null, failReason = null, markers = emptyList(), stage = null, stagesDone = emptySet(), frames = 0, elapsedSeconds = 0, capturePhase = CapturePhase.RUNNING, review = emptyList())
                RequestStep.REPORT -> it.copy(step = prev, written = null, report = ReportPhase.IDLE)
                else -> it.copy(step = prev)
            }
        }
        if (prev == RequestStep.DISCOVER) startDiscovery()
        return true
    }

    /** Throws the current capture away and returns to step 1 (the "Start over" and "Discard" actions). */
    fun startOver() {
        stopDiscovery(); stopCaptureJobs(); reviewJob?.cancel()
        port.reset()
        _state.update { DetectorRequestState(saved = it.saved) }
        persist(_state.value)
    }

    // ---- step 2: discovery -------------------------------------------------------------------------------

    private fun startDiscovery() {
        val t = _state.value.transport ?: return
        discoverJob?.cancel()
        update { it.copy(discovering = true, discoverTimedOut = false, candidates = emptyList(), selected = null, knownPicked = null) }
        val source: Flow<List<RequestCandidate>> = when {
            t.guide != null -> port.discover(t.guide)
            else -> combine(port.discover(DetectorGuideTransport.BLE), port.discover(DetectorGuideTransport.USB)) { a, b -> a + b }
        }
        discoverJob = viewModelScope.launch {
            try {
                // A scan that never ends is not an answer: after the timeout the step shows what to check and "Scan again".
                val finished = kotlinx.coroutines.withTimeoutOrNull(discoverTimeoutMs) {
                    source.collect { list -> _state.update { it.copy(candidates = list) } }
                    true
                }
                if (finished == null) _state.update { it.copy(discoverTimedOut = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                events.trySend(DetectorRequestEvent.Message(text.get(R.string.dreq_discover_failed)))
            } finally {
                _state.update { it.copy(discovering = false) }
            }
        }
    }

    fun rescan() = startDiscovery()

    fun stopDiscovery() {
        discoverJob?.cancel()
        discoverJob = null
        _state.update { it.copy(discovering = false) }
    }

    fun pick(c: RequestCandidate) {
        update {
            if (c.known) it.copy(knownPicked = c) else it.copy(selected = c, knownPicked = null)
        }
    }

    fun dismissKnown() = update { it.copy(knownPicked = null) }

    /** "It is a different detector": treat the device as unknown and carry on. */
    fun knownIsDifferent() {
        val c = _state.value.knownPicked ?: return
        update { it.copy(selected = c, knownPicked = null) }
    }

    // ---- step 3: capture ---------------------------------------------------------------------------------

    private fun startCapture() {
        val c = _state.value.selected ?: return
        stopCaptureJobs()
        update {
            it.copy(
                capturePhase = CapturePhase.RUNNING, stage = null, stagesDone = emptySet(), frames = 0, elapsedSeconds = 0,
                facts = null, failReason = null, markers = emptyList(),
            )
        }
        tickJob = viewModelScope.launch {
            while (true) {
                delay(1_000)
                _state.update { if (it.capturePhase == CapturePhase.RUNNING) it.copy(elapsedSeconds = it.elapsedSeconds + 1) else it }
            }
        }
        captureJob = viewModelScope.launch {
            try {
                port.capture(c, DetectorRequestLogic.LISTEN_SECONDS).collect(::onProgress)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onProgress(CaptureProgress.Failed(e.message.orEmpty(), partial = false))
            } finally {
                tickJob?.cancel()
            }
        }
    }

    private fun onProgress(p: CaptureProgress) {
        when (p) {
            is CaptureProgress.Stage -> _state.update {
                it.copy(stage = p.stage, stagesDone = it.stagesDone + CaptureStage.entries.filter { s -> s.ordinal < p.stage.ordinal }, frames = p.frames)
            }
            is CaptureProgress.Finished -> _state.update {
                it.copy(
                    capturePhase = CapturePhase.GUIDED, facts = p.facts, frames = p.facts.frameCount,
                    stagesDone = CaptureStage.entries.toSet(), stage = null,
                )
            }
            is CaptureProgress.Failed -> _state.update {
                it.copy(
                    capturePhase = CapturePhase.FAILED,
                    facts = if (p.partial) p.facts else null,
                    failReason = GitHubIssues.sanitise(p.reason, 120).ifBlank { null },
                    stage = null,
                )
            }
        }
    }

    /** "Skip": ends the listening early, keeping what was seen. */
    fun skipListening() {
        if (_state.value.capturePhase == CapturePhase.RUNNING) port.stopListening()
    }

    fun retryCapture() = startCapture()

    /** Failed capture, but the advertisement or something else was saved: continue with that part. */
    fun addMarker(action: GuidedAction?, note: String) {
        val s = _state.value
        if (s.capturePhase != CapturePhase.GUIDED && s.capturePhase != CapturePhase.RUNNING) return
        val cleanNote = note.take(MAX_MARKER_NOTE)
        port.mark(action?.name?.lowercase() ?: "note", cleanNote)
        update { it.copy(markers = it.markers + RequestMarker(nowMs(), action, cleanNote)) }
    }

    private fun stopCaptureJobs() {
        captureJob?.cancel(); captureJob = null
        tickJob?.cancel(); tickJob = null
    }

    // ---- step 4: review ----------------------------------------------------------------------------------

    private fun loadReview() {
        reviewJob?.cancel()
        reviewJob = viewModelScope.launch {
            try {
                val groups = port.review(_state.value.note)
                _state.update { it.copy(review = groups, reviewLoading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(reviewLoading = false) }
                events.trySend(DetectorRequestEvent.Message(text.get(R.string.dreq_generic_error)))
            }
        }
    }

    fun toggleGroup(group: CaptureGroup) = update {
        val g = it.review.firstOrNull { r -> r.group == group } ?: return@update it
        if (!g.optional) it else it.copy(excluded = if (group in it.excluded) it.excluded - group else it.excluded + group)
    }

    fun setNote(note: String) {
        _state.update { it.copy(note = note.take(DetectorRequestLogic.MAX_NOTE)) }
        reviewJob?.cancel()
        reviewJob = viewModelScope.launch {
            delay(NOTE_DEBOUNCE_MS)
            loadReview()
        }
    }

    // ---- step 5: report ----------------------------------------------------------------------------------

    private fun writeZip() {
        val s = _state.value
        update { it.copy(report = ReportPhase.SAVING) }
        viewModelScope.launch {
            try {
                val written = port.writeZip(s.included, s.note)
                _state.update { it.copy(written = written, report = ReportPhase.IDLE) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(report = ReportPhase.FAILED) }
            }
        }
    }

    fun retryZip() = writeZip()

    /** The user opened GitHub or shared the ZIP: the request is on its way. */
    fun markReported() = update { it.copy(report = ReportPhase.SAVED) }

    /** "Save for later": keeps the ZIP privately for 30 days and finishes the flow. */
    fun saveForLater() {
        val s = _state.value
        val written = s.written ?: return
        viewModelScope.launch {
            val kind = s.facts?.transport?.kind() ?: s.transport?.guide?.kind()
            val facts = SavedRequests.facts(
                firmware = s.facts?.firmware.orEmpty().take(40),
                transportOption = GitHubIssues.transportOption(kind),
                capabilities = s.facts?.capabilities.orEmpty().joinToString(", ").take(160),
                zipName = written.fileName,
            )
            val title = DetectorRequestLogic.displayModel(s.facts, s.selected, s.query).take(80)
            val saved = withContext(io) {
                val input = openZip(written.uri) ?: return@withContext null
                runCatching { stash.save(input, title, SavedRequests.transportOf(kind), facts) }.getOrNull()
            }
            if (saved == null) {
                events.trySend(DetectorRequestEvent.Message(text.get(R.string.dreq_save_failed)))
                return@launch
            }
            scheduleReminder()
            update { it.copy(savedForLater = true, step = RequestStep.NEXT) }
            refreshSaved()
        }
    }

    fun deleteSaved(id: String) {
        viewModelScope.launch {
            withContext(io) { stash.delete(id) }
            refreshSaved()
        }
    }

    fun savedRequestSent(id: String) = deleteSaved(id)

    override fun onCleared() {
        port.reset()
        super.onCleared()
    }

    companion object {
        private const val KEY_STEP = "dreq_step"
        private const val KEY_TRANSPORT = "dreq_transport"
        private const val KEY_QUERY = "dreq_query"
        private const val KEY_CONSENT = "dreq_consent"
        /** A scan stops after this long (BLE scans otherwise run until cancelled). */
        const val DISCOVER_TIMEOUT_MS = 30_000L
        const val MAX_QUERY = 80
        const val MAX_MARKER_NOTE = 140
        private const val NOTE_DEBOUNCE_MS = 600L

        fun factory(app: FieldTickApp): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val graph = app.graph
                DetectorRequestViewModel(
                    port = DetectorCaptureEngine.create(app),
                    registry = graph.drivers,
                    experimentalDetectors = graph.uiPrefs.prefs.map { it.experimentalDetectors },
                    setExperimental = { on -> graph.uiPrefs.update { it.copy(experimentalDetectors = on) } },
                    stash = SavedRequests.stash(app),
                    openZip = { uri -> app.contentResolver.openInputStream(uri) },
                    scheduleReminder = { SavedRequestWorker.schedule(app) },
                    text = TextResolver.of(app.resources),
                    handle = createSavedStateHandle(),
                )
            }
        }
    }
}

private fun DetectorGuideTransport.kind(): app.fieldtick.model.TransportKind? = when (this) {
    DetectorGuideTransport.BLE -> app.fieldtick.model.TransportKind.BLE
    DetectorGuideTransport.SPP -> app.fieldtick.model.TransportKind.SPP
    DetectorGuideTransport.USB -> app.fieldtick.model.TransportKind.USB
    DetectorGuideTransport.LAN -> app.fieldtick.model.TransportKind.LAN
    DetectorGuideTransport.AUDIO -> app.fieldtick.model.TransportKind.AUDIO
    DetectorGuideTransport.SIMULATOR -> null
}

/** Where the real capture engine plugs in (owned by the capture work); until then discovery is empty and capture fails cleanly. */
object DetectorCaptureEngine {
    @Volatile var factory: ((FieldTickApp) -> DetectorCapturePort)? = null

    fun create(app: FieldTickApp): DetectorCapturePort = factory?.invoke(app) ?: UnavailableCapturePort
}

/** Used while no capture engine is registered: nothing is discovered and a capture reports "unavailable". */
object UnavailableCapturePort : DetectorCapturePort {
    override fun discover(transport: DetectorGuideTransport): Flow<List<RequestCandidate>> = flow { emit(emptyList()) }
    override fun capture(candidate: RequestCandidate, listenSeconds: Int): Flow<CaptureProgress> =
        flow { emit(CaptureProgress.Failed("capture engine unavailable", partial = false)) }
    override fun stopListening() = Unit
    override fun mark(label: String, note: String) = Unit
    override suspend fun review(userNote: String): List<ReviewGroup> = emptyList()
    override suspend fun writeZip(include: Set<CaptureGroup>, userNote: String): WrittenCapture =
        throw IllegalStateException("capture engine unavailable")
    override fun reset() = Unit
}
