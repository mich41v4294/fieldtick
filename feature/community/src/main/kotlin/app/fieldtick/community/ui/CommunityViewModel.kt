package app.fieldtick.community.ui

import app.fieldtick.community.data.CommunityNames
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.fieldtick.community.data.AreaQuery
import app.fieldtick.community.data.Capability
import app.fieldtick.community.data.CommunityArea
import app.fieldtick.community.data.CommunityAreas
import app.fieldtick.community.data.CommunityFilter
import app.fieldtick.community.data.CommunityFilters
import app.fieldtick.community.data.CommunityPoint
import app.fieldtick.community.data.CommunityRoute
import app.fieldtick.community.data.CommunitySearchHit
import app.fieldtick.community.data.CommunitySource
import app.fieldtick.community.data.Coverage
import app.fieldtick.community.data.FilterCapabilities
import app.fieldtick.community.data.LoadError
import app.fieldtick.community.data.LoadResult
import app.fieldtick.community.data.ManualRefreshGuard
import app.fieldtick.community.data.Loaded
import app.fieldtick.community.data.NearMe
import app.fieldtick.community.data.NearbyCandidates
import app.fieldtick.community.data.NearbyItem
import app.fieldtick.community.data.OwnFind
import app.fieldtick.community.data.RecordKind
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.GeoMath
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapPosition
import app.fieldtick.map.MapViewport
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.Normalizer

/**
 * State holder of every community layer in the Map tab (one per registered [CommunitySource]).
 *
 * Per source, the [app.fieldtick.community.data.SourceInfo.coverage] decides how points arrive:
 * - [Coverage.Bulk]: one cached list (cached copy first, then a polite refresh if stale);
 * - [Coverage.Viewport]: the debounced, zoom-gated, quantised view box (the source caches per box).
 *
 * "Routes in view" follow the camera the same way (debounced, ≥ [ROUTES_MIN_ZOOM], only while routes
 * are shown). Their geometry is loaded in the background for the map; full detail sheets still load
 * on tap. Selection, panels, search and near me are shared: one selection across all sources, near me
 * merges every enabled source.
 */
