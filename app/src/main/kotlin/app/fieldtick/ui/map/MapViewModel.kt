package app.fieldtick.ui.map

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.data.FindSort
import app.fieldtick.data.db.Find
import app.fieldtick.data.db.FindWithRock
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.engine.SurveyState
import app.fieldtick.export.GpxReader
import app.fieldtick.map.BaseMap
import app.fieldtick.model.CustomMapLayer
import app.fieldtick.map.DetectorLastKnown
import app.fieldtick.map.DoseColorScale
import app.fieldtick.map.GeoMath
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapFind
import app.fieldtick.map.MapPosition
import app.fieldtick.map.MapTrackPoint
import app.fieldtick.map.MapViewport
import app.fieldtick.map.toMapPosition
import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AppSettings
import app.fieldtick.model.GeoFix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Everything the Map tab renders. */
data class MapUiState(
    val baseMap: BaseMap = BaseMap.forStyle(AppSettings().map.style),
    val track: List<MapTrackPoint> = emptyList(),
    val heatCellMeters: Int = 4,
    val finds: List<MapFind> = emptyList(),
    /** Reusable user-created geographic content, independent of the live recording. */
    val customLayers: List<CustomMapLayer> = emptyList(),
    val position: MapPosition? = null,
    val detectorLastKnown: DetectorLastKnown? = null,
    /** Navigate-to target (find or detector) or an area to show. */
    val focus: MapFocus? = null,
    val colorScale: DoseColorScale = DoseColorScale(),
    val recording: Boolean = false,
    val surveying: Boolean = false,
    /** Current dose rate for the live value bubble (null when not surveying / no data). */
    val liveDoseRateMicroSvH: Double? = null,
    val liveLevel: AlarmLevel = AlarmLevel.NONE,
    val settings: AppSettings = AppSettings(),
)

/** Persistence and location the map needs (the graph in the app, fakes in tests). */
interface MapSources {
    val settings: Flow<AppSettings>
    fun finds(): Flow<List<FindWithRock>>
    /** Persisted custom geographic layers; the default keeps lightweight test fakes small. */
    fun customLayers(): Flow<List<CustomMapLayer>> = emptyFlow()
    /** Samples of [sessionId] after [afterRowId] (insertion order), at most [limit]. */
    suspend fun samplesAfter(sessionId: Long, afterRowId: Long, limit: Int): List<SamplePoint>
    /** Own GPS fixes (only collected while no survey runs; the engine tracks during a survey). */
    fun fixes(): Flow<GeoFix>
    suspend fun createFind(find: Find): Long
    suspend fun deleteFind(id: Long): Boolean
}

sealed interface MapMessage {
    data class FindSaved(val findId: Long) : MapMessage
    data object FindUndone : MapMessage
    data object FindNotSaved : MapMessage
}

