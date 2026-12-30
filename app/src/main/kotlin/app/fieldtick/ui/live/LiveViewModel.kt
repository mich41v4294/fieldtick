package app.fieldtick.ui.live

import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.ui.map.CompassHeadingSource
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.data.RockSort
import app.fieldtick.engine.EnglishEngineTexts
import app.fieldtick.engine.SurveyCommands
import app.fieldtick.engine.SurveyState
import app.fieldtick.live.ChartRange
import app.fieldtick.live.LiveActions
import app.fieldtick.live.StatusChipKind
import app.fieldtick.live.LiveUiState
import app.fieldtick.live.systemReducedMotion
import app.fieldtick.model.AppSettings
import app.fieldtick.model.GeoFix
import app.fieldtick.model.HeroValue
import app.fieldtick.prefs.UiPrefs
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One-shot feedback for the Live screen (snackbar). */
sealed interface LiveMessage {
    data class FindSaved(val findId: Long, val number: Int) : LiveMessage
    data object FindUndone : LiveMessage
    data object FindNotSaved : LiveMessage
    data class RockSaved(val findId: Long?) : LiveMessage
    data object RockDiscarded : LiveMessage
    data class Error(val text: String) : LiveMessage
    /** The peak locator was switched [on] or off from the status chip. */
    data class PeakLocator(val on: Boolean) : LiveMessage
}

/** Persistence the Live screen needs beyond the engine (rock ranking / discard). */
interface LiveRecords {
    /** 1-based rank of [rockId] among all rock measurements by score, and the total; null if unknown. */
    suspend fun rockRank(rockId: Long): Pair<Int, Int>?

    /**
     * Deletes a rock measurement the user discarded, its spectrum, and [findId] — passed only when the engine
     * created that find for this measurement — unless the user has edited it since (a find the user had
     * marked before is never passed).
     */
    suspend fun discardRock(rockId: Long?, findId: Long?, spectrumId: Long?, startedAtWallMs: Long)

    fun onRecordingStopped()

    /**
     * The number of finds stored for [sessionId], live (the database is the source of truth: the engine's own counter
     * restarts with the process and also counts finds made before recording). Null when the count cannot be observed.
     */
    fun observeSessionFindCount(sessionId: Long): Flow<Int>? = null
}

