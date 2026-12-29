package app.fieldtick.ui.car

import app.fieldtick.model.MapStyle
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.sessions.model.TrimWalk
import app.fieldtick.ui.records.TrimWalks
import app.fieldtick.car.TrimmedAwayException
import app.fieldtick.export.ShareTrim
import app.fieldtick.export.TrimSpec
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.R
import app.fieldtick.car.CarExportFormat
import app.fieldtick.car.CarSettings
import app.fieldtick.car.CarStartBlock
import app.fieldtick.car.CarStartResult
import app.fieldtick.car.CarSurveyState
import app.fieldtick.car.DriveExportLabels
import app.fieldtick.car.DriveSessionExporter
import app.fieldtick.car.DrivePayloads
import app.fieldtick.car.MarkSpotResult
import app.fieldtick.car.RevisitPin
import app.fieldtick.car.CarPhase
import app.fieldtick.data.db.EventKinds
import app.fieldtick.model.AlarmLevel
import kotlinx.coroutines.flow.distinctUntilChanged
import app.fieldtick.car.toCarSettings
import app.fieldtick.car.withCarSettings
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.prefs.CarTheme
import app.fieldtick.prefs.UiPrefs
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

/** One-shot things the car screen asks the activity to do. */
sealed interface CarEffect {
    data class Message(val text: String) : CarEffect
    data class Share(val file: File, val mime: String) : CarEffect
    data object Close : CarEffect
}

/** Everything the stateless car screen draws. */
data class CarScreenUi(
    val state: CarSurveyState = CarSurveyState(),
    val unit: DoseRateUnit = DoseRateUnit.MICRO_SV_H,
    val options: CarSettings = CarSettings(),
    val display: DisplayConfig = DisplayConfig(),
    /** An export is being written. */
    val busy: Boolean = false,
    /** The start was blocked by a walk recording: ask before replacing it. */
    val confirmReplace: Boolean = false,
    /** The car screen's own theme (dark by default for night driving); DARK and LIGHT beat the app's appearance. */
    val theme: CarTheme = CarTheme.DARK,
    /** The most severe active engine alarm, shown on the car screen instead of the app's heads-up notification. */
    val alarm: CarAlarmUi? = null,
    /** Pins of the finished drive ("to revisit"), for the summary. */
    val spots: List<RevisitPin> = emptyList(),
    /** Settings › Sharing › "Hide the start and end of shared tracks": where the exports' trim slider starts. */
    val trim: TrimSpec = TrimSpec.OFF,
    /** The finished drive for the exports' "Trim start and end" slider and map; null until loaded. */
    val trimWalk: TrimWalk? = null,
    /** The map style of Settings › Map, for the trim map. */
    val mapStyle: MapStyle = MapStyle.TOPO,
)

/** An engine alarm as the car screen shows it. */
data class CarAlarmUi(val level: AlarmLevel, val text: String, val needsAcknowledge: Boolean)