/**
 * Map tab: the recording's live track (incremental reads), finds, the phone position, the detector's
 * last-known position and the navigate-to target. Activity-scoped (survives tab switches).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MapViewModel(
    private val survey: StateFlow<SurveyState>,
    private val sources: MapSources,
    private val focusStore: MutableStateFlow<MapFocus?>,
    private val nowWallMs: () -> Long = System::currentTimeMillis,
    private val pollMs: Long = 2_000,
    /** ≈ 1 Hz clock so staleness (live value, position) is re-judged even when nothing else emits. */
    ticks: Flow<Long> = app.fieldtick.ui.live.LiveViewModel.wallClockTicks(),
    /** Device heading; empty on devices without a rotation-vector or compass sensor. */
    headings: Flow<Float> = emptyFlow(),
    private val elapsedNow: () -> Long = android.os.SystemClock::elapsedRealtime,
) : ViewModel() {

    /** Last idle viewport (for "download visible area"). */
    private val _viewport = MutableStateFlow<MapViewport?>(null)
    val viewport: StateFlow<MapViewport?> = _viewport.asStateFlow()

    /** Long-press point waiting for confirmation. */
    private val _pendingFind = MutableStateFlow<LatLon?>(null)
    val pendingFind: StateFlow<LatLon?> = _pendingFind.asStateFlow()

    /** Alarm ladder for track point levels (kept current by a collector). */
    @Volatile private var alarmConfig = AlarmConfig()

    private val _messages = Channel<MapMessage>(Channel.BUFFERED)
    val messages: Flow<MapMessage> = _messages.receiveAsFlow()

    // Only the session being recorded: after "stop recording" the finished track is no longer drawn live.
    private val track: Flow<List<MapTrackPoint>> = survey
        .map { it.recording.activeSessionId }
        .distinctUntilChanged()
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else trackOf(id) }

    private val position: Flow<GeoFix?> = survey
        .map { it.isRunning }
        .distinctUntilChanged()
        .flatMapLatest { running ->
            if (running) survey.map { it.gps.lastFix }.distinctUntilChanged()
            else sources.fixes().map<GeoFix, GeoFix?> { it }.onStart { emit(survey.value.gps.lastFix) }
        }

    private val heading: Flow<Float?> = headings
        .map { value -> value.takeIf { it.isFinite() } }
        .onStart { emit(null) }

    val state: StateFlow<MapUiState> = combine(
        survey,
        sources.settings.distinctUntilChanged(),
        combine(
            sources.finds().onStart { emit(emptyList()) },
            sources.customLayers().onStart { emit(emptyList()) },
        ) { finds, custom -> finds to custom },
        combine(track.onStart { emit(emptyList()) }, position, heading, ticks) { t, p, h, _ -> Triple(t, p, h) },
        focusStore,
    ) { s, settings, (finds, customLayers), (trackPoints, fix, heading), focus ->
        val alarm = settings.alarm
        // Quantised so a slowly drifting background estimate doesn't re-colour the whole track every tick.
        val bg = s.background.doseRateMicroSvH?.takeIf { s.background.known }?.let { (it * 1000).roundToInt() / 1000.0 }
        val now = nowWallMs()
        MapUiState(
            baseMap = BaseMap.forStyle(settings.map.style),
            track = if (settings.map.recordTrack) trackPoints else emptyList(),
            heatCellMeters = settings.map.heatCellMeters.coerceIn(1, 50),
            finds = finds.mapNotNull { it.find.toMapFind(alarm) },
            customLayers = customLayers,
            position = fix?.toMapPosition(compassHeadingDeg = heading, stale = elapsedNow() - fix.elapsedMs > STALE_FIX_MS),
            detectorLastKnown = (focus as? MapFocus.Target)?.takeIf { it.isDetector }?.let { DetectorLastKnown(it.lat, it.lon, now) },
            focus = focus,
            colorScale = DoseColorScale(alarm = alarm, backgroundMicroSvH = bg),
            recording = s.recording.active,
            surveying = s.isRunning,
            // Only a live, fresh reading: never the last value of a dropped or frozen link.
            liveDoseRateMicroSvH = s.reading
                ?.takeIf { s.isRunning && s.link.state == app.fieldtick.model.LinkState.CONNECTED && elapsedNow() - it.elapsedMs <= LIVE_MAX_AGE_MS }
                ?.smoothedDoseRateMicroSvH?.takeIf { it.isFinite() },
            liveLevel = if (s.isRunning) s.alarms.level else AlarmLevel.NONE,
            settings = settings,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000, replayExpirationMillis = 0), MapUiState())

    private fun trackOf(sessionId: Long): Flow<List<MapTrackPoint>> = flow {
        val points = ArrayList<MapTrackPoint>()
        var after = 0L
        emit(emptyList())
        while (true) {
            val page = runCatching { sources.samplesAfter(sessionId, after, PAGE) }.getOrDefault(emptyList())
            if (page.isNotEmpty()) {
                after = page.last().rowId
                val alarm = alarmConfig
                page.forEach { p -> p.toTrackPoint(alarm)?.let(points::add) }
                emit(points.toList())
            }
            // Catch up quickly on a long session, then follow the recorder's ~2 s flushes.
            if (page.size < PAGE) delay(pollMs)
        }
    }

    init {
        viewModelScope.launch { sources.settings.collect { alarmConfig = it.alarm } }
    }

    fun onViewport(v: MapViewport) {
        _viewport.value = v
    }

    fun onLongPress(at: LatLon) {
        if (at.isValid) _pendingFind.value = at
    }

    fun cancelPendingFind() {
        _pendingFind.value = null
    }

    /**
     * Saves a find at the long-pressed point. The phone's current reading is stored only when it was measured
     * there: a live reading and a fresh own fix within [NEAR_FIND_M] of the point. Otherwise the find is
     * "placed on map" — no dose (0/0, the mapper shows "no reading") and named [placedOnMapName] — so a
     * distant spot never inherits the reading at the user's feet.
     */
    fun confirmPendingFind(note: String, placedOnMapName: String = "") {
        val at = _pendingFind.value ?: return
        _pendingFind.value = null
        val s = survey.value
        val now = elapsedNow()
        val fix = s.gps.lastFix?.takeIf { s.isRunning && now - it.elapsedMs <= STALE_FIX_MS }
        val near = fix != null && GeoMath.distanceMeters(fix.lat, fix.lon, at.lat, at.lon) <= NEAR_FIND_M
        val r = s.reading?.takeIf {
            near && s.isRunning && s.link.state == app.fieldtick.model.LinkState.CONNECTED && now - it.elapsedMs <= LIVE_MAX_AGE_MS
        }
        val bg = s.background.cps?.takeIf { s.background.known && it > 0 }
        viewModelScope.launch {
            val find = Find(
                sessionId = s.recording.activeSessionId,
                wallMs = nowWallMs(),
                lat = at.lat,
                lon = at.lon,
                accuracyM = null,
                name = if (r == null) placedOnMapName else "",
                note = note,
                peakDoseRate = r?.smoothedDoseRateMicroSvH?.takeIf { it.isFinite() } ?: 0.0,
                peakCps = r?.smoothedCps?.takeIf { it.isFinite() } ?: 0.0,
                ratio = if (r != null && bg != null) (r.smoothedCps / bg).takeIf { it.isFinite() } else null,
            )
            val id = runCatching { sources.createFind(find) }.getOrNull()
            _messages.trySend(if (id != null) MapMessage.FindSaved(id) else MapMessage.FindNotSaved)
        }
    }

    /** Undo a find just added by a long press. */
    fun undoFind(findId: Long) {
        viewModelScope.launch {
            if (runCatching { sources.deleteFind(findId) }.getOrDefault(false)) _messages.trySend(MapMessage.FindUndone)
        }
    }

    fun clearFocus() {
        focusStore.value = null
    }

    /** Shows [f] on this map (e.g. "navigate here" from a Žhavá místa place). */
    fun focusOn(f: MapFocus) {
        focusStore.value = f
    }

    companion object {
        const val PAGE = 2_000
        const val STALE_FIX_MS = 15_000L
        const val LIVE_MAX_AGE_MS = 5_000L

        /** A long-pressed point closer than this to a fresh own fix takes the live reading. */
        const val NEAR_FIND_M = 20.0

        fun factory(app: FieldTickApp): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val g = app.graph
                MapViewModel(
                    survey = g.state,
                    sources = object : MapSources {
                        override val settings: Flow<AppSettings> = g.settings
                        override fun finds(): Flow<List<FindWithRock>> =
                            flow { emitAll(g.dataAsync().finds.observeFinds(FindSort.NEWEST)) }
                        override fun customLayers(): Flow<List<CustomMapLayer>> = flow {
                            val data = g.dataAsync()
                            data.mapLayers.observeAll().collect { records ->
                                val parsed = withContext(Dispatchers.Default) {
                                    records.filter { it.visible }.mapNotNull { record ->
                                        runCatching {
                                            record.xml.inputStream().use { GpxReader.read(it).layer }
                                        }.getOrNull()
                                    }
                                }
                                emit(parsed)
                            }
                        }
                        override suspend fun samplesAfter(sessionId: Long, afterRowId: Long, limit: Int): List<SamplePoint> =
                            g.dataAsync().sessions.samplesPage(sessionId, afterRowId, limit)
                        override fun fixes(): Flow<GeoFix> = if (g.location.hasPermission()) g.location.fixes() else emptyFlow()
                        override suspend fun createFind(find: Find): Long = g.dataAsync().finds.create(find)
                        override suspend fun deleteFind(id: Long): Boolean = g.dataAsync().finds.delete(id)
                    },
                    focusStore = g.mapFocus,
                    headings = CompassHeadingSource(app).headings(),
                )
            }
        }

        internal fun levelOf(doseRateMicroSvH: Double, alarm: AlarmConfig): AlarmLevel = when {
            doseRateMicroSvH >= alarm.doseRateDanger -> AlarmLevel.DANGER
            doseRateMicroSvH >= alarm.doseRateWarning -> AlarmLevel.WARNING
            doseRateMicroSvH >= alarm.doseRateNotice -> AlarmLevel.NOTICE
            else -> AlarmLevel.NONE
        }

        private fun SamplePoint.toTrackPoint(alarm: AlarmConfig): MapTrackPoint? {
            val la = lat ?: return null
            val lo = lon ?: return null
            if (!la.isFinite() || !lo.isFinite()) return null
            // Poor fixes smear the track and the heat grid.
            if ((accuracyM ?: 0f) > MAX_TRACK_ACCURACY_M) return null
            // An unknown dose rate (NaN from the detector) has no colour: drawing it as "calm" would look all clear.
            if (!doseRateMicroSvH.isFinite() || doseRateMicroSvH < 0) return null
            return MapTrackPoint(la, lo, doseRateMicroSvH, levelOf(doseRateMicroSvH, alarm), elapsedMs)
        }

        private fun Find.toMapFind(alarm: AlarmConfig): MapFind? {
            val la = lat ?: return null
            val lo = lon ?: return null
            return MapFind(
                id = id.toString(),
                lat = la,
                lon = lo,
                title = name.ifBlank { note.ifBlank { "#$id" } },
                doseRateMicroSvH = peakDoseRate.takeIf { it > 0 },
                level = levelOf(peakDoseRate, alarm),
            )
        }

        private const val MAX_TRACK_ACCURACY_M = 30f
    }
}
