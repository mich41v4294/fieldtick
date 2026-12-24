package app.fieldtick.ui.records

import androidx.lifecycle.viewModelScope
import app.fieldtick.R
import app.fieldtick.data.db.Session
import app.fieldtick.data.storage.FileStore
import app.fieldtick.map.DoseColorScale
import app.fieldtick.map.HeatCell
import app.fieldtick.map.HeatGridAggregator
import app.fieldtick.map.MapFind
import app.fieldtick.map.MapTrackPoint
import app.fieldtick.model.AppSettings
import app.fieldtick.sessions.model.ExportTarget
import app.fieldtick.sessions.model.FindItem
import app.fieldtick.sessions.model.SessionDetailUiState
import app.fieldtick.sessions.model.SessionExportFormat
import app.fieldtick.sessions.model.SessionFilter
import app.fieldtick.sessions.model.SessionsMapper
import app.fieldtick.sessions.model.SessionsUiState
import app.fieldtick.sessions.ui.SessionDetailActions
import app.fieldtick.sessions.ui.SessionsActions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.withContext
import java.time.ZoneId
import kotlin.math.max

// =================================================================================================
// Sessions list
// =================================================================================================

class SessionsViewModel(
    private val store: RecordsStore,
    private val files: FileStore,
    appScope: CoroutineScope,
    dispatchers: RecordsDispatchers = RecordsDispatchers(),
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val clock: () -> Long = System::currentTimeMillis,
    /** The in-app title of an unnamed session ("Walk Wed 23 Dec"), by start time: exports are named like the list. */
    private val untitled: (Long) -> String = SessionExportJob.defaultUntitled(zone),
) : RecordsViewModel(appScope, dispatchers), SessionsActions {
    private val query = MutableStateFlow("")
    private val filter = MutableStateFlow(SessionFilter.ALL)
    private val _exportFor = MutableStateFlow<Long?>(null)
    private val _exporting = MutableStateFlow<SessionExportFormat?>(null)

    /** Session whose export sheet is open (list overflow → Export). */
    val exportFor: StateFlow<Long?> = _exportFor
    val exporting: StateFlow<SessionExportFormat?> = _exporting

    val state: StateFlow<SessionsUiState> = combine(
        store.observeSessions(), store.settings, query, filter,
    ) { sessions, settings, q, f ->
        SessionsUiState(
            items = sessions.map { SessionsMapper.sessionItem(it, settings.alarm) },
            loading = false,
            query = q,
            filter = f,
            display = display(settings),
        )
    }.flowOn(dispatchers.compute)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SessionsUiState(loading = true))

    override fun onQueryChange(query: String) { this.query.value = query }
    override fun onFilterChange(filter: SessionFilter) { this.filter.value = filter }

    override fun onRename(id: Long, name: String, note: String) {
        launchApp { store.renameSession(id, name.trim(), note.trim()) }
    }

    override fun onSetPrivate(id: Long, isPrivate: Boolean) {
        launchApp { store.setSessionPrivate(id, isPrivate) }
    }

    /** Committed after the screen's undo window: must survive the screen going away. */
    override fun onDelete(id: Long, deleteFinds: Boolean) {
        launchApp(R.string.rec_error_delete) {
            if (!store.deleteSession(id, deleteFinds)) message(R.string.rec_session_recording_cant_delete)
        }
    }

    override fun onExport(id: Long) { _exportFor.value = id }
    fun dismissExport() { if (_exporting.value == null) _exportFor.value = null }

    fun export(format: SessionExportFormat, target: ExportTarget) {
        val id = _exportFor.value ?: return
        if (_exporting.value != null) return
        _exporting.value = format
        launchApp(R.string.rec_error_export) {
            try {
                val effect = SessionExportJob(store, files, dispatchers, zone, clock, untitled).export(id, format, target, blurMeters = 0, publish = false)
                emit(effect)
                _exportFor.value = null
            } finally {
                _exporting.value = null
            }
        }
    }
}