/**
 * Live (home) screen: maps [SurveyState] + settings + a 1 Hz clock to [LiveUiState] and every
 * [LiveActions] to [SurveyCommands].
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LiveViewModel(
    survey: StateFlow<SurveyState>,
    private val commands: SurveyCommands,
    private val settings: Flow<AppSettings>,
    private val updateSettings: suspend ((AppSettings) -> AppSettings) -> Unit,
    prefs: Flow<UiPrefs>,
    private val updatePrefs: suspend ((UiPrefs) -> UiPrefs) -> Unit,
    private val records: LiveRecords,
    private val strings: LiveStrings,
    /** Emits the wall clock ≈ every second (and immediately). */
    ticks: Flow<Long> = wallClockTicks(),
    private val elapsedNow: () -> Long = SystemClock::elapsedRealtime,
    private val reduceMotion: () -> Boolean = { false },
    /** Alarm notifications blocked (re-checked on resume: the user may come back from the settings). */
    private val alarmNotificationsBlocked: () -> Boolean = { false },
    /** The phone's compass headings; only collected while a peak estimate is shown. */
    private val headings: Flow<Float> = emptyFlow(),
) : ViewModel() {

    private data class Local(
        val lastGoodFix: GeoFix? = null,
        val lastReadingWallMs: Long? = null,
        val dismissedRock: Long? = null,
        val rank: Pair<Int, Int>? = null,
        val rankedRockId: Long? = null,
        val reduceMotion: Boolean = false,
        val notificationsBlocked: Boolean = false,
        /** Capture time of the unsteady background the user chose to keep. */
        val keptUnsteadyBackground: Long? = null,
        /** Finds stored for the recording that is running, from the database; null when not recording. */
        val sessionFinds: Int? = null,
        /** Compass heading while a peak estimate is shown. */
        val compassDeg: Float? = null,
    )

    private val local = MutableStateFlow(Local(reduceMotion = reduceMotion(), notificationsBlocked = alarmNotificationsBlocked()))
    private val historyCache = HistoryCache()
    private val _messages = Channel<LiveMessage>(Channel.BUFFERED)
    val messages: Flow<LiveMessage> = _messages.receiveAsFlow()

    private val surveyState = survey

    val state: StateFlow<LiveUiState> = combine(
        survey,
        settings.distinctUntilChanged(),
        prefs.map { it.chartRange to it.chartLog }.distinctUntilChanged(),
        ticks,
        local,
    ) { s, st, (range, log), now, l ->
        LiveMapping.map(
            s,
            LiveExtras(
                nowWallMs = now,
                nowElapsedMs = elapsedNow(),
                settings = st,
                chartRange = range?.let { r -> ChartRange.entries.firstOrNull { it.name == r } } ?: ChartRange.MIN_5,
                chartLog = log,
                reduceMotion = l.reduceMotion,
                lastGoodFix = l.lastGoodFix,
                dismissedRockStartWallMs = l.dismissedRock,
                rockRank = l.rank.takeIf { l.rankedRockId != null && l.rankedRockId == s.rock.savedRockId },
                alarmNotificationsBlocked = l.notificationsBlocked,
                dismissedUnsteadyBackgroundWallMs = l.keptUnsteadyBackground,
                sessionFindsCount = l.sessionFinds,
                compassHeadingDeg = l.compassDeg,
            ),
            strings,
            historyCache,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000, replayExpirationMillis = 0), LiveUiState(nowWallMs = System.currentTimeMillis()))

    init {
        // The recording's find count comes from the stored finds, so it survives a process restart and matches Records.
        viewModelScope.launch {
            survey.map { it.recording.activeSessionId }.distinctUntilChanged()
                .flatMapLatest { id ->
                    if (id == null) flowOf(null)
                    else (records.observeSessionFindCount(id) ?: flowOf(null)).map<Int?, Int?> { it }
                }
                .collect { n -> local.update { it.copy(sessionFinds = n) } }
        }
        // The compass is only read while there is an estimate to point at.
        viewModelScope.launch {
            survey.map { it.peak.estimate != null }.distinctUntilChanged()
                .flatMapLatest { on -> if (on) headings.map<Float, Float?> { it } else flowOf(null) }
                .collect { h -> local.update { it.copy(compassDeg = h) } }
        }
        // Find-my-detector: remember where the phone was the last time the detector delivered data.
        viewModelScope.launch {
            survey.collect { s ->
                val r = s.reading ?: return@collect
                val fix = s.gps.lastFix
                local.update { l ->
                    if (l.lastReadingWallMs == r.wallMs) l
                    else l.copy(lastReadingWallMs = r.wallMs, lastGoodFix = fix ?: l.lastGoodFix)
                }
            }
        }
        // Rank a saved rock measurement among all others.
        viewModelScope.launch {
            survey.map { it.rock.savedRockId }.distinctUntilChanged().collect { id ->
                if (id == null) return@collect
                val rank = runCatchingCancellable { records.rockRank(id) }.getOrNull()
                local.update { it.copy(rank = rank, rankedRockId = id) }
            }
        }
    }

    /** Re-reads the system animation scale and the notification access (call on resume). */
    fun refreshSystemState() {
        local.update { it.copy(reduceMotion = reduceMotion(), notificationsBlocked = alarmNotificationsBlocked()) }
    }

    fun actions(
        onConnect: () -> Unit,
        onOpenDevice: () -> Unit,
        onNavigateToDetector: (GeoFix?) -> Unit,
        onFixAlarmNotifications: () -> Unit = {},
        onOpenRockWizard: () -> Unit = {},
        onScanLabel: () -> Unit = {},
        onOpenCarMode: () -> Unit = {},
        onOpenStatusChip: (StatusChipKind) -> Unit = {},
        onNavigateToPeak: (lat: Double, lon: Double) -> Unit = { _, _ -> },
    ): LiveActions = LiveActions(
        onOpenStatusChip = onOpenStatusChip,
        onStartStandardRockMeasurement = onOpenRockWizard,
        onScanLabel = onScanLabel,
        onOpenCarMode = onOpenCarMode,
        onToggleHero = {
            viewModelScope.launch {
                runCatchingCancellable { updateSettings { s ->
                    val next = if (s.display.hero == HeroValue.DOSE_RATE) HeroValue.CPS else HeroValue.DOSE_RATE
                    s.copy(display = s.display.copy(hero = next))
                } }
            }
        },
        onToggleMute = commands::toggleMute,
        onSelectSoundProfile = { id ->
            viewModelScope.launch { runCatchingCancellable { updateSettings { s -> s.copy(audio = s.audio.copy(soundProfile = id)) } } }
        },
        onAnnounce = commands::announceNow,
        onMarkFind = {
            viewModelScope.launch {
                val id = runCatchingCancellable { commands.markFind() }.getOrNull()
                _messages.trySend(if (id != null) LiveMessage.FindSaved(id, surveyState.value.finds.count) else LiveMessage.FindNotSaved)
            }
        },
        onSetBackground = commands::captureBackground,
        onCancelBackground = commands::cancelBackgroundCapture,
        onDismissBackgroundWarning = {
            surveyState.value.background.capturedAtWallMs?.let { at -> local.update { it.copy(keptUnsteadyBackground = at) } }
        },
        onAcknowledgeAlarms = commands::acknowledgeAlarms,
        onStartRecording = commands::startRecording,
        onStopRecording = {
            commands.stopRecording()
            runCatching { records.onRecordingStopped() }
        },
        onStopSurvey = commands::stop,
        onStartRockMeasurement = {
            local.update { it.copy(dismissedRock = null) }
            commands.startRockMeasurement()
        },
        onStopRockMeasurement = commands::finishRockMeasurement,
        onCancelRockMeasurement = {
            val rock = surveyState.value.rock
            if (rock.running) commands.cancelRockMeasurement() else dismissRock()
        },
        onSaveRockAsFind = {
            // Already saved by the engine when it settled/stopped; closing the sheet keeps it.
            dismissRock()
            surveyState.value.rock.savedFindId?.let { _messages.trySend(LiveMessage.RockSaved(it)) }
        },
        onDiscardRockResult = {
            val rock = surveyState.value.rock
            val result = rock.result
            dismissRock()
            if (result != null) {
                viewModelScope.launch {
                    // Only a find the engine created for this measurement may go with it (not one marked before).
                    val createdFind = rock.savedFindId.takeIf { rock.savedFindCreated }
                    runCatchingCancellable { records.discardRock(rock.savedRockId, createdFind, rock.savedSpectrumId, result.startedAtWallMs) }
                        .onSuccess { _messages.trySend(LiveMessage.RockDiscarded) }
                        .onFailure { _messages.trySend(LiveMessage.Error(it.message ?: "")) }
                }
            }
        },
        onPeakEnabledChange = { on ->
            viewModelScope.launch {
                runCatchingCancellable { updateSettings { s -> s.copy(alarm = s.alarm.copy(peakLocatorEnabled = on)) } }
                _messages.trySend(LiveMessage.PeakLocator(on))
            }
        },
        onPeakLocate = commands::requestPeakEstimate,
        onPeakNavigate = { surveyState.value.peak.estimate?.let { onNavigateToPeak(it.lat, it.lon) } },
        onPeakMarkFind = {
            viewModelScope.launch {
                val id = runCatchingCancellable { commands.markPeakFind() }.getOrNull()
                _messages.trySend(if (id != null) LiveMessage.FindSaved(id, surveyState.value.finds.count) else LiveMessage.FindNotSaved)
            }
        },
        onPeakDismiss = commands::dismissPeak,
        onPinpointStart = commands::startPinpoint,
        onPinpointExit = commands::stopPinpoint,
        onPinpointResetHold = commands::resetPinpointHold,
        onPinpointAudioChange = commands::setPinpointAudio,
        onPinpointMarkFind = {
            viewModelScope.launch {
                val id = runCatchingCancellable { commands.markFind() }.getOrNull()
                if (id != null) {
                    commands.stopPinpoint()
                    commands.dismissPeak()
                }
                _messages.trySend(if (id != null) LiveMessage.FindSaved(id, surveyState.value.finds.count) else LiveMessage.FindNotSaved)
            }
        },
        onLocatorBeep = commands::locatorBeep,
        onNavigateToDetector = { onNavigateToDetector(local.value.lastGoodFix) },
        onConnect = onConnect,
        onChartRangeChange = { r -> viewModelScope.launch { runCatching { updatePrefs { it.copy(chartRange = r.name) } } } },
        onChartLogScaleChange = { log -> viewModelScope.launch { runCatching { updatePrefs { it.copy(chartLog = log) } } } },
        onOpenStatus = onOpenDevice,
        onFixAlarmNotifications = onFixAlarmNotifications,
    )

    private fun dismissRock() {
        val started = surveyState.value.rock.result?.startedAtWallMs ?: return
        local.update { it.copy(dismissedRock = started) }
    }

    companion object {
        /** Wall clock, emitted immediately and then on every whole second. */
        fun wallClockTicks(periodMs: Long = 1_000): Flow<Long> = flow {
            while (true) {
                val t = System.currentTimeMillis()
                emit(t)
                delay((periodMs - t % periodMs).coerceIn(1, periodMs))
            }
        }

        fun factory(app: FieldTickApp): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val g = app.graph
                LiveViewModel(
                    survey = g.state,
                    commands = g.commands,
                    settings = g.settings,
                    updateSettings = { t -> g.updateSettings(t) },
                    prefs = g.uiPrefs.prefs,
                    updatePrefs = { t -> g.uiPrefs.update(t) },
                    records = GraphLiveRecords(app),
                    strings = ResourceLiveStrings(app),
                    reduceMotion = { systemReducedMotion(app) },
                    alarmNotificationsBlocked = { AlarmNotificationAccess.isBlocked(app) },
                    headings = CompassHeadingSource(app).headings(),
                )
            }
        }
    }
}

