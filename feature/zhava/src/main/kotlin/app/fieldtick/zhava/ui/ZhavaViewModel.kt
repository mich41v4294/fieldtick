package app.fieldtick.zhava.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.GeoMath
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapPosition
import app.fieldtick.map.MapViewport
import app.fieldtick.zhava.data.FilterCapabilities
import app.fieldtick.zhava.data.LoadResult
import app.fieldtick.zhava.data.Loaded
import app.fieldtick.zhava.data.NearMe
import app.fieldtick.zhava.data.OwnFind
import app.fieldtick.zhava.data.ZhavaFilter
import app.fieldtick.zhava.data.ZhavaFilters
import app.fieldtick.zhava.data.ZhavaKind
import app.fieldtick.zhava.data.ZhavaPoint
import app.fieldtick.zhava.data.ZhavaRouteSummary
import app.fieldtick.zhava.data.ZhavaSearchHit
import app.fieldtick.zhava.data.ZhavaSource
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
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
 * State holder of the Žhavá místa viewer. All map content comes from two cached bulk lists
 * (places, stations); the only request that follows the camera is "routes in view" (debounced,
 * quantised, ≥ zoom [ROUTES_MIN_ZOOM], only while routes are shown). Details load on tap only.
 */
@OptIn(FlowPreview::class)
class ZhavaViewModel(
    private val source: ZhavaSource,
    private val prefs: ZhavaPrefs = ZhavaPrefs.InMemory(),
    private val now: () -> Long = System::currentTimeMillis,
    viewportDebounceMs: Long = 1_200,
) : ViewModel() {
    private val _state = MutableStateFlow(ZhavaUiState(enabled = prefs.enabled, showIntro = prefs.enabled && !prefs.introSeen))
    val state: StateFlow<ZhavaUiState> = _state.asStateFlow()

    private val _camera = MutableSharedFlow<CameraRequest>(extraBufferCapacity = 8)
    val camera: SharedFlow<CameraRequest> = _camera.asSharedFlow()

    private val viewport = MutableStateFlow<MapViewport?>(null)
    private var detailJob: Job? = null
    private var searchJob: Job? = null
    private var refreshJob: Job? = null

    private var started = false

    init {
        if (prefs.enabled) start()
        viewModelScope.launch {
            viewport.filterNotNull().debounce(viewportDebounceMs).collectLatest { loadRoutes(it, force = false) }
        }
    }

    /** First use of the layer: cached copy first (instant, offline), then a polite refresh if stale. */
    private fun start() {
        if (started) return
        started = true
        viewModelScope.launch {
            source.cachedPoints()?.let { applyPoints(it, error = null) }
            refresh(force = false)
        }
    }

    /** Layer switch in the Map tab. Off clears the selection and panels; data stays cached. */
    fun setEnabled(on: Boolean) {
        prefs.enabled = on
        _state.update {
            if (on) it.copy(enabled = true, showIntro = !prefs.introSeen)
            else it.copy(enabled = false, selection = null, panel = Panel.NONE, search = SearchState(), nearAnchor = null, routeBounds = null)
        }
        if (on) {
            start()
            viewport.value?.let { v -> viewModelScope.launch { loadRoutes(v, force = false) } }
        }
    }

    fun dismissEmpty() = _state.update { it.copy(emptyDismissed = true) }

    fun dismissIntro() {
        prefs.introSeen = true
        _state.update { it.copy(showIntro = false) }
    }

    /** Opens "near" a given place (from a find or a session): layer on, near-me sheet anchored there. */
    fun showNearAt(at: LatLon) {
        if (!_state.value.enabled) setEnabled(true)
        // The host map flies there itself (it knows when its camera is ready).
        _state.update { it.copy(nearAnchor = at, panel = Panel.NEAR_ME, selection = null, search = it.search.copy(active = false)) }
        recomputeNearMe()
    }

    // ---- bulk data -----------------------------------------------------------------------------

    fun refresh(force: Boolean = true) {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _state.update { it.copy(status = it.status.copy(loading = true), emptyDismissed = false) }
            when (val r = source.points(force)) {
                is LoadResult.Ok -> applyPoints(r.value, r.value.error)
                is LoadResult.Failed -> _state.update {
                    it.copy(status = it.status.copy(loading = false, error = r.error, empty = it.allPoints.isEmpty()))
                }
            }
            when (val s = source.stations(force)) {
                is LoadResult.Ok -> _state.update { it.copy(stations = s.value.data) }
                is LoadResult.Failed -> Unit
            }
            _state.update { it.copy(status = it.status.copy(loading = false)) }
            recomputeNearMe()
            if (force) viewport.value?.let { loadRoutes(it, force = true) }
        }
    }

    private fun applyPoints(l: Loaded<List<ZhavaPoint>>, error: app.fieldtick.zhava.data.LoadError?) {
        _state.update {
            val f = it.filter
            it.copy(
                allPoints = l.data,
                points = filterPoints(l.data, f),
                capabilities = FilterCapabilities.of(l.data),
                status = it.status.copy(fetchedAtMs = l.fetchedAtMs, fromCache = l.fromCache, error = error, empty = false),
            )
        }
    }

    private fun filterPoints(all: List<ZhavaPoint>, f: ZhavaFilter): List<ZhavaPoint> {
        val t = now()
        return all.filter { ZhavaFilters.matches(it, f, t) }
    }

    fun setFilter(f: ZhavaFilter) {
        val before = _state.value.filter
        _state.update { it.copy(filter = f, points = filterPoints(it.allPoints, f)) }
        recomputeNearMe()
        if (f.showRoutes && !before.showRoutes) viewport.value?.let { v -> viewModelScope.launch { loadRoutes(v, force = false) } }
    }

    fun resetFilters() = setFilter(ZhavaFilter(heatmap = _state.value.filter.heatmap))

    // ---- camera / routes in view -----------------------------------------------------------------

    fun onViewport(v: MapViewport) {
        viewport.value = v
        // Without GPS, "near me" measures from the map centre: keep it in step with panning.
        val s = _state.value
        if (s.panel == Panel.NEAR_ME && s.position == null && s.nearAnchor == null) recomputeNearMe()
    }

    private suspend fun loadRoutes(v: MapViewport, force: Boolean) {
        if (!_state.value.enabled || !_state.value.filter.showRoutes) return
        if (v.zoom < ROUTES_MIN_ZOOM) {
            _state.update { it.copy(routes = it.routes.copy(needZoom = true, loading = false, items = emptyList(), error = null)) }
            return
        }
        _state.update { it.copy(routes = it.routes.copy(loading = true, needZoom = false)) }
        when (val r = source.routesIn(v.bounds, v.zoom, force)) {
            is LoadResult.Ok -> _state.update { it.copy(routes = RoutesInView(loading = false, items = r.value.data, needZoom = false, error = r.value.error)) }
            is LoadResult.Failed -> _state.update { it.copy(routes = it.routes.copy(loading = false, error = r.error)) }
        }
    }

    // ---- selection ---------------------------------------------------------------------------------

    fun selectPoint(id: Long, fly: Boolean = false) {
        val p = _state.value.allPoints.firstOrNull { it.id == id }
        _state.update { it.copy(selection = Selection.Point(p, id, Remote.Loading), panel = Panel.NONE, search = it.search.copy(active = false)) }
        if (p != null) _camera.tryEmit(if (fly) CameraRequest.FlyTo(LatLon(p.lat, p.lon), FOCUS_ZOOM) else CameraRequest.Reveal(LatLon(p.lat, p.lon)))
        loadDetail { force ->
            val r = source.pointDetail(id, force)
            _state.update { s ->
                val sel = s.selection as? Selection.Point ?: return@update s
                if (sel.id != id) return@update s
                s.copy(selection = sel.copy(detail = r.toRemote()))
            }
        }
    }

    fun selectStation(id: Long, fly: Boolean = false) {
        val st = _state.value.stations.firstOrNull { it.id == id }
        _state.update { it.copy(selection = Selection.Station(st, id, Remote.Loading), panel = Panel.NONE, search = it.search.copy(active = false)) }
        if (st != null) _camera.tryEmit(if (fly) CameraRequest.FlyTo(LatLon(st.lat, st.lon), FOCUS_ZOOM) else CameraRequest.Reveal(LatLon(st.lat, st.lon)))
        loadDetail { force ->
            val r = source.stationHistory(id, force)
            _state.update { s ->
                val sel = s.selection as? Selection.Station ?: return@update s
                if (sel.id != id) return@update s
                s.copy(selection = sel.copy(history = r.toRemote()))
            }
        }
    }

    fun selectRoute(id: Long, summary: ZhavaRouteSummary? = null) {
        val sum = summary ?: _state.value.routes.items.firstOrNull { it.id == id }
        _state.update { it.copy(selection = Selection.Route(sum, id, Remote.Loading), panel = Panel.NONE, routeBounds = null, search = it.search.copy(active = false)) }
        loadDetail { force ->
            val r = source.routeDetail(id, force)
            val bounds = (r as? LoadResult.Ok)?.value?.data?.samples?.let { s -> GeoBounds.of(s.map { LatLon(it.lat, it.lon) }) }
            _state.update { s ->
                val sel = s.selection as? Selection.Route ?: return@update s
                if (sel.id != id) return@update s
                s.copy(selection = sel.copy(detail = r.toRemote()), routeBounds = bounds)
            }
            if (bounds != null) _camera.tryEmit(CameraRequest.Fit(bounds))
        }
    }

    fun selectSpectrum(id: Long, hit: ZhavaSearchHit? = null) {
        _state.update { it.copy(selection = Selection.Spectrum(hit, id, Remote.Loading), panel = Panel.NONE, search = it.search.copy(active = false)) }
        if (hit?.lat != null && hit.lon != null) _camera.tryEmit(CameraRequest.FlyTo(LatLon(hit.lat, hit.lon), FOCUS_ZOOM))
        loadDetail { force ->
            val r = source.spectrum(id, force)
            _state.update { s ->
                val sel = s.selection as? Selection.Spectrum ?: return@update s
                if (sel.id != id) return@update s
                s.copy(selection = sel.copy(detail = r.toRemote()))
            }
            val sp = (r as? LoadResult.Ok)?.value?.data
            if (hit?.lat == null && sp?.lat != null && sp.lon != null) _camera.tryEmit(CameraRequest.FlyTo(LatLon(sp.lat, sp.lon), FOCUS_ZOOM))
        }
    }

    fun selectSearchRow(row: SearchRow) {
        when (row.kind) {
            ZhavaKind.POINT -> selectPoint(row.id, fly = true)
            ZhavaKind.STATION -> selectStation(row.id, fly = true)
            ZhavaKind.ROUTE -> selectRoute(row.id, ZhavaRouteSummary(row.id, row.title, null, null, null, null, null, null))
            ZhavaKind.SPECTRUM -> selectSpectrum(row.id, ZhavaSearchHit(row.kind, row.id, row.title, row.lat, row.lon))
            ZhavaKind.AREA, ZhavaKind.ITEM -> {
                _state.update { it.copy(selection = Selection.Other(row.kind, row.id, row.title), search = it.search.copy(active = false)) }
                if (row.lat != null && row.lon != null) _camera.tryEmit(CameraRequest.FlyTo(LatLon(row.lat, row.lon), FOCUS_ZOOM))
            }
        }
    }

    /** Retry the detail that failed (forces a network attempt). */
    fun retryDetail() {
        forceNextDetail = true
        when (val s = _state.value.selection) {
            is Selection.Point -> selectPoint(s.id)
            is Selection.Station -> selectStation(s.id)
            is Selection.Route -> selectRoute(s.id, s.summary)
            is Selection.Spectrum -> selectSpectrum(s.id, s.hit)
            else -> Unit
        }
    }

    fun clearSelection() {
        detailJob?.cancel()
        _state.update { it.copy(selection = null, routeBounds = null) }
    }

    private var forceNextDetail = false

    private fun loadDetail(block: suspend (force: Boolean) -> Unit) {
        detailJob?.cancel()
        val force = forceNextDetail
        forceNextDetail = false
        detailJob = viewModelScope.launch { block(force) }
    }

    // ---- panels / near me ------------------------------------------------------------------------

    fun showPanel(p: Panel) {
        _state.update {
            val next = if (it.panel == p) Panel.NONE else p
            it.copy(panel = next, search = it.search.copy(active = false), nearAnchor = if (next == Panel.NEAR_ME) it.nearAnchor else null, selection = if (next != Panel.NONE) null else it.selection)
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
        val items = NearMe.nearest(from, s.points, if (s.filter.showStations) s.stations else emptyList())
        _state.update { it.copy(nearMe = NearMeState.Ready(from, anchor == null && pos != null, items, anchored = anchor != null)) }
    }

    // ---- search ----------------------------------------------------------------------------------

    fun openSearch() = _state.update { it.copy(search = it.search.copy(active = true), panel = Panel.NONE) }

    fun closeSearch() {
        searchJob?.cancel()
        _state.update { it.copy(search = SearchState()) }
    }

    /** Local, instant suggestions from the cached lists (no request per keystroke). */
    fun onSearchQuery(q: String) {
        val s = _state.value
        val norm = fold(q)
        val rows = if (norm.length < 2) emptyList() else buildList<SearchRow> {
            val idQuery = q.trim().removePrefix("#").toLongOrNull()
            for (p in s.allPoints) {
                if (size >= 8) break
                val byId = p.id == idQuery
                val t = p.title
                if (byId || (t != null && fold(t).contains(norm))) add(SearchRow(ZhavaKind.POINT, p.id, t ?: "#${p.id}", p.lat, p.lon, p.reading.microSvH))
            }
            for (st in s.stations) {
                if (size >= 12) break
                if (fold(st.name).contains(norm)) add(SearchRow(ZhavaKind.STATION, st.id, st.name, st.lat, st.lon, st.latest?.microSvH))
            }
        }
        _state.update { it.copy(search = it.search.copy(query = q, active = true, local = rows, remote = null)) }
    }

    /** Server search (places, routes, spectra, stations…), only on explicit submit. */
    fun submitSearch() {
        val q = _state.value.search.query.trim()
        if (q.length < 2) return
        searchJob?.cancel()
        _state.update { it.copy(search = it.search.copy(remote = Remote.Loading)) }
        searchJob = viewModelScope.launch {
            val r = source.search(q)
            _state.update { s -> if (s.search.query.trim() != q) s else s.copy(search = s.search.copy(remote = r.toRemote())) }
        }
    }

    companion object {
        const val ROUTES_MIN_ZOOM = 10.0
        const val FOCUS_ZOOM = 15.5

        /** Case- and diacritics-insensitive ("Příbram" ~ "pribram"). */
        fun fold(s: String): String =
            Normalizer.normalize(s.trim().lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

        fun searchRows(hits: List<ZhavaSearchHit>, points: List<ZhavaPoint>): List<SearchRow> = hits.map { h ->
            SearchRow(h.kind, h.id, h.title, h.lat, h.lon, if (h.kind == ZhavaKind.POINT) points.firstOrNull { it.id == h.id }?.reading?.microSvH else null)
        }
    }
}

private fun <T> LoadResult<T>.toRemote(): Remote<T> = when (this) {
    is LoadResult.Ok -> Remote.Ready(value)
    is LoadResult.Failed -> Remote.Failed(error)
}
