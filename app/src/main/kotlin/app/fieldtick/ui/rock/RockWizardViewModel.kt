package app.fieldtick.ui.rock

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.fieldtick.audio.speech.RockPrompt
import app.fieldtick.engine.SurveyCommands
import app.fieldtick.engine.SurveyState
import app.fieldtick.live.rock.RockWizardActions
import app.fieldtick.live.rock.RockWizardUiState
import app.fieldtick.live.rock.WizardBackground
import app.fieldtick.live.rock.WizardFlag
import app.fieldtick.live.rock.WizardGeometry
import app.fieldtick.live.rock.WizardHint
import app.fieldtick.live.rock.WizardHintConfidence
import app.fieldtick.live.rock.WizardRepeat
import app.fieldtick.live.rock.WizardResult
import app.fieldtick.live.rock.WizardSpectrum
import app.fieldtick.live.rock.WizardStep
import app.fieldtick.model.AppSettings
import app.fieldtick.model.LinkState
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.signal.BackgroundCheck
import app.fieldtick.signal.ComparableScore
import app.fieldtick.signal.RockGeometry
import app.fieldtick.signal.RockPhase
import app.fieldtick.signal.RockProtocol
import app.fieldtick.signal.RockProtocolSetup
import app.fieldtick.signal.RockRepeatability
import app.fieldtick.signal.spectrum.Series
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Persistence the wizard needs beyond the engine. */
interface RockWizardRecords {
    /** 1-based rank of [rockId] among standard (compliant) measurements of the same [geometry], and how many there are. */
    suspend fun standardRank(rockId: Long, geometry: String): Pair<Int, Int>?

    /** Deletes a discarded measurement, its spectrum and the find the engine created for it (if untouched). */
    suspend fun discardRock(rockId: Long?, findId: Long?, spectrumId: Long?, startedAtWallMs: Long)

    /** Gives the find saved with a measurement the name the user typed on the result step. */
    suspend fun nameFind(findId: Long, name: String) {}
}

/** One-shot navigation effects of the wizard. */
sealed interface RockWizardEffect {
    data object Close : RockWizardEffect
    data object OpenHelp : RockWizardEffect
    data class OpenFind(val findId: Long) : RockWizardEffect
}

/**
 * Drives the standard rock measurement wizard ([app.fieldtick.live.rock.RockWizardScreen]) over the survey engine:
 * prepare → background → hottest spot → count → result, following [RockProtocol].
 *
 * While the wizard exists the protocol is *armed* on the engine, so the watch's rock button starts a standard
 * measurement; the engine and this ViewModel also speak the steps (earbuds / speaker) for hands-free use.
 */