/** [LiveRecords] over the data layer (off the main thread). */
internal class GraphLiveRecords(private val app: FieldTickApp) : LiveRecords {
    override suspend fun rockRank(rockId: Long): Pair<Int, Int>? {
        val rocks = app.graph.dataAsync().rocks.observeRanking(RockSort.SCORE).first()
        val i = rocks.indexOfFirst { it.id == rockId }
        return if (i < 0) null else (i + 1) to rocks.size
    }

    override suspend fun discardRock(rockId: Long?, findId: Long?, spectrumId: Long?, startedAtWallMs: Long) {
        val data = app.graph.dataAsync()
        rockId?.let { data.rocks.delete(it) }
        spectrumId?.let { data.spectra.delete(it) }
        if (findId != null) {
            val f = data.finds.get(findId)
            // The engine created it for this rock (the caller checked); delete it only while untouched by the user.
            // Its note is in the locale of the moment it was saved, so accept the English and the current one.
            val engineNotes = setOf(EnglishEngineTexts.ROCK_FIND_NOTE, app.graph.engineTexts.rockFindNote())
            if (f != null && f.wallMs >= startedAtWallMs && f.photoPaths.isEmpty() && f.name.isBlank() && f.note in engineNotes) {
                // The find may already have been sent to a group outing: withdraw it there too.
                if (data.finds.delete(findId)) app.graph.groupFindSync.deleted(f.uuid)
            }
        }
    }

    // The after-session Drive backup is triggered app-wide when any recording ends (FieldTickApp).
    override fun onRecordingStopped() = Unit

    override fun observeSessionFindCount(sessionId: Long): Flow<Int>? =
        flow { emitAll(app.graph.dataAsync().finds.observeSessionFinds(sessionId).map { it.size }) }
}