/** Loads a session's data and writes one export file (shared by the list and the detail screen). */
internal class SessionExportJob(
    private val store: RecordsStore,
    private val files: FileStore,
    private val dispatchers: RecordsDispatchers,
    private val zone: ZoneId,
    private val clock: () -> Long,
    private val untitled: (Long) -> String = defaultUntitled(zone),
) {
    suspend fun export(
        id: Long,
        format: SessionExportFormat,
        target: ExportTarget,
        blurMeters: Int,
        publish: Boolean,
        exactConfirmed: Boolean = false,
    ): RecordsEffect {
        val session = store.observeSession(id).first() ?: error("Session $id not found")
        val settings = store.settings.first()
        val finds = store.observeSessionFinds(id).first().map { SessionsMapper.find(RecordsViewModel.withRockScore(it), { n -> RecordsViewModel.photoPath(files, n) }, session, settings.alarm) }
        val file = withContext(dispatchers.io) {
            val samples = store.samples(id)
            if (format != SessionExportFormat.CSV && RecordsExports.trackPoints(samples).isEmpty()) return@withContext null
            RecordsExports.writeSession(files, format, session, title(session, untitled), samples, finds, blurMeters, zone, publish, exactConfirmed)
        } ?: return RecordsEffect.Message(R.string.rec_export_no_gps)
        return when (target) {
            ExportTarget.SHARE -> RecordsEffect.ShareFile(file, format.mime, subject = title(session, untitled))
            ExportTarget.SAVE -> RecordsEffect.SaveFile(file, RecordsExports.sessionMime(format, forSaf = true))
        }
    }

    companion object {
        /**
         * Name used for exported files and inside them: the session's name, else the same fallback the sessions list
         * shows ([untitled], "Walk Wed 23 Dec"), so a file can be matched to its session in the app.
         */
        fun title(s: Session, untitled: (Long) -> String): String = s.name.trim().ifEmpty { untitled(s.startWallMs) }

        /** English fallback matching the list's "Walk %s" (the routes pass the localized one). */
        fun defaultUntitled(zone: ZoneId): (Long) -> String = { ms ->
            "Walk " + app.fieldtick.sessions.format.SessionFormat.shortDay(ms, java.util.Locale.ENGLISH, zone)
        }
    }
}

// =================================================================================================
// Session detail
// =================================================================================================

/** What the map preview of a session shows. */
data class SessionMapData(
    val track: List<MapTrackPoint> = emptyList(),
    val heat: List<HeatCell> = emptyList(),
    val finds: List<MapFind> = emptyList(),
    val colorScale: DoseColorScale = DoseColorScale(),
)

/** Derived from the samples (needs a full read, so it is recomputed only on a slow tick while recording). */
internal data class TrackSummary(
    val hasTrack: Boolean,
    val hottestLat: Double?,
    val hottestLon: Double?,
    val track: List<MapTrackPoint>,
)