class CarViewModel(
    private val app: FieldTickApp,
    private val resources: Context,
) : ViewModel() {
    private val hub = app.graph.carSession
    private val busy = MutableStateFlow(false)
    private val confirm = MutableStateFlow(false)
    private val _effects = Channel<CarEffect>(Channel.BUFFERED)
    val effects: Flow<CarEffect> = _effects.receiveAsFlow()

    private val exporter = DriveSessionExporter(
        data = { app.graph.dataAsync() },
        labels = {
            DriveExportLabels(
                hotspot = resources.getString(R.string.car_export_hotspot),
                revisit = resources.getString(R.string.car_export_revisit),
                hotspotNote = resources.getString(R.string.car_export_hotspot_note),
                tooFastNote = resources.getString(R.string.car_export_too_fast_note),
            )
        },
    )

    private val spots = MutableStateFlow<List<RevisitPin>>(emptyList())
    private val trimWalk = MutableStateFlow<TrimWalk?>(null)

    init {
        viewModelScope.launch {
            hub.state.map { if (it.phase == CarPhase.SUMMARY) it.sessionId else null }.distinctUntilChanged().collect { id ->
                spots.value = if (id == null) emptyList() else loadSpots(id)
                trimWalk.value = if (id == null) null else loadTrimWalk(id)
            }
        }
    }

    /** The drive for the trim slider: its samples, and the revisit pins as its "finds" (a pin in a cut part is not exported). */
    private suspend fun loadTrimWalk(sessionId: Long): TrimWalk? = runCatchingCancellable {
        val d = app.graph.dataAsync()
        val session = d.sessions.getSession(sessionId) ?: return@runCatchingCancellable null
        TrimWalks.of(session, "", d.sessions.samples(sessionId), loadSpots(sessionId).map { it.wallMs })
    }.getOrNull()

    private suspend fun loadSpots(sessionId: Long): List<RevisitPin> = runCatchingCancellable {
        app.graph.dataAsync().database.eventDao().payloadsOfKind(EventKinds.REVISIT)
            .filter { it.sessionId == sessionId }
            .mapNotNull { DrivePayloads.parsePin(it.wallMs, it.payload) }
    }.getOrDefault(emptyList())

    private val alarm: Flow<CarAlarmUi?> = app.graph.state.map { st ->
        val top = st.alarms.active.filter { it.level != AlarmLevel.NONE }.maxByOrNull { it.level.ordinal }
        top?.let { CarAlarmUi(it.level, it.text, st.alarms.active.any { a -> !a.acknowledged }) }
    }.distinctUntilChanged()

    val ui: StateFlow<CarScreenUi> = combine(
        listOf(
            hub.state,
            app.graph.settings.map { it.display },
            app.graph.settings.map { TrimSpec.of(it.sharing.trimStartEndMeters, it.sharing.trimStartEndMinutes) to it.map.style }.distinctUntilChanged(),
            app.graph.uiPrefs.prefs,
            busy,
            confirm,
            alarm,
            spots,
            trimWalk,
        ),
    ) { v ->
        val prefs = v[3] as UiPrefs
        CarScreenUi(
            state = v[0] as CarSurveyState,
            unit = (v[1] as DisplayConfig).doseRateUnit,
            options = prefs.toCarSettings(),
            display = v[1] as DisplayConfig,
            busy = v[4] as Boolean,
            confirmReplace = v[5] as Boolean,
            theme = prefs.carTheme,
            alarm = v[6] as CarAlarmUi?,
            spots = @Suppress("UNCHECKED_CAST") (v[7] as List<RevisitPin>),
            trim = (v[2] as Pair<*, *>).first as TrimSpec,
            mapStyle = (v[2] as Pair<*, *>).second as MapStyle,
            trimWalk = v[8] as TrimWalk?,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CarScreenUi(hub.state.value))

    fun start() {
        val r = hub.start(replaceRunningRecording = false)
        if (r is CarStartResult.Blocked && r.reason == CarStartBlock.WALK_RECORDING_RUNNING && !hub.state.value.locked) confirm.value = true
    }

    fun confirmReplace() {
        confirm.value = false
        hub.start(replaceRunningRecording = true)
    }

    fun dismissReplace() { confirm.value = false }

    fun stop() = hub.stop()

    fun markSpot() {
        viewModelScope.launch {
            val text = when (hub.markSpot()) {
                is MarkSpotResult.Saved -> R.string.car_spot_saved
                MarkSpotResult.NoPosition -> R.string.car_spot_no_position
                MarkSpotResult.Failed -> R.string.car_spot_failed
                MarkSpotResult.NotDriving -> null
            }
            if (text != null) _effects.send(CarEffect.Message(resources.getString(text)))
        }
    }

    fun toggleMute() = hub.setMuted(!hub.state.value.muted)
    fun setPassenger(on: Boolean) = hub.setPassenger(on)
    fun dismissSummary() = hub.dismissSummary()
    /** Closes the screen in one step, also from the drive summary (the drive itself is already finished there). */
    fun close() {
        if (hub.state.value.phase == CarPhase.SUMMARY) hub.dismissSummary()
        viewModelScope.launch { _effects.send(CarEffect.Close) }
    }

    fun acknowledgeAlarms() = app.graph.commands.acknowledgeAlarms()

    fun setTheme(theme: CarTheme) {
        viewModelScope.launch { runCatchingCancellable { app.graph.uiPrefs.update { it.copy(carTheme = theme) } } }
    }

    /** The quick switch: flips what the screen shows now ([showingDark]) to an explicit light or dark theme. */
    fun toggleTheme(showingDark: Boolean) = setTheme(if (showingDark) CarTheme.LIGHT else CarTheme.DARK)

    fun export(format: CarExportFormat, trim: ShareTrim = ShareTrim.OFF) {
        val id = hub.state.value.sessionId ?: return
        if (busy.value) return
        busy.value = true
        viewModelScope.launch {
            try {
                val result = runCatchingCancellable { exporter.export(id, format, trim) }
                val file = result.getOrNull()
                if (file != null) _effects.send(CarEffect.Share(file, format.mime))
                else if (result.exceptionOrNull() is TrimmedAwayException) _effects.send(CarEffect.Message(resources.getString(R.string.car_export_trim_all)))
                else _effects.send(CarEffect.Message(resources.getString(R.string.car_export_failed)))
            } finally {
                busy.value = false
            }
        }
    }

    fun setOptions(transform: (CarSettings) -> CarSettings) {
        viewModelScope.launch { runCatchingCancellable { app.graph.uiPrefs.update { it.withCarSettings(transform(it.toCarSettings())) } } }
    }

    companion object {
        fun factory(app: FieldTickApp): ViewModelProvider.Factory = viewModelFactory {
            initializer { CarViewModel(app, app) }
        }
    }
}