@OptIn(FlowPreview::class)
class CommunityViewModel(
    private val sources: List<CommunitySource>,
    private val prefs: CommunityPrefs = CommunityPrefs.InMemory(),
    private val now: () -> Long = System::currentTimeMillis,
    viewportDebounceMs: Long = 1_200,
) : ViewModel() {
    private val byId = sources.associateBy { it.info.id }

    private val _state = MutableStateFlow(
        CommunityUiState(
            layers = sources.map { s ->
                val on = prefs.enabled(s.info.id, s.info.enabledByDefault)
                LayerState(info = s.info, enabled = on, showIntro = on && needsIntro(s))
            },
        ),
    )
    val state: StateFlow<CommunityUiState> = _state.asStateFlow()

    private val _camera = MutableSharedFlow<CameraRequest>(extraBufferCapacity = 8)
    val camera: SharedFlow<CameraRequest> = _camera.asSharedFlow()

    private val viewport = MutableStateFlow<MapViewport?>(null)
    private var detailJob: Job? = null
    private var searchJob: Job? = null
    private val refreshJobs = HashMap<String, Job>()
    private val viewportJobs = HashMap<String, Job>()
    private val routeDetailJobs = HashMap<Pair<String, Long>, Job>()
    private val started = HashSet<String>()
    private val manualGuard = ManualRefreshGuard()
    private val noteJobs = HashMap<String, Job>()

    init {
        for (s in sources) if (layer(s.info.id)?.enabled == true) start(s)
        viewModelScope.launch {
            viewport.filterNotNull().debounce(viewportDebounceMs).collectLatest { v ->
                for (l in _state.value.enabledLayers) followViewport(l.id, v, force = false)
            }
        }
    }

    private fun needsIntro(s: CommunitySource) = s.info.texts.introTitle != null && !prefs.introSeen(s.info.id)

    private fun layer(id: String): LayerState? = _state.value.layer(id)

    private fun updateLayer(id: String, f: (LayerState) -> LayerState) =
        _state.update { st -> st.copy(layers = st.layers.map { if (it.id == id) f(it) else it }) }

    /** First use of a layer: cached copy first (instant, offline), then a polite refresh if stale. */
    private fun start(s: CommunitySource) {
        if (!started.add(s.info.id)) return
        if (s.info.coverage is Coverage.Viewport) {
            updateLayer(s.info.id) { it.copy(status = it.status.copy(loading = false)) }
            loadStations(s, force = false)
            loadAreas(s, force = false)
            return
        }
        viewModelScope.launch {
            s.cachedPoints()?.let { applyPoints(s.info.id, it, error = null) }
            if (areasWanted(s)) s.cachedAreas()?.let { c -> updateLayer(s.info.id) { it.copy(areas = c.data, areasFetchedAtMs = c.fetchedAtMs) } }
            refreshLayer(s, force = false)
        }
    }

    /** Layer switch in the Map tab. Off clears what belongs to it; its data stays cached. */
    fun setEnabled(sourceId: String, on: Boolean) {
        val s = byId[sourceId] ?: return
        prefs.setEnabled(sourceId, on)
        updateLayer(sourceId) { it.copy(enabled = on, showIntro = on && needsIntro(s)) }
        if (!on) {
            _state.update { st ->
                val sel = st.selection?.takeIf { it.sourceId != sourceId }
                val any = st.enabled
                st.copy(
                    selection = sel,
                    routeBounds = if (sel == null) null else st.routeBounds,
                    routeScrub = if (sel == null) null else st.routeScrub,
                    panel = if (any) st.panel else Panel.NONE,
                    search = if (any) st.search else SearchState(),
                    nearAnchor = if (any) st.nearAnchor else null,
                )
            }
            recomputeNearMe()
            return
        }
        start(s)
        viewport.value?.let { v -> viewModelScope.launch { followViewport(sourceId, v, force = false) } }
        recomputeNearMe()
    }

    fun dismissEmpty(sourceId: String) = updateLayer(sourceId) { it.copy(emptyDismissed = true) }

    fun dismissIntro(sourceId: String) {
        prefs.setIntroSeen(sourceId)
        updateLayer(sourceId) { it.copy(showIntro = false) }
    }

    /**
     * Opens "near" a given place (from a find or a session), near-me sheet anchored there. When no
     * layer is on, [preferredSource] (else the top-most source) is switched on.
     */
    fun showNearAt(at: LatLon, preferredSource: String? = null) {
        if (!_state.value.enabled) (preferredSource?.takeIf { it in byId } ?: sources.lastOrNull()?.info?.id)?.let { setEnabled(it, true) }
        // The host map flies there itself (it knows when its camera is ready).
        _state.update { it.copy(nearAnchor = at, panel = Panel.NEAR_ME, selection = null, search = it.search.copy(active = false)) }
        recomputeNearMe()
    }

    // ---- data --------------------------------------------------------------------------------------

    /**
     * Refresh every enabled layer ([force] = the user asked: skips the 24 h cache age, still revalidates with
     * ETag and is let through once per minute per source; a faster second tap only shows "Updated just now").
     */
    fun refresh(force: Boolean = true) {
        for (l in _state.value.enabledLayers) {
            val s = byId[l.id] ?: continue
            if (force && !manualGuard.tryAcquire(l.id, now())) {
                showJustNow(l.id)
                continue
            }
            refreshLayer(s, force)
        }
    }

    private fun showJustNow(id: String) {
        updateLayer(id) { it.copy(refreshedJustNow = true) }
        noteJobs[id]?.cancel()
        noteJobs[id] = viewModelScope.launch {
            kotlinx.coroutines.delay(JUST_NOW_MS)
            updateLayer(id) { it.copy(refreshedJustNow = false) }
        }
    }

    private fun refreshLayer(s: CommunitySource, force: Boolean) {
        val id = s.info.id
        refreshJobs[id]?.cancel()
        refreshJobs[id] = viewModelScope.launch {
            if (s.info.coverage is Coverage.Viewport) {
                updateLayer(id) { it.copy(emptyDismissed = false) }
                viewport.value?.let { followViewport(id, it, force) }
                loadStations(s, force)
                loadAreas(s, force)
                return@launch
            }
            updateLayer(id) { it.copy(status = it.status.copy(loading = true), emptyDismissed = false) }
            try {
                when (val r = s.points(null, force)) {
                    is LoadResult.Ok -> applyPoints(id, r.value, r.value.error)
                    is LoadResult.Failed -> updateLayer(id) {
                        it.copy(status = it.status.copy(loading = false, error = r.error, empty = it.allPoints.isEmpty()))
                    }
                }
                if (s.info.has(Capability.STATIONS)) {
                    when (val st = s.stations(force)) {
                        is LoadResult.Ok -> updateLayer(id) { it.copy(stations = st.value.data) }
                        is LoadResult.Failed -> Unit
                    }
                }
                loadAreasNow(s, force)
            } finally {
                updateLayer(id) { it.copy(status = it.status.copy(loading = false)) } // also when a newer refresh cancels this one
            }
            recomputeNearMe()
            if (force) viewport.value?.let { loadRoutes(id, it, force = true) }
        }
    }

    private fun loadStations(s: CommunitySource, force: Boolean) {
        if (!s.info.has(Capability.STATIONS)) return
        viewModelScope.launch {
            (s.stations(force) as? LoadResult.Ok)?.let { r -> updateLayer(s.info.id) { it.copy(stations = r.value.data) } }
        }
    }

    private fun areasWanted(s: CommunitySource): Boolean =
        s.info.has(Capability.AREAS) && layer(s.info.id)?.filter?.showAreas == true

    /** Areas of a source that has them: one cached bulk list (a request only when it is stale or [force]d), only while shown. */
    private fun loadAreas(s: CommunitySource, force: Boolean) {
        if (!areasWanted(s)) return
        viewModelScope.launch { loadAreasNow(s, force) }
    }

    private suspend fun loadAreasNow(s: CommunitySource, force: Boolean) {
        if (!areasWanted(s)) return
        (s.areas(force) as? LoadResult.Ok)?.let { r ->
            updateLayer(s.info.id) { it.copy(areas = r.value.data, areasFetchedAtMs = r.value.fetchedAtMs) }
            recomputeNearMe()
        }
    }

    /**
     * Names learned from opened point details, per source. Bulk lists may carry no names; once a detail is
     * loaded the real name is kept for every list (area places, nearby, search) until the list reloads.
     */
    private val learnedTitles = HashMap<String, HashMap<Long, String>>()

    private fun withLearnedTitles(sourceId: String, list: List<CommunityPoint>): List<CommunityPoint> {
        val known = learnedTitles[sourceId] ?: return list
        return list.map { p -> if (p.title == null) known[p.id]?.let { p.copy(title = it) } ?: p else p }
    }

    private fun learnTitle(sourceId: String, id: Long, title: String?) {
        val t = CommunityNames.normalise(title) ?: return
        learnedTitles.getOrPut(sourceId) { HashMap() }[id] = t
        updateLayer(sourceId) { l ->
            if (l.allPoints.none { it.id == id && it.title == null }) l
            else l.copy(allPoints = withLearnedTitles(sourceId, l.allPoints), points = withLearnedTitles(sourceId, l.points))
        }
        recomputeNearMe()
    }

    // ---- lazy names (bulk lists may carry none) ------------------------------------------------------

    private var namesKey: String? = null
    private var namesJob: Job? = null
    private var namesBudget = MAX_NAME_REQUESTS
    private val namesTried = HashSet<Pair<String, Long>>()

    /**
     * A list (area places, Near me) shows these points: fetch the names that are still missing, one by one through
     * the source's own polite client and detail cache. Only rows on screen are passed in; ids already named or
     * already tried are skipped; at most [MAX_NAME_REQUESTS] per list opening ([listKey] changes = new opening).
     */
    fun requestPointNames(sourceId: String, ids: List<Long>, listKey: String) {
        val s = byId[sourceId] ?: return
        if (listKey != namesKey) {
            namesKey = listKey
            namesBudget = MAX_NAME_REQUESTS
            namesJob?.cancel()
        }
        val unnamedIds = layer(sourceId)?.allPoints.orEmpty().filter { it.title == null }.map { it.id }.toSet()
        val todo = ids.distinct().filter { it in unnamedIds && (sourceId to it) !in namesTried }.take(namesBudget)
        namesTried.addAll(todo.map { sourceId to it }) // only what is really asked; ids beyond the budget stay askable
        if (todo.isEmpty()) return
        namesBudget -= todo.size
        val prev = namesJob
        namesJob = viewModelScope.launch {
            prev?.join()
            for (id in todo) {
                val ok = s.pointDetail(id, false) as? LoadResult.Ok
                if (ok != null) learnTitle(sourceId, id, ok.value.data.title) else namesTried.remove(sourceId to id) // a failed (offline) lookup may be retried
            }
        }
    }

    private fun applyPoints(id: String, l0: Loaded<List<CommunityPoint>>, error: LoadError?) {
        val l = l0.copy(data = withLearnedTitles(id, l0.data))
        updateLayer(id) {
            it.copy(
                allPoints = l.data,
                points = filterPoints(l.data, it.filter),
                capabilities = FilterCapabilities.of(l.data),
                status = it.status.copy(fetchedAtMs = l.fetchedAtMs, fromCache = l.fromCache, error = error, empty = false),
            )
        }
    }

    private fun filterPoints(all: List<CommunityPoint>, f: CommunityFilter): List<CommunityPoint> {
        val t = now()
        return all.filter { CommunityFilters.matches(it, f, t) }
    }

    fun setFilter(sourceId: String, f: CommunityFilter) {
        val before = layer(sourceId)?.filter ?: return
        updateLayer(sourceId) { it.copy(filter = f, points = filterPoints(it.allPoints, f)) }
        recomputeNearMe()
        if (f.showAreas && !before.showAreas) byId[sourceId]?.let { loadAreas(it, force = false) }
        if (f.showRoutes && !before.showRoutes) viewport.value?.let { v -> viewModelScope.launch { loadRoutes(sourceId, v, force = false) } }
    }

    fun resetFilters(sourceId: String) {
        val l = layer(sourceId) ?: return
        setFilter(sourceId, CommunityFilter(heatmap = l.filter.heatmap))
    }

    // ---- camera: viewport points and routes in view -----------------------------------------------

    fun onViewport(v: MapViewport) {
        viewport.value = v
        // Without GPS, "near me" measures from the map centre: keep it in step with panning.
        val s = _state.value
        if (s.panel == Panel.NEAR_ME && s.position == null && s.nearAnchor == null) recomputeNearMe()
    }

    private suspend fun followViewport(id: String, v: MapViewport, force: Boolean) {
        val s = byId[id] ?: return
        if (s.info.coverage is Coverage.Viewport) {
            viewportJobs[id]?.cancel()
            val job = viewModelScope.launch { loadViewportPoints(s, v, force) }
            viewportJobs[id] = job
        }
        loadRoutes(id, v, force)
    }

    private suspend fun loadViewportPoints(s: CommunitySource, v: MapViewport, force: Boolean) {
        val id = s.info.id
        val cov = s.info.coverage as? Coverage.Viewport ?: return
        if (layer(id)?.enabled != true) return
        if (v.zoom < cov.minZoom) {
            // Keep what is drawn (still correct where it is); ask the user to zoom in for more.
            updateLayer(id) { it.copy(needZoom = true, status = it.status.copy(loading = false)) }
            return
        }
        updateLayer(id) { it.copy(needZoom = false, status = it.status.copy(loading = true)) }
        try {
            when (val r = s.points(AreaQuery(v.bounds, v.zoom), force)) {
                is LoadResult.Ok -> {
                    applyPoints(id, r.value, r.value.error)
                    updateLayer(id) { it.copy(status = it.status.copy(loading = false)) }
                }
                is LoadResult.Failed -> updateLayer(id) { it.copy(status = it.status.copy(loading = false, error = r.error)) }
            }
        } finally {
            // A newer viewport (collectLatest) or a refresh cancels this load half way: the row must not keep saying "Loading…"
            // (QA pass 1: stale "Loading…" under "4756 places · up to date").
            updateLayer(id) { it.copy(status = it.status.copy(loading = false)) }
        }
        recomputeNearMe()
    }

    private suspend fun loadRoutes(id: String, v: MapViewport, force: Boolean) {
        val s = byId[id] ?: return
        val l = layer(id) ?: return
        if (!s.info.has(Capability.ROUTES) || !l.enabled || !l.filter.showRoutes) return
        // Viewport sources can only discover drives from readings at their own minimum zoom.
        val minZoom = maxOf(ROUTES_MIN_ZOOM, (s.info.coverage as? Coverage.Viewport)?.minZoom ?: 0.0)
        if (v.zoom < minZoom) {
            updateLayer(id) { it.copy(routes = RoutesInView(needZoom = true)) }
            return
        }
        updateLayer(id) { it.copy(routes = it.routes.copy(loading = true, needZoom = false)) }
        when (val r = s.routesIn(v.bounds, v.zoom, force)) {
            is LoadResult.Ok -> {
                val items = r.value.data
                updateLayer(id) { current ->
                    val ids = items.mapTo(HashSet()) { it.id }
                    current.copy(
                        routes = RoutesInView(
                            loading = false,
                            items = items,
                            needZoom = false,
                            error = r.value.error,
                            // Keep already loaded geometry for routes that are still in view.
                            routeDetails = current.routes.routeDetails.filterKeys { it in ids },
                        ),
                    )
                }
                // A summary is enough for the routes panel; fetch its geometry separately so every
                // visible route can be drawn without requiring a detail-sheet selection.
                loadRouteDetails(id, items, force)
            }
            is LoadResult.Failed -> updateLayer(id) { it.copy(routes = it.routes.copy(loading = false, error = r.error)) }
        }
    }

    /** Load a bounded set of route geometries, publishing each one as soon as it arrives. */
    private fun loadRouteDetails(id: String, routes: List<CommunityRoute>, force: Boolean) {
        val source = byId[id] ?: return
        val current = layer(id)?.routes?.routeDetails.orEmpty()
        val missing = routes
            .filter { force || current[it.id] !is Remote.Ready }
            .filter { (id to it.id) !in routeDetailJobs }
            .take(MAX_ROUTE_DETAILS)
        for (route in missing) {
            val key = id to route.id
            val job = viewModelScope.launch {
                val remote = source.routeDetail(route.id, force).toRemote()
                updateLayer(id) { currentLayer ->
                    // A slower response for a route that has left the view must not resurrect it.
                    if (currentLayer.routes.items.none { it.id == route.id }) currentLayer
                    else currentLayer.copy(
                        routes = currentLayer.routes.copy(
                            routeDetails = currentLayer.routes.routeDetails + (route.id to remote),
                        ),
                    )
                }
            }
            routeDetailJobs[key] = job
            job.invokeOnCompletion { routeDetailJobs.remove(key) }
        }
    }

    // ---- selection ---------------------------------------------------------------------------------

    fun selectPoint(sourceId: String, id: Long, fly: Boolean = false) {
        val s = byId[sourceId] ?: return
        val p = layer(sourceId)?.allPoints?.firstOrNull { it.id == id }
        _state.update { it.copy(selection = Selection.Point(sourceId, p, id, Remote.Loading), panel = Panel.NONE, routeBounds = null, routeScrub = null, search = it.search.copy(active = false)) }
        if (p != null) _camera.tryEmit(if (fly) CameraRequest.FlyTo(LatLon(p.lat, p.lon), FOCUS_ZOOM) else CameraRequest.Reveal(LatLon(p.lat, p.lon)))
        loadDetail { force ->
            val r = s.pointDetail(id, force)
            (r as? LoadResult.Ok)?.let { learnTitle(sourceId, id, it.value.data.title) }
            _state.update { st ->
                val sel = st.selection as? Selection.Point ?: return@update st
                if (sel.id != id || sel.sourceId != sourceId) return@update st
                st.copy(selection = sel.copy(detail = r.toRemote()))
            }
        }
    }

    fun selectStation(sourceId: String, id: Long, fly: Boolean = false) {
        val s = byId[sourceId] ?: return
        val st0 = layer(sourceId)?.stations?.firstOrNull { it.id == id }
        _state.update { it.copy(selection = Selection.Station(sourceId, st0, id, Remote.Loading), panel = Panel.NONE, routeBounds = null, routeScrub = null, search = it.search.copy(active = false)) }
        if (st0 != null) _camera.tryEmit(if (fly) CameraRequest.FlyTo(LatLon(st0.lat, st0.lon), FOCUS_ZOOM) else CameraRequest.Reveal(LatLon(st0.lat, st0.lon)))
        loadDetail { force ->
            val r = s.stationHistory(id, force)
            _state.update { st ->
                val sel = st.selection as? Selection.Station ?: return@update st
                if (sel.id != id || sel.sourceId != sourceId) return@update st
                st.copy(selection = sel.copy(history = r.toRemote()))
            }
        }
    }

    fun selectRoute(sourceId: String, id: Long, summary: CommunityRoute? = null) {
        val s = byId[sourceId] ?: return
        val sum = summary ?: layer(sourceId)?.routes?.items?.firstOrNull { it.id == id }
        _state.update { it.copy(selection = Selection.Route(sourceId, sum, id, Remote.Loading), panel = Panel.NONE, routeBounds = null, routeScrub = null, search = it.search.copy(active = false)) }
        loadDetail { force ->
            val r = s.routeDetail(id, force)
            val bounds = (r as? LoadResult.Ok)?.value?.data?.samples?.takeIf { it.isNotEmpty() }?.let { smp -> GeoBounds.of(smp.map { LatLon(it.lat, it.lon) }) }
            _state.update { st ->
                val sel = st.selection as? Selection.Route ?: return@update st
                if (sel.id != id || sel.sourceId != sourceId) return@update st
                st.copy(selection = sel.copy(detail = r.toRemote()), routeBounds = bounds)
            }
            if (bounds != null) _camera.tryEmit(CameraRequest.Fit(bounds))
        }
    }

    /** Opens an area from the loaded list (or, for a hit not in it, the link to the original) and fits it into view. */
    fun selectArea(sourceId: String, id: Long, fallbackTitle: String? = null) {
        val area = layer(sourceId)?.areas?.firstOrNull { it.id == id }
        if (area == null) {
            _state.update { it.copy(selection = Selection.Other(sourceId, RecordKind.AREA, id, fallbackTitle ?: "#$id"), panel = Panel.NONE, routeBounds = null, routeScrub = null, search = it.search.copy(active = false)) }
            return
        }
        detailJob?.cancel()
        _state.update { it.copy(selection = Selection.Area(sourceId, area, id), panel = Panel.NONE, routeBounds = null, routeScrub = null, search = it.search.copy(active = false)) }
        _camera.tryEmit(CameraRequest.Fit(area.bounds))
    }

    fun selectSpectrum(sourceId: String, id: Long, hit: CommunitySearchHit? = null) {
        val s = byId[sourceId] ?: return
        _state.update { it.copy(selection = Selection.Spectrum(sourceId, hit, id, Remote.Loading), panel = Panel.NONE, routeBounds = null, routeScrub = null, search = it.search.copy(active = false)) }
        if (hit?.lat != null && hit.lon != null) _camera.tryEmit(CameraRequest.FlyTo(LatLon(hit.lat, hit.lon), FOCUS_ZOOM))
        loadDetail { force ->
            val r = s.spectrum(id, force)
            _state.update { st ->
                val sel = st.selection as? Selection.Spectrum ?: return@update st
                if (sel.id != id || sel.sourceId != sourceId) return@update st
                st.copy(selection = sel.copy(detail = r.toRemote()))
            }
            val sp = (r as? LoadResult.Ok)?.value?.data
            if (hit?.lat == null && sp?.lat != null && sp.lon != null) _camera.tryEmit(CameraRequest.FlyTo(LatLon(sp.lat, sp.lon), FOCUS_ZOOM))
        }
    }

    fun selectNearby(item: NearbyItem) {
        when (item.kind) {
            RecordKind.STATION -> selectStation(item.sourceId, item.id, fly = true)
            RecordKind.AREA -> selectArea(item.sourceId, item.id, item.title)
            else -> selectPoint(item.sourceId, item.id, fly = true)
        }
    }

    fun selectSearchRow(row: SearchRow) {
        val src = row.sourceId
        when (row.kind) {
            RecordKind.POINT -> selectPoint(src, row.id, fly = true)
            RecordKind.STATION -> selectStation(src, row.id, fly = true)
            RecordKind.ROUTE -> selectRoute(src, row.id, CommunityRoute(row.id, row.title, null, null, null, null, null, null))
            RecordKind.SPECTRUM -> selectSpectrum(src, row.id, CommunitySearchHit(row.kind, row.id, row.title, row.lat, row.lon))
            RecordKind.AREA -> if (layer(src)?.areas?.any { it.id == row.id } == true) {
                selectArea(src, row.id, row.title)
            } else {
                _state.update { it.copy(selection = Selection.Other(src, row.kind, row.id, row.title), search = it.search.copy(active = false)) }
                if (row.lat != null && row.lon != null) _camera.tryEmit(CameraRequest.FlyTo(LatLon(row.lat, row.lon), FOCUS_ZOOM))
            }
            RecordKind.ITEM -> {
                _state.update { it.copy(selection = Selection.Other(src, row.kind, row.id, row.title), search = it.search.copy(active = false)) }
                if (row.lat != null && row.lon != null) _camera.tryEmit(CameraRequest.FlyTo(LatLon(row.lat, row.lon), FOCUS_ZOOM))
            }
        }
    }

    /** Retry the detail that failed (forces a network attempt). */
    fun retryDetail() {
        forceNextDetail = true
        when (val s = _state.value.selection) {
            is Selection.Point -> selectPoint(s.sourceId, s.id)
            is Selection.Station -> selectStation(s.sourceId, s.id)
            is Selection.Route -> selectRoute(s.sourceId, s.id, s.summary)
            is Selection.Spectrum -> selectSpectrum(s.sourceId, s.id, s.hit)
            else -> Unit
        }
    }

    fun clearSelection() {
        detailJob?.cancel()
        _state.update { it.copy(selection = null, routeBounds = null, routeScrub = null) }
    }

    /**
     * A sample scrubbed on the open route's dose-along-route chart: the map shows that point (and
     * reveals it above the sheet), like the session detail's chart scrubbing. [hit] null, or no
     * route open, clears the scrub.
     */
    fun setRouteScrub(hit: RouteScrubHit?) {
        val sel = _state.value.selection as? Selection.Route
        if (hit == null || sel == null) {
            clearRouteScrub()
            return
        }
        val scrub = RouteScrub(sel.sourceId, sel.id, hit.index, LatLon(hit.sample.lat, hit.sample.lon), hit.sample.microSvH)
        if (_state.value.routeScrub == scrub) return
        _state.update { it.copy(routeScrub = scrub) }
        _camera.tryEmit(CameraRequest.Reveal(scrub.at))
    }

    fun clearRouteScrub() {
        _state.update { if (it.routeScrub == null) it else it.copy(routeScrub = null) }
    }

    /** Restore the selected route after the user has panned or zoomed away from it. */
    fun fitRoute() {
        val bounds = _state.value.routeBounds ?: return
        _camera.tryEmit(CameraRequest.Fit(bounds))
    }

    private var forceNextDetail = false

    private fun loadDetail(block: suspend (force: Boolean) -> Unit) {
        detailJob?.cancel()
        val force = forceNextDetail
        forceNextDetail = false
        detailJob = viewModelScope.launch { block(force) }
    }

    // ---- panels / near me ------------------------------------------------------------------------

    /** Toggle a shared panel; [filtersFor] picks the source of the FILTERS panel. */
    fun showPanel(p: Panel, filtersFor: String? = null) {
        _state.update {
            val next = if (it.panel == p && (p != Panel.FILTERS || filtersFor == it.filtersFor)) Panel.NONE else p
            val keepsSelection = next == Panel.NONE
            it.copy(
                panel = next,
                filtersFor = if (next == Panel.FILTERS) filtersFor ?: it.enabledLayers.firstOrNull()?.id else it.filtersFor,
                search = it.search.copy(active = false),
                nearAnchor = if (next == Panel.NEAR_ME) it.nearAnchor else null,
                selection = if (keepsSelection) it.selection else null,
                routeScrub = if (keepsSelection) it.routeScrub else null,
            )
        }
        if (_state.value.panel == Panel.NEAR_ME) recomputeNearMe()
    }

    fun setPosition(p: MapPosition?) {
        val old = _state.value.position
        _state.update { it.copy(position = p) }
        val moved = old == null || p == null || GeoMath.distanceMeters(old.lat, old.lon, p.lat, p.lon) > 25
        if (moved) recomputeNearMe()
    }

    fun setOwnFinds(finds: List<OwnFind>) = _state.update { it.copy(ownFinds = finds) }

    private fun recomputeNearMe() {
        val s = _state.value
        if (s.panel != Panel.NEAR_ME) return
        val pos = s.position?.let { LatLon(it.lat, it.lon) }?.takeIf { it.isValid }
        val anchor = s.nearAnchor?.takeIf { it.isValid }
        val from = anchor ?: pos ?: viewport.value?.center
        if (from == null) {
            _state.update { it.copy(nearMe = NearMeState.Locating) }
            return
        }
        val items = NearMe.nearestAcross(from, s.enabledLayers.map { NearbyCandidates(it.id, it.points, it.visibleStations, it.visibleAreas) })
        _state.update { it.copy(nearMe = NearMeState.Ready(from, anchor == null && pos != null, items, anchored = anchor != null)) }
    }

    // ---- search ----------------------------------------------------------------------------------

    fun openSearch() = _state.update { it.copy(search = it.search.copy(active = true), panel = Panel.NONE) }

    fun closeSearch() {
        searchJob?.cancel()
        _state.update { it.copy(search = SearchState()) }
    }

    /** Local, instant suggestions from the loaded lists of every enabled layer (no request per keystroke). */
    fun onSearchQuery(q: String) {
        val s = _state.value
        val norm = fold(q)
        val rows = if (norm.length < 2) emptyList() else buildList {
            val idQuery = q.trim().removePrefix("#").toLongOrNull()
            for (l in s.enabledLayers) {
                for (p in l.allPoints) {
                    if (size >= 8) break
                    val byId = p.id == idQuery
                    val t = p.title
                    if (byId || (t != null && fold(t).contains(norm))) add(SearchRow(RecordKind.POINT, p.id, t ?: "#${p.id}", p.lat, p.lon, p.reading.microSvH, l.id, unnamed = t == null))
                }
            }
            for (l in s.enabledLayers) {
                for (st in l.stations) {
                    if (size >= 12) break
                    if (fold(st.name).contains(norm)) add(SearchRow(RecordKind.STATION, st.id, st.name, st.lat, st.lon, st.latest?.microSvH, l.id))
                }
            }
        }
        val areaRows = if (norm.length < 2) emptyList() else buildList {
            val idQuery = q.trim().removePrefix("#").toLongOrNull()
            for (l in s.enabledLayers) for (a in l.visibleAreas) {
                if (size >= MAX_AREA_ROWS) break
                if (CommunityAreas.matches(a, norm, ::fold, idQuery)) {
                    val at = CommunityAreas.labelPoint(a)
                    add(SearchRow(RecordKind.AREA, a.id, a.name, at.lat, at.lon, null, l.id))
                }
            }
        }
        _state.update { it.copy(search = it.search.copy(query = q, active = true, local = areaRows + rows, remote = null)) }
    }

    /** Server search of every enabled source that has one, only on explicit submit. */
    fun submitSearch() {
        val q = _state.value.search.query.trim()
        if (q.length < 2) return
        val targets = _state.value.enabledLayers.filter { it.info.has(Capability.SEARCH) }
        if (targets.isEmpty()) return
        searchJob?.cancel()
        _state.update { it.copy(search = it.search.copy(remote = Remote.Loading)) }
        searchJob = viewModelScope.launch {
            val results = targets.map { l -> async { l to (byId[l.id]?.search(q) ?: LoadResult.Failed(LoadError.NOT_FOUND)) } }.awaitAll()
            val ok = results.mapNotNull { (l, r) -> (r as? LoadResult.Ok)?.let { l to it.value } }
            val remote: Remote<List<SearchRow>> = if (ok.isEmpty()) {
                Remote.Failed((results.first().second as LoadResult.Failed).error)
            } else {
                val rows = ok.flatMap { (l, v) -> searchRows(v.data, l.allPoints, l.id) }
                Remote.Ready(Loaded(rows, ok.maxOf { it.second.fetchedAtMs }, ok.all { it.second.fromCache }, stale = false, error = ok.firstNotNullOfOrNull { it.second.error }))
            }
            _state.update { s -> if (s.search.query.trim() != q) s else s.copy(search = s.search.copy(remote = remote)) }
        }
    }

    companion object {
        /** Name look-ups allowed per opened list. */
        const val MAX_NAME_REQUESTS = 20

        /** How long the calm "Updated just now" note stays after a refresh tapped inside the guard window. */
        const val JUST_NOW_MS = 4_000L
        const val ROUTES_MIN_ZOOM = 10.0
        /** Bound concurrent detail requests and the amount of geometry sent to MapLibre. */
        const val MAX_ROUTE_DETAILS = 30
        const val FOCUS_ZOOM = 15.5
        /** Area rows come first (there are few of them) but stay few, so the unified search's short list keeps places too. */
        const val MAX_AREA_ROWS = 3

        /** Case- and diacritics-insensitive ("Příbram" ~ "pribram"). */
        fun fold(s: String): String =
            Normalizer.normalize(s.trim().lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

        fun searchRows(hits: List<CommunitySearchHit>, points: List<CommunityPoint>, sourceId: String = ""): List<SearchRow> = hits.map { h ->
            SearchRow(h.kind, h.id, h.title, h.lat, h.lon, if (h.kind == RecordKind.POINT) points.firstOrNull { it.id == h.id }?.reading?.microSvH else null, sourceId)
        }
    }
}

private fun <T> LoadResult<T>.toRemote(): Remote<T> = when (this) {
    is LoadResult.Ok -> Remote.Ready(value)
    is LoadResult.Failed -> Remote.Failed(error)
}