class SessionDetailViewModel(
    private val sessionId: Long,
    private val store: RecordsStore,
    private val files: FileStore,
    appScope: CoroutineScope,
    dispatchers: RecordsDispatchers = RecordsDispatchers(),
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val clock: () -> Long = System::currentTimeMillis,
    /** Re-read interval of chart/track while the session is still recording. */
    private val activeRefreshMs: Long = 15_000,
    /** See [SessionsViewModel]: the in-app title of an unnamed session. */
    private val untitled: (Long) -> String = SessionExportJob.defaultUntitled(zone),
) : RecordsViewModel(appScope, dispatchers), SessionDetailActions {
    private val exporting = MutableStateFlow<SessionExportFormat?>(null)
    private val blurOverride = MutableStateFlow<Int?>(null)
    private val sessionFlow = store.observeSession(sessionId)

    /** Changes when the stored data changes enough to re-read samples. */
    private data class DataKey(val start: Long, val end: Long?, val samples: Int)

    private val chart = sessionFlow.filterNotNull()
        .map { DataKey(it.startWallMs, it.endWallMs, it.sampleCount) }
        .distinctUntilChanged()
        .conflate()
        .transform { k ->
            // observeChart(…, Long.MAX_VALUE) would put a recording session into one bucket: use "now".
            emit(store.chart(sessionId, k.start, k.end ?: max(clock(), k.start + 1), MAX_CHART_POINTS))
            if (k.end == null) delay(activeRefreshMs)
        }

    private val trackSummary = sessionFlow.filterNotNull()
        .map { DataKey(it.startWallMs, it.endWallMs, it.sampleCount) }
        .distinctUntilChanged()
        .conflate()
        .transform { k ->
            emit(withContext(dispatchers.io) { summarize(store.samples(sessionId)) })
            if (k.end == null) delay(activeRefreshMs)
        }
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 1)

    private val findItems = combine(store.observeSessionFinds(sessionId), sessionFlow, store.settings) { finds, s, settings ->
        finds.map { SessionsMapper.find(RecordsViewModel.withRockScore(it), { n -> photoPath(files, n) }, s, settings.alarm) }
    }

    private val detail = combine(sessionFlow, store.settings, findItems, store.observeEvents(sessionId), blurOverride) { s, settings, finds, events, blur ->
        Detail(s, settings, finds, events.map(SessionsMapper::event), blur)
    }

    private data class Detail(
        val session: Session?,
        val settings: AppSettings,
        val finds: List<FindItem>,
        val events: List<app.fieldtick.sessions.model.TimelineEvent>,
        val blur: Int?,
    )

    val state: StateFlow<SessionDetailUiState> = combine(
        detail,
        chart.onStart { emit(emptyList()) },
        trackSummary.map<TrackSummary, TrackSummary?> { it }.onStart { emit(null) },
        exporting,
    ) { d, chartPoints, track, exp ->
        val s = d.session
        val display = display(d.settings).let { disp -> d.blur?.let { disp.copy(defaultBlurMeters = it) } ?: disp }
        SessionDetailUiState(
            header = s?.let { SessionsMapper.header(it, d.settings.alarm) },
            chart = chartPoints,
            finds = d.finds,
            events = d.events,
            hasTrack = track?.hasTrack ?: false,
            hottestLat = track?.hottestLat,
            hottestLon = track?.hottestLon,
            exporting = exp,
            loading = s == null || track == null,
            display = display,
        )
    }.flowOn(dispatchers.compute)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SessionDetailUiState(loading = true))

    /** Map preview content: dose-coloured track, heat cells and the session's finds. */
    val map: StateFlow<SessionMapData> = combine(trackSummary, sessionFlow, findItems, store.settings) { t, s, finds, settings ->
        val scale = DoseColorScale(alarm = settings.alarm, backgroundMicroSvH = s?.backgroundMicroSvH)
        val heat = HeatGridAggregator(settings.map.heatCellMeters.coerceAtLeast(1).toDouble()).apply { t.track.forEach { add(it) } }.snapshot()
        SessionMapData(
            track = t.track,
            heat = heat,
            finds = finds.filter { it.hasLocation }.map { mapFind(it) },
            colorScale = scale,
        )
    }.flowOn(dispatchers.compute)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SessionMapData())

    override fun onRename(name: String, note: String) { launchApp { store.renameSession(sessionId, name.trim(), note.trim()) } }
    override fun onSetPrivate(isPrivate: Boolean) { launchApp { store.setSessionPrivate(sessionId, isPrivate) } }

    override fun onDelete(deleteFinds: Boolean) {
        launchApp(R.string.rec_error_delete) {
            if (store.deleteSession(sessionId, deleteFinds)) {
                emit(RecordsEffect.Back)
            } else {
                message(R.string.rec_session_recording_cant_delete)
            }
        }
    }

    override fun onExport(format: SessionExportFormat, target: ExportTarget) = runExport(format, target, blurMeters = 0, publish = false)

    /**
     * Žhavá místa: a publish. Blurred by `SharingConfig.publishBlur(blurMeters, exactConfirmed)` — at least
     * 100 m unless the user confirmed "Exact location" for this share — without serial, notes or private finds.
     */
    override fun onExportForSharing(format: SessionExportFormat, blurMeters: Int, exactConfirmed: Boolean) =
        runExport(format, ExportTarget.SHARE, blurMeters = blurMeters.coerceAtLeast(0), publish = true, exactConfirmed = exactConfirmed)

    private fun runExport(format: SessionExportFormat, target: ExportTarget, blurMeters: Int, publish: Boolean, exactConfirmed: Boolean = false) {
        if (!exporting.compareAndSet(null, format)) return
        launchApp(R.string.rec_error_export) {
            try {
                emit(SessionExportJob(store, files, dispatchers, zone, clock, untitled).export(sessionId, format, target, blurMeters, publish, exactConfirmed))
            } finally {
                exporting.value = null
            }
        }
    }

    override fun onOpenUrl(url: String) = emit(RecordsEffect.OpenUrl(url))

    /** Persists the sharing blur (settings.sharing.blurMeters); the state follows immediately. */
    override fun onBlurChange(meters: Int) {
        val m = meters.coerceAtLeast(0)
        blurOverride.value = m
        launchApp { store.updateSettings { it.copy(sharing = it.sharing.copy(blurMeters = m)) } }
    }

    internal companion object {
        const val MAX_CHART_POINTS = 600
        const val MAX_MAP_POINTS = 2_000

        fun mapFind(f: FindItem) = MapFind(
            id = f.id.toString(), lat = f.lat!!, lon = f.lon!!, title = f.name.ifBlank { "#${f.id}" },
            doseRateMicroSvH = f.peakDoseRate, level = f.level,
        )

        /** Track preview (≤ [MAX_MAP_POINTS], hottest point always kept), hottest valid position, "has GPS". */
        fun summarize(samples: List<app.fieldtick.data.db.SamplePoint>): TrackSummary {
            val geo = samples.filter { s ->
                val lat = s.lat; val lon = s.lon
                lat != null && lon != null && RecordsExports.validPosition(lat, lon)
            }
            if (geo.isEmpty()) return TrackSummary(false, null, null, emptyList())
            val hottest = geo.maxBy { if (it.doseRateMicroSvH.isFinite()) it.doseRateMicroSvH else Double.NEGATIVE_INFINITY }
            val stride = max(1, (geo.size + MAX_MAP_POINTS - 1) / MAX_MAP_POINTS)
            val kept = geo.filterIndexed { i, s -> i % stride == 0 || i == geo.lastIndex || s === hottest }
            return TrackSummary(
                hasTrack = true,
                hottestLat = hottest.lat,
                hottestLon = hottest.lon,
                track = kept.map {
                    MapTrackPoint(
                        it.lat!!, it.lon!!, it.doseRateMicroSvH,
                        elapsedMs = it.elapsedMs, wallMs = it.wallMs,
                    )
                },
            )
        }
    }
}
