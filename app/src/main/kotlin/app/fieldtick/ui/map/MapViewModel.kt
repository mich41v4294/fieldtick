package app.fieldtick.ui.map

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.data.FindSort
import app.fieldtick.data.SharedTrips
import app.fieldtick.data.db.Find
import app.fieldtick.data.db.FindVisibility
import app.fieldtick.data.db.withVisibility
import app.fieldtick.data.db.FindWithRock
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.engine.SurveyState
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
import app.fieldtick.model.coroutines.runCatchingCancellable
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlin.math.roundToInt

/** Everything the Map tab renders. */
data class MapUiState(
    val baseMap: BaseMap = BaseMap.forStyle(AppSettings().map.style),
    val track: List<MapTrackPoint> = emptyList(),
    val heatCellMeters: Int = 4,
    val finds: List<MapFind> = emptyList(),
    /** Reusable user-created geographic content, independent of the live recording. */
    val customLayers: List<CustomMapLayer> = emptyList(),
    /** Names of visible custom layers whose file could not be loaded (shown to the user, never fatal). */
    val failedCustomLayers: List<String> = emptyList(),
    /** Big custom layers drawn from their on-disk spatial index (viewport slices), not from memory. */
    val indexedCustomLayers: List<app.fieldtick.map.IndexedCustomLayer> = emptyList(),
    /** Big custom layers whose index is being built on first display, with progress. */
    val indexingCustomLayers: List<app.fieldtick.map.IndexingLayer> = emptyList(),
    /** Areas (closed rings) per loaded custom layer id; drives the per-layer areas switch of the layers sheet. */
    val customAreaCounts: Map<Long, LoadedAreas> = emptyMap(),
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
    fun customLayers(): Flow<CustomLayerSet> = emptyFlow()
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
    /** Positions of moving navigation targets (group members), shared with the guidance that runs outside the screen. */
    private val liveTargets: MutableStateFlow<Map<String, LatLon>> = MutableStateFlow(emptyMap()),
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

    private var lastCustomLayers = CustomLayerSet()

    val state: StateFlow<MapUiState> = combine(
        survey,
        sources.settings.distinctUntilChanged(),
        combine(
            sources.finds().onStart { emit(emptyList()) },
            // The last set seen is shown until the reload completes (the Layers badge keeps its count meanwhile).
            sources.customLayers().onEach { lastCustomLayers = it }.onStart { emit(lastCustomLayers) },
        ) { finds, custom -> finds to custom },
        combine(track.onStart { emit(emptyList()) }, position, heading, ticks) { t, p, h, _ -> Triple(t, p, h) },
        combine(focusStore, liveTargets) { f, live -> NavTargets.resolve(f, live) },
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
            customLayers = customLayers.layers,
            failedCustomLayers = customLayers.failedNames,
            indexedCustomLayers = customLayers.indexed,
            indexingCustomLayers = customLayers.indexing,
            customAreaCounts = customLayers.areaCounts,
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
            val page = runCatchingCancellable { sources.samplesAfter(sessionId, after, PAGE) }.getOrDefault(emptyList())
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
            val id = runCatchingCancellable { sources.createFind(find) }.getOrNull()
            _messages.trySend(if (id != null) MapMessage.FindSaved(id) else MapMessage.FindNotSaved)
        }
    }

    /** Undo a find just added by a long press. */
    fun undoFind(findId: Long) {
        viewModelScope.launch {
            if (runCatchingCancellable { sources.deleteFind(findId) }.getOrDefault(false)) _messages.trySend(MapMessage.FindUndone)
        }
    }

    fun clearFocus() {
        focusStore.value = null
    }

    /**
     * Starts guiding to [target] with the navigate-to card: a find, an imported waypoint, a long-pressed map point, a
     * group member or the detector's last position all come through here (see [NavTargets]).
     */
    fun navigateTo(target: MapFocus.Target) {
        if (LatLon(target.lat, target.lon).isValid) focusStore.value = target
    }

    /** Navigate to the long-pressed point (and drop the "add a find here" prompt). */
    fun navigateToPending(name: String) {
        val at = _pendingFind.value ?: return
        _pendingFind.value = null
        navigateTo(NavTargets.mapPoint(at, name))
    }

    /** Group mode: the current position of member [id]; the open navigation to that member follows it. */
    fun setLiveTargetPosition(id: String, at: LatLon) {
        if (!at.isValid) return
        liveTargets.value = liveTargets.value + (id to at)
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
                            flow {
                                // Finds merged from a shared trip can be hidden per trip (map layer sheet > Shared trips).
                                emitAll(
                                    combine(
                                        g.dataAsync().finds.observeFinds(FindSort.NEWEST),
                                        SharedTripVisibility.hidden(app),
                                        SharedTripVisibility.groupShown(app),
                                    ) { list, hidden, groupShown ->
                                        if (groupShown && hidden.isEmpty()) list
                                        else list.filter { it.find.originTripUuid.let { t -> t == null || (groupShown && t !in hidden) } }
                                    },
                                )
                            }
                        override fun customLayers(): Flow<CustomLayerSet> = channelFlow {
                            val layers = g.dataAsync().mapLayers
                            // Spatial indexes of big layers are derived data: no-backup storage, rebuilt when missing.
                            val loader = CustomLayerLoader(
                                layers::fileOf,
                                importAreasOf = layers::importAreas,
                                indexDir = java.io.File(app.noBackupFilesDir, "map-layer-index"),
                            )
                            // Tracks of merged shared-trip sessions ride along as extra read-only lines, merged with the
                            // loader's latest set whenever either side changes.
                            val mutex = kotlinx.coroutines.sync.Mutex()
                            // null until the loader has published once: sending the trip tracks alone before that would show an
                            // empty imported set for a moment (the Layers badge dropped by one while the layers reloaded).
                            var latestSet: CustomLayerSet? = null
                            var latestTracks = emptyList<CustomMapLayer>()
                            launch {
                                combine(g.dataAsync().sessions.observeOriginSessions(), SharedTripVisibility.hidden(app), SharedTripVisibility.groupShown(app)) { s, h, on -> Triple(s, h, on) }
                                    .collectLatest { (sessions, hidden, on) ->
                                        val tracks = if (on) SharedTripTracks.layers(sessions, hidden) { id, after, limit -> g.dataAsync().sessions.samplesPage(id, after, limit) }.first() else emptyList()
                                        mutex.withLock {
                                            latestTracks = tracks
                                            latestSet?.let { send(it.copy(layers = it.layers + tracks)) }
                                        }
                                    }
                            }
                            // collectLatest: a newer list (visibility toggle, new import) abandons a parse in flight;
                            // index builds live in the loader's own scope and survive that.
                            // optionsVersion: an options sidecar changed (e.g. "Import areas") - Room does not see that.
                            // "Shared trips" master switch off: view-only trip layers are not loaded at all.
                            kotlinx.coroutines.flow.combine(layers.observeAll(), layers.optionsVersion, SharedTripVisibility.groupShown(app)) { infos, _, tripsShown ->
                                if (tripsShown) infos else infos.filterNot { SharedTrips.isTripLayer(it.sourceLabel) }
                            }.collectLatest { infos ->
                                loader.loadProgressive(infos) { set ->
                                    mutex.withLock {
                                        latestSet = set
                                        send(set.copy(layers = set.layers + latestTracks))
                                    }
                                }
                            }
                        }.flowOn(kotlinx.coroutines.Dispatchers.IO) // the loader and the index directory touch disk (StrictMode, QA pass 1)
                        override suspend fun samplesAfter(sessionId: Long, afterRowId: Long, limit: Int): List<SamplePoint> =
                            g.dataAsync().sessions.samplesPage(sessionId, afterRowId, limit)
                        override fun fixes(): Flow<GeoFix> = if (g.location.hasPermission()) g.location.fixes() else emptyFlow()
                        override suspend fun createFind(find: Find): Long {
                            // During a group outing a find placed on the map starts at the Group level and is sent like the others,
                            // after the same short hold as a marked find (an Undo in that window means it is never sent).
                            val inOuting = g.groupCore?.activeOuting?.value?.participating == true && g.uiPrefs.current().groupAutoShareFinds
                            val id = g.dataAsync().finds.create(if (inOuting) find.withVisibility(FindVisibility.GROUP) else find)
                            if (inOuting) g.groupFeedSink.hold(id)
                            return id
                        }
                        override suspend fun deleteFind(id: Long): Boolean {
                            // "Undo" of a find placed during an outing: it may already be with the group, so the delete goes there too.
                            val uuid = g.dataAsync().finds.get(id)?.uuid
                            return g.dataAsync().finds.delete(id).also { if (it && uuid != null) g.groupFindSync.deleted(uuid) }
                        }
                    },
                    focusStore = g.mapFocus,
                    headings = CompassHeadingSource(app).headings(),
                    liveTargets = g.navLiveTargets,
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
                wallMs = wallMs,
            )
        }

        private const val MAX_TRACK_ACCURACY_M = 30f
    }
}