class RockWizardViewModel(
    survey: StateFlow<SurveyState>,
    private val commands: SurveyCommands,
    settings: Flow<AppSettings>,
    private val records: RockWizardRecords,
    private val rankText: (Int, Int) -> String,
    private val nowWallMs: () -> Long = System::currentTimeMillis,
    /**
     * Whether the connected detector delivers spectra. Every RadiaCode does; once the :core:detector driver layer
     * lands this maps `Capability.SPECTRUM` (detectors without it skip the spectroscopy steps).
     */
    private val supportsSpectrum: (SurveyState) -> Boolean = { true },
    /** UI name of the (connected or last) detector, for "not supported by …". */
    private val detectorName: (SurveyState) -> String? = { it.device?.model },
    reduceMotion: Boolean = false,
    /** Existing find that the measurement must link to, rather than the most recently marked find. */
    private val findId: Long? = null,
) : ViewModel(), RockWizardActions {

    private data class Local(
        val step: WizardStep = WizardStep.PREPARE,
        val geometry: WizardGeometry = WizardGeometry.SPECIMEN,
        val caseRemoved: Boolean = false,
        val bagged: Boolean = false,
        val sensorMarkFound: Boolean = false,
        val peakCps: Double? = null,
        val peakRatio: Double? = null,
        /** The reading on screen when the search step was entered: it is from before the step, so it never counts towards the peak. */
        val entryReading: app.fieldtick.engine.LiveReading? = null,
        /** The capture started from the wizard is running (advance when it completes). */
        val capturing: Boolean = false,
        /** The engine has reported that capture as running (before that, "no progress" doesn't mean "finished"). */
        val sawCapture: Boolean = false,
        /** The engine has reported this run's measurement as running (an older result must not end the step). */
        val sawRunning: Boolean = false,
        val repeatOf: Pair<Long, ComparableScore>? = null,
        val rank: Pair<Long, Pair<Int, Int>>? = null,
        /** The name typed for the measurement on the result step (applied to its find when leaving it). */
        val name: String = "",
    )

    private val local = MutableStateFlow(Local())
    private val surveyState = survey
    private val _effects = Channel<RockWizardEffect>(Channel.BUFFERED)
    val effects: Flow<RockWizardEffect> = _effects.receiveAsFlow()

    val state: StateFlow<RockWizardUiState> = combine(survey, settings.map { it.display }.distinctUntilChanged(), local) { s, display, l ->
        map(s, l).copy(display = display, unit = display.doseRateUnit, reduceMotion = reduceMotion)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, RockWizardUiState(reduceMotion = reduceMotion))

    init {
        commands.armRockProtocol(setup(local.value, surveyState.value), findId)
        commands.speakRockPrompt(RockPrompt.PREPARE)
        viewModelScope.launch { survey.collect { onSurvey(it) } }
    }

    override fun onCleared() {
        // Closed while counting (e.g. tab re-selected): the Live sheet doesn't show standard measurements, so
        // don't leave one running unseen.
        val rock = surveyState.value.rock
        if (rock.running && rock.protocol != null) commands.cancelRockMeasurement()
        commands.armRockProtocol(null)
        super.onCleared()
    }

    // ---- engine → steps -----------------------------------------------------------------------

    private fun onSurvey(s: SurveyState) {
        val l = local.value
        val rock = s.rock
        // Peak hold while searching.
        if (l.step == WizardStep.SEARCH) {
            s.reading?.takeIf { it != l.entryReading }?.let { r ->
                local.update {
                    it.copy(
                        peakCps = maxOf(it.peakCps ?: 0.0, r.cps).takeIf { v -> v > 0 },
                        peakRatio = r.ratio?.let { ratio -> maxOf(it.peakRatio ?: 0.0, ratio) } ?: it.peakRatio,
                    )
                }
            }
        }
        // A capture started here finished → background is fresh → go on to the search.
        if (l.capturing && !l.sawCapture && s.background.captureProgress != null) local.update { it.copy(sawCapture = true) }
        if (l.step == WizardStep.BACKGROUND && l.capturing && l.sawCapture && s.background.captureProgress == null) {
            local.update { it.copy(capturing = false, sawCapture = false) }
            if (backgroundCheck(s) == BackgroundCheck.OK) {
                commands.speakRockPrompt(RockPrompt.BACKGROUND_DONE)
                goSearch()
            }
        }
        // A standard measurement started (here, or by the watch button) → counting step.
        if (rock.running && rock.protocol != null && (l.step != WizardStep.MEASURE || !l.sawRunning)) {
            local.update { it.copy(step = WizardStep.MEASURE, sawRunning = true) }
        }
        // Finished → result.
        if (l.step == WizardStep.MEASURE && l.sawRunning && !rock.running && rock.result != null && rock.phase == RockPhase.SETTLED && rock.protocol != null) {
            local.update { it.copy(step = WizardStep.RESULT) }
        }
        if (l.step == WizardStep.MEASURE && !rock.running && rock.error != null) {
            enterSearch()
        }
        // Rank among standard measurements once saved and assessed.
        val id = rock.savedRockId
        val now = local.value
        if (now.step == WizardStep.RESULT && id != null && rock.assessment?.compliant == true && now.rank?.first != id) {
            local.update { it.copy(rank = id to (0 to 0)) }
            viewModelScope.launch {
                val geometry = (rock.protocol?.geometry ?: RockGeometry.SPECIMEN).name
                val r = runCatchingCancellable { records.standardRank(id, geometry) }.getOrNull() ?: return@launch
                local.update { it.copy(rank = id to r) }
            }
        }
    }

    private fun backgroundCheck(s: SurveyState) =
        RockProtocol.checkBackground(s.background.source, s.background.capturedAtWallMs, nowWallMs())

    private fun goSearch() {
        enterSearch()
        commands.speakRockPrompt(RockPrompt.SEARCH)
    }

    /** Every way into the search step starts a fresh peak hold (no maximum left over from an earlier round or from before the step). */
    private fun enterSearch(rank: Boolean = false) {
        val entry = surveyState.value.reading
        local.update { it.copy(step = WizardStep.SEARCH, peakCps = null, peakRatio = null, entryReading = entry, rank = if (rank) null else it.rank) }
    }

    private fun setup(l: Local, s: SurveyState) = RockProtocolSetup(
        geometry = if (l.geometry == WizardGeometry.OUTCROP) RockGeometry.OUTCROP else RockGeometry.SPECIMEN,
        caseOn = !l.caseRemoved,
        bagged = l.bagged,
        crystalOnHotSpot = l.sensorMarkFound,
        searchPeakCps = l.peakCps,
        supportsSpectrum = supportsSpectrum(s),
        repeatOfRockId = l.repeatOf?.first,
    )

    private fun rearm() = commands.armRockProtocol(setup(local.value, surveyState.value), findId)

    // ---- UI state -----------------------------------------------------------------------------

    private fun map(s: SurveyState, l: Local): RockWizardUiState {
        val now = nowWallMs()
        val bg = s.background
        val check = backgroundCheck(s)
        val rock = s.rock
        val r = rock.result
        val counting = l.step == WizardStep.MEASURE
        val limits = RockProtocol.DEFAULT_LIMITS
        return RockWizardUiState(
            step = l.step,
            connected = s.link.state == LinkState.CONNECTED && s.reading != null,
            supportsSpectrum = supportsSpectrum(s),
            deviceModel = s.device?.model.orEmpty(),
            detectorName = detectorName(s),
            geometry = l.geometry,
            caseRemoved = l.caseRemoved,
            bagged = l.bagged,
            sensorMarkFound = l.sensorMarkFound,
            background = when (check) {
                BackgroundCheck.OK -> WizardBackground.OK
                BackgroundCheck.MISSING -> WizardBackground.MISSING
                BackgroundCheck.AUTO_ONLY -> WizardBackground.AUTO_ONLY
                BackgroundCheck.STALE -> WizardBackground.STALE
            },
            backgroundAgeMs = bg.capturedAtWallMs?.let { (now - it).coerceAtLeast(0) },
            // While capturing, show the running estimate only once it has some samples behind it: the first seconds
            // are dominated by the first (backlog) samples and read far above the live rate.
            backgroundCps = if (bg.captureProgress != null) {
                bg.captureMeanCps?.takeIf { (bg.captureProgress ?: 0f) >= 0.1f }
            } else {
                bg.cps
            },
            backgroundMicroSvH = bg.doseRateMicroSvH.takeIf { bg.captureProgress == null },
            backgroundCapture = bg.captureProgress,
            cps = s.reading?.smoothedCps,
            doseRateMicroSvH = s.reading?.smoothedDoseRateMicroSvH?.takeIf { it.isFinite() },
            ratio = s.reading?.smoothedRatio ?: s.reading?.ratio,
            sigma = s.reading?.sigma,
            intensity = s.reading?.intensity ?: 0f,
            peakCps = l.peakCps,
            peakRatio = l.peakRatio,
            warmingUp = counting && rock.phase == RockPhase.WARMUP,
            elapsedMs = if (counting) rock.elapsedMs else 0,
            accumulatedMs = if (counting) r?.accumulatedMs ?: 0 else 0,
            targetMs = limits.minAccumulatedMs,
            maxMs = limits.maxDurationMs,
            progress = if (counting) rock.progress.coerceIn(0f, 1f) else 0f,
            netCps = r?.netCps?.takeIf { counting },
            netCpsSigma = r?.netCpsSigma?.takeIf { counting },
            relErrPct = r?.grossRelativeUncertainty?.takeIf { counting && it.isFinite() }?.let { it * 100 },
            targetRelErrPct = limits.targetRelativeUncertainty * 100,
            isRepeat = l.repeatOf != null,
            result = if (l.step == WizardStep.RESULT) result(s, l) else null,
            name = l.name,
            error = rock.error,
        ).let { if (counting) it.copy(ratio = r?.ratio) else it }
    }

    private fun result(s: SurveyState, l: Local): WizardResult? {
        val rock = s.rock
        val r = rock.result ?: return null
        val a = rock.assessment
        val hint = rock.hint
        val first = l.repeatOf?.second
        val repeat = first?.let { RockRepeatability.compare(it, r.score) }
        return WizardResult(
            netMicroSvH = r.netMicroSvH,
            netMicroSvHSigma = r.netMicroSvHSigma,
            grossMicroSvH = r.grossMicroSvH,
            netCps = r.netCps,
            netCpsSigma = r.netCpsSigma,
            ratio = r.ratio,
            significance = r.netSignificance,
            accumulatedMs = r.accumulatedMs,
            deviceModel = r.detectorModel,
            compliant = a?.compliant,
            flags = a?.flags.orEmpty().mapNotNull { f -> WizardFlag.entries.firstOrNull { it.name == f.name } },
            spectrum = hint?.let { h ->
                WizardSpectrum(
                    hint = WizardHint.entries.firstOrNull { it.name == h.hint.name } ?: WizardHint.NONE,
                    confidence = WizardHintConfidence.entries.firstOrNull { it.name == h.confidence.name } ?: WizardHintConfidence.INSUFFICIENT,
                    uShare = h.component(Series.U238)?.share,
                    thShare = h.component(Series.TH232)?.share,
                    kShare = h.component(Series.K40)?.share,
                )
            },
            spectrumPending = rock.spectrumPending,
            repeat = repeat?.let { WizardRepeat(it.relativeDifference * 100, it.reproducible) },
            rankText = l.rank?.takeIf { it.first == rock.savedRockId && it.second.second > 0 }?.let { rankText(it.second.first, it.second.second) },
            saved = rock.savedFindId != null,
        )
    }

    // ---- actions ------------------------------------------------------------------------------

    override fun onBack() {
        when (local.value.step) {
            WizardStep.PREPARE, WizardStep.RESULT -> _effects.trySend(RockWizardEffect.Close)
            WizardStep.BACKGROUND -> {
                if (local.value.capturing) commands.cancelBackgroundCapture()
                local.update { it.copy(step = WizardStep.PREPARE, capturing = false) }
            }
            WizardStep.SEARCH -> local.update { it.copy(step = WizardStep.BACKGROUND, peakCps = null, peakRatio = null) }
            WizardStep.MEASURE -> onCancelMeasurement()
        }
    }

    override fun onHelp() { _effects.trySend(RockWizardEffect.OpenHelp) }

    override fun onGeometry(geometry: WizardGeometry) { local.update { it.copy(geometry = geometry) }; rearm() }
    override fun onCaseRemoved(removed: Boolean) { local.update { it.copy(caseRemoved = removed) }; rearm() }
    override fun onBagged(bagged: Boolean) { local.update { it.copy(bagged = bagged) }; rearm() }
    override fun onSensorMarkFound(found: Boolean) { local.update { it.copy(sensorMarkFound = found) }; rearm() }

    override fun onNext() {
        when (local.value.step) {
            WizardStep.PREPARE -> local.update { it.copy(step = WizardStep.BACKGROUND) }
            WizardStep.BACKGROUND -> goSearch()
            else -> Unit
        }
    }

    override fun onCaptureBackground() {
        commands.captureBackground()
        commands.speakRockPrompt(RockPrompt.BACKGROUND_START)
        local.update { it.copy(capturing = true, sawCapture = false) }
    }

    override fun onCancelBackground() {
        commands.cancelBackgroundCapture()
        local.update { it.copy(capturing = false) }
    }

    override fun onSkipBackground() = goSearch()

    override fun onResetPeak() { local.update { it.copy(peakCps = null, peakRatio = null) } }

    override fun onStartCounting() {
        val setup = setup(local.value, surveyState.value)
        commands.armRockProtocol(setup, findId)
        commands.startStandardRockMeasurement(setup, findId)
        local.update { it.copy(step = WizardStep.MEASURE, rank = null, sawRunning = false) }
    }

    override fun onStop() = commands.finishRockMeasurement()

    override fun onCancelMeasurement() {
        commands.cancelRockMeasurement()
        enterSearch()
    }

    override fun onRepeat() {
        val rock = surveyState.value.rock
        val id = rock.savedRockId
        val r = rock.result
        commitName { }
        // Repeats compare with the first placement, so a chain of repeats keeps the original reference.
        if (local.value.repeatOf == null && id != null && r != null) local.update { it.copy(repeatOf = id to r.score) }
        commands.speakRockPrompt(RockPrompt.REPEAT)
        enterSearch(rank = true)
        rearm()
    }

    override fun onNameChange(name: String) { local.update { it.copy(name = name.take(MAX_NAME)) } }

    /** Saves the typed name on the measurement's find (if any), then runs [then]; without a name [then] runs at once. */
    private fun commitName(then: () -> Unit) {
        val name = local.value.name.trim()
        val findId = surveyState.value.rock.savedFindId
        local.update { it.copy(name = "") }
        if (name.isEmpty() || findId == null) { then(); return }
        viewModelScope.launch {
            runCatchingCancellable { records.nameFind(findId, name) }
            then()
        }
    }

    override fun onOpenFind() {
        val id = surveyState.value.rock.savedFindId ?: return
        commitName { _effects.trySend(RockWizardEffect.OpenFind(id)) }
    }

    override fun onDone() { commitName { _effects.trySend(RockWizardEffect.Close) } }

    override fun onDiscard() {
        local.update { it.copy(name = "") }
        val rock = surveyState.value.rock
        val result = rock.result
        if (result != null) {
            viewModelScope.launch {
                val createdFind = rock.savedFindId.takeIf { rock.savedFindCreated }
                runCatchingCancellable { records.discardRock(rock.savedRockId, createdFind, rock.savedSpectrumId, result.startedAtWallMs) }
            }
        }
        _effects.trySend(RockWizardEffect.Close)
    }

    private companion object { const val MAX_NAME = 80 }
}
