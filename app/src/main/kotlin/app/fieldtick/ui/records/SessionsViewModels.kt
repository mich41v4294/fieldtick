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
import app.fieldtick.location.TrackBuilder
import app.fieldtick.location.TrackConfig
import app.fieldtick.location.TrackStep
import app.fieldtick.export.ShareTrim
import app.fieldtick.importer.trip.TripTrim
import app.fieldtick.model.AppSettings
import app.fieldtick.model.GeoFix
import app.fieldtick.model.profile.ElevationProfiles
import app.fieldtick.model.profile.ProfileInput
import app.fieldtick.model.profile.TrackProfile
import app.fieldtick.model.TransportKind
import app.fieldtick.sessions.model.ElevationProfileUi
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
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.catch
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
    private val appVersion: String = "",
    /** Group outings: the "Group: …" chip of walks that were shared in one, and the other members' data for trip files. */
    private val groupRecords: GroupRecordsSource = NoGroupRecords,
) : RecordsViewModel(appScope, dispatchers), SessionsActions {
    private val query = MutableStateFlow("")
    private val filter = MutableStateFlow(SessionFilter.ALL)
    private val _exportFor = MutableStateFlow<Long?>(null)
    private val _exporting = MutableStateFlow<SessionExportFormat?>(null)

    private val _tripFor = MutableStateFlow<List<Long>?>(null)
    private val tripBusy = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Session whose export sheet is open (list overflow → Export). */
    val exportFor: StateFlow<Long?> = _exportFor
    val exporting: StateFlow<SessionExportFormat?> = _exporting

    /** Sessions whose "Share trip" options sheet is open (multi-select, or the export sheet's trip row). */
    val tripFor: StateFlow<List<Long>?> = _tripFor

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
    }.combine(groupRecords.chips().catch { emit(emptyMap()) }) { st, chips ->
        if (chips.isEmpty()) st else st.copy(items = st.items.map { i -> i.groupOutingId?.let { chips[it] }?.let { c -> i.copy(group = c) } ?: i })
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

    override fun onShareTrip(ids: List<Long>) { if (ids.isNotEmpty()) _tripFor.value = ids }

    /** The export sheet's "Share trip…" row: swap it for the trip options sheet. */
    fun openTripFromExport() {
        val id = _exportFor.value ?: return
        _exportFor.value = null
        _tripFor.value = listOf(id)
    }

    fun dismissTrip() { _tripFor.value = null }

    fun shareTrip(ids: List<Long>, options: app.fieldtick.sessions.model.TripShareOptions) {
        _tripFor.value = null
        if (!tripBusy.compareAndSet(false, true)) return
        launchApp(R.string.rec_error_export) {
            try {
                emit(TripExportJob(store, files, dispatchers, zone, clock, untitled, appVersion, groupRecords).export(ids, options))
            } finally {
                tripBusy.set(false)
            }
        }
    }

    private val trimWalks = TrimWalks(store, dispatchers, untitled)

    /** The walks [ids] for the export and trip sheets' "Trim start and end" slider and map. */
    suspend fun trimWalks(ids: List<Long>): List<app.fieldtick.sessions.model.TrimWalk> = trimWalks.load(ids)

    fun export(format: SessionExportFormat, target: ExportTarget, trim: ShareTrim = ShareTrim.OFF) {
        val id = _exportFor.value ?: return
        if (_exporting.value != null) return
        _exporting.value = format
        launchApp(R.string.rec_error_export) {
            try {
                val effect = SessionExportJob(store, files, dispatchers, zone, clock, untitled).export(id, format, target, blurMeters = 0, publish = false, trim = trim)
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
    /** The other members of a group outing: their tracks and finds join GPX/KML/GeoJSON exports (consent per destination). */
    private val groupShare: GroupShareSource = NoGroupShare,
) {
    suspend fun export(
        id: Long,
        format: SessionExportFormat,
        target: ExportTarget,
        blurMeters: Int,
        publish: Boolean,
        exactConfirmed: Boolean = false,
        /** "Trim start and end" of the sheet: only the exported copy is trimmed. */
        trim: ShareTrim = ShareTrim.OFF,
    ): RecordsEffect {
        val session = store.observeSession(id).first() ?: error("Session $id not found")
        val settings = store.settings.first()
        val finds = store.observeSessionFinds(id).first().map { SessionsMapper.find(RecordsViewModel.withRockScore(it), { n -> RecordsViewModel.photoPath(files, n) }, session, settings.alarm) }
        val group = session.groupOutingId?.let { groupShare.snapshot(it) }
        var trimmedAway = false
        val file = withContext(dispatchers.io) {
            val samples = store.samples(id)
            if (format != SessionExportFormat.CSV && RecordsExports.trackPoints(samples).isEmpty()) return@withContext null
            if (TripTrim.window(samples, trim, session.id).blocked) { trimmedAway = true; return@withContext null }
            RecordsExports.writeSession(files, format, session, title(session, untitled), samples, finds, blurMeters, zone, publish, exactConfirmed, group, trim)
        } ?: return RecordsEffect.Message(if (trimmedAway) R.string.rec_export_trim_all else R.string.rec_export_no_gps)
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
    /** The other members' tracks of the group outing, each in the member's colour. */
    val friendTracks: List<app.fieldtick.map.GroupMapMember> = emptyList(),
)

/** Derived from the samples (needs a full read, so it is recomputed only on a slow tick while recording). */
internal data class TrackSummary(
    val hasTrack: Boolean,
    val hottestLat: Double?,
    val hottestLon: Double?,
    val track: List<MapTrackPoint>,
    /** Elevation + dose profile of the whole track; null without usable altitude. */
    val profile: TrackProfile? = null,
    /** Full-resolution time index of the track for the timeline playback; null without a GPS fix. */
    val playback: app.fieldtick.sessions.playback.PlaybackTrack? = null,
    /**
     * Length of the track recomputed from the samples with the shared jitter filter; null without a position. It replaces the
     * stored header distance, so a walk recorded standing still before the filter existed no longer shows kilometres.
     */
    val distanceM: Double? = null,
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
    private val appVersion: String = "",
    private val groupShare: GroupShareSource = NoGroupShare,
    /** The people, tracks and finds of the group outing this walk belongs to; keeps and trip files. */
    private val groupRecords: GroupRecordsSource = NoGroupRecords,
) : RecordsViewModel(appScope, dispatchers), SessionDetailActions {
    private val exporting = MutableStateFlow<SessionExportFormat?>(null)
    private val blurOverride = MutableStateFlow<Int?>(null)
    private val tripBusy = java.util.concurrent.atomic.AtomicBoolean(false)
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

    private val spectraJobs = SpectrogramJobs(store, files, dispatchers)

    /** The walk's spectrum slices (re-read while it records); null when it has none. */
    private val spectra = sessionFlow.filterNotNull()
        .map { DataKey(it.startWallMs, it.endWallMs, it.sampleCount) }
        .distinctUntilChanged()
        .conflate()
        .transform { k ->
            emit(spectraJobs.load(sessionId))
            if (k.end == null) delay(activeRefreshMs)
        }

    private val findItems = combine(store.observeSessionFinds(sessionId), sessionFlow, store.settings) { finds, s, settings ->
        finds.map { SessionsMapper.find(RecordsViewModel.withRockScore(it), { n -> photoPath(files, n) }, s, settings.alarm) }
    }

    /** The group outing of this walk (null for solo walks); a broken group layer never breaks the detail screen. */
    private val groupOuting = sessionFlow.map { it?.groupOutingId }.distinctUntilChanged()
        .flatMapLatest { id -> if (id == null) flowOf(null) else groupRecords.outing(id).catch { emit(null) } }

    private val detail = combine(sessionFlow, store.settings, findItems, store.observeEvents(sessionId), blurOverride) { s, settings, finds, events, blur ->
        Detail(s, settings, finds, SessionsMapper.timeline(events), blur, SessionsMapper.transportFromEvents(events))
    }

    private data class Detail(
        val session: Session?,
        val settings: AppSettings,
        val finds: List<FindItem>,
        val events: List<app.fieldtick.sessions.model.TimelineEvent>,
        val blur: Int?,
        /** Transport recorded in the CONNECTED event (null → [SessionsMapper.inferTransport]). */
        val transport: TransportKind?,
    )

    val state: StateFlow<SessionDetailUiState> = combine(
        detail,
        chart.onStart { emit(emptyList()) },
        trackSummary.map<TrackSummary, TrackSummary?> { it }.onStart { emit(null) },
        exporting,
        combine(groupOuting.onStart { emit(null) }, spectra.onStart { emit(null) }) { g, sp -> g to sp },
    ) { d, chartPoints, track, exp, groupAndSpectra ->
        val (group, spectraUi) = groupAndSpectra
        val s = d.session
        val display = display(d.settings).let { disp -> d.blur?.let { disp.copy(defaultBlurMeters = it) } ?: disp }
        SessionDetailUiState(
            header = s?.let { SessionsMapper.header(it, d.settings.alarm, d.transport) }
                ?.let { h -> track?.distanceM?.let { h.copy(distanceM = it) } ?: h },
            chart = chartPoints,
            // The recorded CONNECTED transport wins over the driver-id inference (dual-transport
            // drivers such as ScintiCore: WIM BLE vs DPU UART).
            finds = d.finds.map { it.copy(transport = d.transport ?: it.transport) },
            events = d.events,
            hasTrack = track?.hasTrack ?: false,
            hottestLat = track?.hottestLat,
            hottestLon = track?.hottestLon,
            startLat = track?.track?.firstOrNull()?.lat,
            startLon = track?.track?.firstOrNull()?.lon,
            endLat = track?.track?.lastOrNull()?.lat,
            endLon = track?.track?.lastOrNull()?.lon,
            exporting = exp,
            loading = s == null || track == null,
            display = display,
            group = group,
            playbackTrack = track?.playback,
            spectra = spectraUi,
            profile = track?.profile?.let { p ->
                val scale = DoseColorScale(alarm = d.settings.alarm, backgroundMicroSvH = s?.backgroundMicroSvH)
                ElevationProfileUi(
                    p,
                    p.points.map { scale.colorArgb(scale.band(it.doseRateMicroSvH)) },
                    peakColorArgb = scale.colorArgb(scale.band(p.maxDosePoint.doseMaxMicroSvH)),
                )
            },
        )
    }.flowOn(dispatchers.compute)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SessionDetailUiState(loading = true))

    /** Map preview content: dose-coloured track, heat cells and the session's finds. */
    val map: StateFlow<SessionMapData> = combine(trackSummary, sessionFlow, findItems, store.settings, groupOuting.onStart { emit(null) }) { t, s, finds, settings, group ->
        val scale = DoseColorScale(alarm = settings.alarm, backgroundMicroSvH = s?.backgroundMicroSvH)
        val heat = HeatGridAggregator(settings.map.heatCellMeters.coerceAtLeast(1).toDouble()).apply { t.track.forEach { add(it) } }.snapshot()
        SessionMapData(
            track = t.track,
            heat = heat,
            // The friends' finds of the outing (mine are among the session's own).
            finds = finds.filter { it.hasLocation }.mapNotNull { mapFind(it) } + group?.finds.orEmpty().filter { !it.isMe }.mapNotNull { groupMapFind(it) },
            colorScale = scale,
            friendTracks = group?.members.orEmpty().filter { !it.isMe && it.track.size >= 2 }.map { m ->
                val pts = m.track.map { app.fieldtick.map.LatLon(it.first, it.second) }
                app.fieldtick.map.GroupMapMember(
                    id = m.key, name = m.name, colourArgb = m.colourArgb, lat = pts.last().lat, lon = pts.last().lon, track = pts,
                )
            },
        )
    }.flowOn(dispatchers.compute)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SessionMapData())

    /** Saves the stretch as a spectrum of this walk and returns its id (for the route to open); null when there is nothing in it. */
    suspend fun saveStretchSpectrum(fromMs: Long, toMs: Long, name: String): Long? {
        val session = sessionFlow.first() ?: return null
        return spectraJobs.saveStretch(session, fromMs, toMs, name)
    }

    override fun onExportSpectrogram() {
        launchApp(R.string.rec_error_export) {
            val session = sessionFlow.first() ?: return@launchApp
            val file = spectraJobs.exportRcspg(session, SessionExportJob.title(session, untitled))
            if (file == null) message(app.fieldtick.sessions.R.string.swalk_export_empty) else emit(RecordsEffect.ShareFile(file, "text/plain", subject = SessionExportJob.title(session, untitled)))
        }
    }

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

    override fun onExport(format: SessionExportFormat, target: ExportTarget, trim: ShareTrim) =
        runExport(format, target, blurMeters = 0, publish = false, trim = trim)

    /**
     * Žhavá místa: a publish. Blurred by `SharingConfig.publishBlur(blurMeters, exactConfirmed)` — at least
     * 100 m unless the user confirmed "Exact location" for this share — without serial, notes or private finds.
     */
    override fun onExportForSharing(format: SessionExportFormat, blurMeters: Int, exactConfirmed: Boolean, trim: ShareTrim) =
        runExport(format, ExportTarget.SHARE, blurMeters = blurMeters.coerceAtLeast(0), publish = true, exactConfirmed = exactConfirmed, trim = trim)

    private val trimWalks = TrimWalks(store, dispatchers, untitled)

    override suspend fun trimWalks(): List<app.fieldtick.sessions.model.TrimWalk> = trimWalks.load(listOf(sessionId))

    private fun runExport(
        format: SessionExportFormat, target: ExportTarget, blurMeters: Int, publish: Boolean, exactConfirmed: Boolean = false, trim: ShareTrim = ShareTrim.OFF,
    ) {
        if (!exporting.compareAndSet(null, format)) return
        launchApp(R.string.rec_error_export) {
            try {
                emit(SessionExportJob(store, files, dispatchers, zone, clock, untitled, groupShare).export(sessionId, format, target, blurMeters, publish, exactConfirmed, trim))
            } finally {
                exporting.value = null
            }
        }
    }

    override fun onShareTrip(options: app.fieldtick.sessions.model.TripShareOptions) {
        if (!tripBusy.compareAndSet(false, true)) return
        launchApp(R.string.rec_error_export) {
            try {
                emit(TripExportJob(store, files, dispatchers, zone, clock, untitled, appVersion, groupRecords).export(listOf(sessionId), options))
            } finally {
                tripBusy.set(false)
            }
        }
    }

    override fun onKeepGroupFind(findUuid: String) {
        launchApp {
            val ok = groupRecords.keepFind(findUuid)
            message(if (ok) R.string.rec_grp_kept else R.string.rec_grp_keep_failed)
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

        fun groupMapFind(f: app.fieldtick.sessions.model.GroupFindRecordUi): MapFind? = MapFind(
            id = "group:${f.uuid}", lat = f.lat ?: return null, lon = f.lon ?: return null,
            title = f.memberName + (f.name.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""),
            doseRateMicroSvH = f.doseRateMicroSvH, wallMs = f.timeMs,
        )

        fun mapFind(f: FindItem): MapFind? = MapFind(
            id = f.id.toString(), lat = f.lat ?: return null, lon = f.lon ?: return null, title = f.name.ifBlank { "#${f.id}" },
            doseRateMicroSvH = f.peakDoseRate, level = f.level,
        )

        /**
         * Elevation profile of [geo] (samples with a valid position, in order). The distance runs through the same
         * gated [TrackBuilder] as the session's header distance, so the profile's end matches the Distance tile; samples
         * the builder rejects (poor accuracy, outliers) are left out. Fixes without a recorded accuracy (imports such as
         * bGeigie logs) have an unknown accuracy and fall back to the minimum-step rule.
         */
        internal fun profileOf(geo: List<app.fieldtick.data.db.SamplePoint>): TrackProfile? {
            if (geo.none { it.altitudeM != null || it.pressureHpa != null }) return null
            val builder = TrackBuilder(TrackConfig())
            val inputs = ArrayList<ProfileInput>(geo.size)
            for (s in geo) {
                val lat = s.lat ?: continue
                val lon = s.lon ?: continue
                val step = builder.add(GeoFix(s.wallMs, s.elapsedMs, lat, lon, s.accuracyM ?: Float.NaN, s.altitudeM))
                if (step is TrackStep.Duplicate || step is TrackStep.PoorAccuracy || step is TrackStep.Outlier) continue
                inputs += ProfileInput(s.wallMs, builder.distanceM, lat, lon, s.altitudeM, s.pressureHpa, s.doseRateMicroSvH)
            }
            return ElevationProfiles.build(inputs)
        }

        /**
         * Cumulative distance at every sample of [geo] (samples with a valid position), through the same gated
         * [TrackBuilder] as the header's distance and [profileOf]; rejected samples repeat the last distance.
         */
        internal fun distancesOf(geo: List<app.fieldtick.data.db.SamplePoint>): DoubleArray {
            val builder = TrackBuilder(TrackConfig())
            val out = DoubleArray(geo.size)
            for ((i, s) in geo.withIndex()) {
                builder.add(GeoFix(s.wallMs, s.elapsedMs, s.lat ?: 0.0, s.lon ?: 0.0, s.accuracyM ?: Float.NaN, s.altitudeM))
                out[i] = builder.distanceM
            }
            return out
        }

        /** Track preview (≤ [MAX_MAP_POINTS], hottest point always kept), hottest valid position, "has GPS". */
        fun summarize(samples: List<app.fieldtick.data.db.SamplePoint>): TrackSummary {
            val geo = samples.filter { s ->
                val lat = s.lat; val lon = s.lon
                lat != null && lon != null && RecordsExports.validPosition(lat, lon)
            }
            if (geo.isEmpty()) return TrackSummary(false, null, null, emptyList())
            val profile = profileOf(geo)
            val cumulative = distancesOf(geo)
            val hottest = geo.maxBy { if (it.doseRateMicroSvH.isFinite()) it.doseRateMicroSvH else Double.NEGATIVE_INFINITY }
            val stride = max(1, (geo.size + MAX_MAP_POINTS - 1) / MAX_MAP_POINTS)
            val kept = geo.filterIndexed { i, s -> i % stride == 0 || i == geo.lastIndex || s === hottest }
            return TrackSummary(
                hasTrack = true,
                hottestLat = hottest.lat,
                hottestLon = hottest.lon,
                profile = profile,
                playback = app.fieldtick.sessions.playback.PlaybackTrack.build(geo, cumulative, profile, rawAltitude = profile != null),
                distanceM = cumulative.lastOrNull(),
                track = kept.mapNotNull {
                    val lat = it.lat ?: return@mapNotNull null
                    val lon = it.lon ?: return@mapNotNull null
                    MapTrackPoint(
                        lat, lon, it.doseRateMicroSvH,
                        elapsedMs = it.elapsedMs, wallMs = it.wallMs,
                    )
                },
            )
        }
    }
}
