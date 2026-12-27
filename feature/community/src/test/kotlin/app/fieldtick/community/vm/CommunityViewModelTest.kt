package app.fieldtick.community.vm

import app.fieldtick.map.GeoBounds
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapPosition
import app.fieldtick.map.MapViewport
import app.fieldtick.community.data.LoadError
import app.fieldtick.community.data.LoadResult
import app.fieldtick.community.data.Loaded
import app.fieldtick.community.data.Reading
import app.fieldtick.community.data.CommunityFilter
import app.fieldtick.community.data.RecordKind
import app.fieldtick.community.data.CommunityPoint
import app.fieldtick.community.data.CommunityPointDetail
import app.fieldtick.community.data.CommunityRouteDetail
import app.fieldtick.community.data.CommunityRoute
import app.fieldtick.community.data.RouteSample
import app.fieldtick.community.data.CommunitySearchHit
import app.fieldtick.community.data.CommunitySource
import app.fieldtick.community.data.CommunitySpectrum
import app.fieldtick.community.data.CommunityStation
import app.fieldtick.community.data.CommunityStationHistory
import app.fieldtick.community.ui.NearMeState
import app.fieldtick.community.ui.Panel
import app.fieldtick.community.ui.Remote
import app.fieldtick.community.ui.CameraRequest
import app.fieldtick.community.ui.RouteScrubHit
import app.fieldtick.community.ui.SearchRow
import app.fieldtick.community.ui.Selection
import app.fieldtick.community.ui.CommunityViewModel
import app.fieldtick.community.ui.CommunityPrefs
import app.fieldtick.community.ui.CommunityUiState
import app.fieldtick.community.data.AreaQuery
import app.fieldtick.community.data.Capability
import app.fieldtick.community.data.Coverage
import app.fieldtick.community.data.Licence
import app.fieldtick.community.data.MarkerShape
import app.fieldtick.community.data.SourceInfo
import app.fieldtick.community.data.SourceTexts
import app.fieldtick.map.Attribution
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CommunityViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val now = 1_766_000_000_000L

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    // ---- fake source --------------------------------------------------------------------------

    /** A bulk source with every capability (shaped like Žhavá místa). */
    private class FakeSource(val now: Long) : CommunitySource {
        override val info = BULK_INFO

        var pointsResult: LoadResult<List<CommunityPoint>> = LoadResult.Ok(Loaded(POINTS, now, fromCache = false, stale = false))
        var stationsResult: LoadResult<List<CommunityStation>> = LoadResult.Ok(Loaded(STATIONS, now, fromCache = false, stale = false))
        var routesResult: LoadResult<List<CommunityRoute>> = LoadResult.Ok(Loaded(ROUTES, now, fromCache = false, stale = false))
        var cached: Loaded<List<CommunityPoint>>? = null
        var detailFailuresLeft = 0

        val pointsCalls = ArrayList<Boolean>()
        val stationsCalls = ArrayList<Boolean>()
        val routesCalls = ArrayList<Triple<GeoBounds, Double, Boolean>>()
        val detailCalls = ArrayList<Pair<Long, Boolean>>()
        val searchCalls = ArrayList<String>()

        private fun <T> ok(v: T) = LoadResult.Ok(Loaded(v, now, fromCache = false, stale = false))

        override suspend fun points(area: AreaQuery?, force: Boolean) = pointsResult.also { pointsCalls += force }
        override suspend fun stations(force: Boolean) = stationsResult.also { stationsCalls += force }
        override suspend fun routesIn(bounds: GeoBounds, viewZoom: Double, force: Boolean) =
            routesResult.also { routesCalls += Triple(bounds, viewZoom, force) }

        override suspend fun pointDetail(id: Long, force: Boolean): LoadResult<CommunityPointDetail> {
            detailCalls += id to force
            if (detailFailuresLeft > 0) {
                detailFailuresLeft--
                return LoadResult.Failed(LoadError.OFFLINE)
            }
            return ok(detail(id))
        }

        override suspend fun routeDetail(id: Long, force: Boolean): LoadResult<CommunityRouteDetail> {
            detailCalls += id to force
            return ok(
                CommunityRouteDetail(
                    id, "R$id", null, null, null, null, null, null, null, null, null, null,
                    listOf(RouteSample(50.0, 14.0, 0.2, null), RouteSample(50.001, 14.001, 0.3, null)),
                ),
            )
        }

        override suspend fun stationHistory(id: Long, force: Boolean): LoadResult<CommunityStationHistory> {
            detailCalls += id to force
            return ok(CommunityStationHistory(id, emptyList()))
        }

        override suspend fun spectrum(id: Long, force: Boolean): LoadResult<CommunitySpectrum> {
            detailCalls += id to force
            return LoadResult.Failed(LoadError.NOT_FOUND)
        }

        override suspend fun search(query: String): LoadResult<List<CommunitySearchHit>> {
            searchCalls += query
            return ok(listOf(CommunitySearchHit(RecordKind.ROUTE, 555, "Procházka", null, null)))
        }

        override suspend fun cachedPoints() = cached
    }

    private companion object {
        const val ID = "bulk"
        val BULK_INFO = SourceInfo(
            id = ID, displayName = "Bulk", badge = "B", domain = "example.org", homepage = "https://example.org",
            attribution = Attribution("© Example", "https://example.org"), licence = Licence("CC0", "https://example.org"),
            capabilities = Capability.entries.toSet(), coverage = Coverage.Bulk, pointShape = MarkerShape.DIAMOND,
            layerPrefix = "b", texts = SourceTexts(description = 0, credit = 0, legendPoint = 0),
        )

        /** The test source's layer. */
        val CommunityUiState.l get() = layer(ID)!!

        fun point(id: Long, title: String?, v: Double?, lat: Double, lon: Double, photo: Boolean = false) = CommunityPoint(
            id, lat, lon, if (v == null) Reading(10.0, "cps", null) else Reading(v, "µSv/h", v), title,
            if (photo) "https://www.zhavamista.cz/data/documents/$id.jpg" else null, null, null, null, false, false,
        )

        val POINTS = listOf(
            point(101, "Odval Příbram", 0.85, 49.69, 14.01, photo = true),
            point(102, "Halda u lesa", 0.15, 50.10, 14.40),
            point(103, "Lom", 3.2, 50.20, 14.50),
            point(104, null, 0.5, 50.00, 14.00),
            point(105, "Počítadlo", null, 50.30, 14.60),
        )
        val STATIONS = listOf(
            CommunityStation(11, "CZ-1", "Stanice Příbram", 49.70, 14.00, "x", null, null, "station_keeper", Reading(0.11, "µSv/h", 0.11), null),
        )
        val ROUTES = listOf(CommunityRoute(555, "Procházka", 0.1, 2.4, 6, null, null, "geiger_fan"))

        fun detail(id: Long) = CommunityPointDetail(
            id, "D$id", null, null, null, null, null, null, null, null, null, null, null, emptyList(), emptyList(), false, false,
        )

        fun viewport(zoom: Double, lat: Double = 50.0, lon: Double = 14.0) = MapViewport(
            bounds = GeoBounds(lat - 0.05, lon - 0.08, lat + 0.05, lon + 0.08),
            zoom = zoom,
            center = LatLon(lat, lon),
            bearingDeg = 0.0,
        )
    }

    private lateinit var source: FakeSource

    private fun TestScope.vm(configure: FakeSource.() -> Unit = {}): CommunityViewModel {
        source = FakeSource(now).apply(configure)
        val vm = CommunityViewModel(listOf(source), CommunityPrefs.InMemory(enabled = setOf(ID)), now = { now }, viewportDebounceMs = 1_200)
        runCurrent()
        return vm
    }

    // ---- bulk loading -------------------------------------------------------------------------

    @Test
    fun `init loads points and stations`() = runTest(dispatcher) {
        val vm = vm()
        val s = vm.state.value
        assertThat(s.l.allPoints).isEqualTo(POINTS)
        assertThat(s.l.points).isEqualTo(POINTS)
        assertThat(s.l.stations).isEqualTo(STATIONS)
        assertThat(s.l.status.loading).isFalse()
        assertThat(s.l.status.error).isNull()
        assertThat(s.l.status.fetchedAtMs).isEqualTo(now)
        assertThat(s.l.capabilities.hasPhotos).isTrue()
        assertThat(source.pointsCalls).containsExactly(false)
        assertThat(source.stationsCalls).containsExactly(false)
    }

    @Test
    fun `cached points shown while the refresh fails`() = runTest(dispatcher) {
        val vm = vm {
            cached = Loaded(POINTS.take(2), now - 3_600_000, fromCache = true, stale = false)
            pointsResult = LoadResult.Failed(LoadError.OFFLINE)
        }
        val s = vm.state.value
        assertThat(s.l.allPoints).hasSize(2)
        assertThat(s.l.status.error).isEqualTo(LoadError.OFFLINE)
        assertThat(s.l.status.empty).isFalse()
        assertThat(s.l.status.loading).isFalse()
    }

    @Test
    fun `nothing at all is an empty failed state`() = runTest(dispatcher) {
        val vm = vm { pointsResult = LoadResult.Failed(LoadError.OFFLINE) }
        val s = vm.state.value
        assertThat(s.l.allPoints).isEmpty()
        assertThat(s.l.status.empty).isTrue()
        assertThat(s.l.status.error).isEqualTo(LoadError.OFFLINE)
        assertThat(s.l.status.loading).isFalse()
    }

    @Test
    fun `stale cached data keeps its error flag`() = runTest(dispatcher) {
        val vm = vm { pointsResult = LoadResult.Ok(Loaded(POINTS, now - 90_000_000, fromCache = true, stale = true, error = LoadError.PARSE)) }
        assertThat(vm.state.value.l.status.error).isEqualTo(LoadError.PARSE)
        assertThat(vm.state.value.l.status.fromCache).isTrue()
    }

    @Test
    fun `retry refresh forces points, stations and routes in view`() = runTest(dispatcher) {
        val vm = vm { pointsResult = LoadResult.Failed(LoadError.OFFLINE) }
        vm.onViewport(viewport(12.0))
        advanceTimeBy(1_201); runCurrent()
        assertThat(source.routesCalls.map { it.third }).containsExactly(false)

        source.pointsResult = LoadResult.Ok(Loaded(POINTS, now, fromCache = false, stale = false))
        vm.refresh()
        runCurrent()
        assertThat(source.pointsCalls).containsExactly(false, true).inOrder()
        assertThat(source.stationsCalls).containsExactly(false, true).inOrder()
        assertThat(source.routesCalls.map { it.third }).containsExactly(false, true).inOrder()
        assertThat(vm.state.value.l.status.error).isNull()
        assertThat(vm.state.value.l.allPoints).isEqualTo(POINTS)
    }

    // ---- routes in view -----------------------------------------------------------------------

    @Test
    fun `viewport changes are debounced into one routes request`() = runTest(dispatcher) {
        val vm = vm()
        vm.onViewport(viewport(12.0, lat = 50.0))
        advanceTimeBy(600); runCurrent()
        vm.onViewport(viewport(12.5, lat = 50.01))
        advanceTimeBy(1_000); runCurrent()
        assertThat(source.routesCalls).isEmpty()
        advanceTimeBy(201); runCurrent()
        assertThat(source.routesCalls).hasSize(1)
        assertThat(source.routesCalls[0].second).isEqualTo(12.5)
        assertThat(source.routesCalls[0].first).isEqualTo(viewport(12.5, lat = 50.01).bounds)
        val r = vm.state.value.l.routes
        assertThat(r.items).isEqualTo(ROUTES)
        assertThat(r.loading).isFalse()
        assertThat(r.needZoom).isFalse()
    }

    @Test
    fun `routes are not requested below zoom 10`() = runTest(dispatcher) {
        val vm = vm()
        vm.onViewport(viewport(9.9))
        advanceTimeBy(1_201); runCurrent()
        assertThat(source.routesCalls).isEmpty()
        assertThat(vm.state.value.l.routes.needZoom).isTrue()
        assertThat(vm.state.value.l.routes.items).isEmpty()

        vm.onViewport(viewport(CommunityViewModel.ROUTES_MIN_ZOOM))
        advanceTimeBy(1_201); runCurrent()
        assertThat(source.routesCalls).hasSize(1)
    }

    @Test
    fun `hidden routes are not requested, showing them loads immediately`() = runTest(dispatcher) {
        val vm = vm()
        vm.setFilter(ID, CommunityFilter(showRoutes = false))
        vm.onViewport(viewport(12.0))
        advanceTimeBy(1_201); runCurrent()
        assertThat(source.routesCalls).isEmpty()

        vm.setFilter(ID, CommunityFilter(showRoutes = true))
        runCurrent()
        assertThat(source.routesCalls).hasSize(1)
    }

    @Test
    fun `routes failure keeps the error`() = runTest(dispatcher) {
        val vm = vm { routesResult = LoadResult.Failed(LoadError.THROTTLED) }
        vm.onViewport(viewport(12.0))
        advanceTimeBy(1_201); runCurrent()
        assertThat(vm.state.value.l.routes.error).isEqualTo(LoadError.THROTTLED)
        assertThat(vm.state.value.l.routes.loading).isFalse()
    }

    @Test
    fun `visible routes load geometry without opening a detail sheet`() = runTest(dispatcher) {
        val vm = vm()
        vm.onViewport(viewport(12.0))
        advanceTimeBy(1_201); runCurrent()

        val routes = vm.state.value.l.routes
        assertThat(routes.items).isEqualTo(ROUTES)
        assertThat(vm.state.value.selection).isNull()
        val detail = (routes.routeDetails[555L] as Remote.Ready).value.data
        assertThat(detail.samples).hasSize(2)

        // A later pan reuses the geometry instead of requesting the same route again.
        vm.onViewport(viewport(12.5, lat = 50.01))
        advanceTimeBy(1_201); runCurrent()
        assertThat(source.detailCalls.count { it.first == 555L }).isEqualTo(1)
    }

    // ---- filters ------------------------------------------------------------------------------

    @Test
    fun `filters recompute the drawn points`() = runTest(dispatcher) {
        val vm = vm()
        vm.setFilter(ID, CommunityFilter(minMicroSvH = 0.5))
        assertThat(vm.state.value.l.points.map { it.id }).containsExactly(101L, 103L, 104L)
        assertThat(vm.state.value.l.allPoints).isEqualTo(POINTS)

        vm.setFilter(ID, CommunityFilter(onlyPhotos = true))
        assertThat(vm.state.value.l.points.map { it.id }).containsExactly(101L)

        vm.setFilter(ID, CommunityFilter(showPoints = false, heatmap = true))
        assertThat(vm.state.value.l.points).isEmpty()

        vm.resetFilters(ID)
        assertThat(vm.state.value.l.filter).isEqualTo(CommunityFilter(heatmap = true))
        assertThat(vm.state.value.l.points).isEqualTo(POINTS)
    }

    // ---- selection ----------------------------------------------------------------------------

    @Test
    fun `selectPoint shows the list item then loads the detail`() = runTest(dispatcher) {
        val vm = vm()
        vm.selectPoint(ID, 102)
        val loading = vm.state.value.selection as Selection.Point
        assertThat(loading.id).isEqualTo(102)
        assertThat(loading.point).isEqualTo(POINTS[1])
        assertThat(loading.detail).isEqualTo(Remote.Loading)

        runCurrent()
        val ready = vm.state.value.selection as Selection.Point
        assertThat((ready.detail as Remote.Ready).value.data).isEqualTo(detail(102))
        assertThat(source.detailCalls).containsExactly(102L to false)
    }

    @Test
    fun `a newer selection wins over a slower older one`() = runTest(dispatcher) {
        val vm = vm()
        vm.selectPoint(ID, 101)
        vm.selectPoint(ID, 103)
        runCurrent()
        val sel = vm.state.value.selection as Selection.Point
        assertThat(sel.id).isEqualTo(103)
        assertThat((sel.detail as Remote.Ready).value.data.id).isEqualTo(103)
    }

    @Test
    fun `failed detail can be retried with force`() = runTest(dispatcher) {
        val vm = vm { detailFailuresLeft = 1 }
        vm.selectPoint(ID, 101)
        runCurrent()
        assertThat((vm.state.value.selection as Selection.Point).detail).isEqualTo(Remote.Failed(LoadError.OFFLINE))

        vm.retryDetail()
        runCurrent()
        assertThat((vm.state.value.selection as Selection.Point).detail).isInstanceOf(Remote.Ready::class.java)
        assertThat(source.detailCalls).containsExactly(101L to false, 101L to true).inOrder()

        // The force flag is one-shot.
        vm.selectPoint(ID, 102)
        runCurrent()
        assertThat(source.detailCalls.last()).isEqualTo(102L to false)
    }

    @Test
    fun `station and spectrum selection`() = runTest(dispatcher) {
        val vm = vm()
        vm.selectStation(ID, 11)
        runCurrent()
        val st = vm.state.value.selection as Selection.Station
        assertThat(st.station).isEqualTo(STATIONS[0])
        assertThat(st.history).isInstanceOf(Remote.Ready::class.java)

        vm.selectSpectrum(ID, 77)
        runCurrent()
        assertThat((vm.state.value.selection as Selection.Spectrum).detail).isEqualTo(Remote.Failed(LoadError.NOT_FOUND))

        vm.clearSelection()
        assertThat(vm.state.value.selection).isNull()
    }

    // ---- route chart scrub -------------------------------------------------------------------------

    @Test
    fun `route scrub marks the sample and reveals it on the map`() = runTest(dispatcher) {
        val vm = vm()
        vm.selectRoute(ID, 555)
        runCurrent()
        val cameras = ArrayList<CameraRequest>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { vm.camera.toList(cameras) }

        vm.setRouteScrub(RouteScrubHit(1, RouteSample(50.001, 14.001, 0.3, null)))
        val scrub = vm.state.value.routeScrub!!
        assertThat(scrub.sourceId).isEqualTo(ID)
        assertThat(scrub.routeId).isEqualTo(555L)
        assertThat(scrub.index).isEqualTo(1)
        assertThat(scrub.at).isEqualTo(LatLon(50.001, 14.001))
        assertThat(cameras).containsExactly(CameraRequest.Reveal(LatLon(50.001, 14.001)))

        // The same sample again changes nothing; a different sample updates and reveals again.
        vm.setRouteScrub(RouteScrubHit(1, RouteSample(50.001, 14.001, 0.3, null)))
        assertThat(cameras).hasSize(1)
        vm.setRouteScrub(RouteScrubHit(0, RouteSample(50.0, 14.0, 0.2, null)))
        assertThat(vm.state.value.routeScrub!!.at).isEqualTo(LatLon(50.0, 14.0))
        assertThat(cameras).hasSize(2)

        // Closing the sheet clears the marker.
        vm.clearSelection()
        assertThat(vm.state.value.routeScrub).isNull()
        job.cancel()
    }

    @Test
    fun `route scrub needs an open route and dies with the selection`() = runTest(dispatcher) {
        val vm = vm()
        // No selection at all: ignored.
        vm.setRouteScrub(RouteScrubHit(0, RouteSample(50.0, 14.0, 0.2, null)))
        assertThat(vm.state.value.routeScrub).isNull()

        vm.selectRoute(ID, 555)
        runCurrent()
        vm.setRouteScrub(RouteScrubHit(0, RouteSample(50.0, 14.0, 0.2, null)))
        assertThat(vm.state.value.routeScrub).isNotNull()
        // Selecting something else clears a stale route scrub.
        vm.selectPoint(ID, 101)
        runCurrent()
        assertThat(vm.state.value.routeScrub).isNull()
        // A null hit clears it too.
        vm.selectRoute(ID, 555)
        runCurrent()
        vm.setRouteScrub(RouteScrubHit(1, RouteSample(50.001, 14.001, 0.3, null)))
        vm.setRouteScrub(null)
        assertThat(vm.state.value.routeScrub).isNull()
    }

    // ---- search -------------------------------------------------------------------------------

    @Test
    fun `local search folds case and diacritics`() = runTest(dispatcher) {
        val vm = vm()
        vm.onSearchQuery("pribram")
        val rows = vm.state.value.search.local
        assertThat(rows.map { it.kind to it.id }).containsExactly(RecordKind.POINT to 101L, RecordKind.STATION to 11L).inOrder()
        assertThat(rows[0].microSvH).isEqualTo(0.85)
        assertThat(vm.state.value.search.active).isTrue()
        assertThat(source.searchCalls).isEmpty() // no request per keystroke

        vm.onSearchQuery("HALDA")
        assertThat(vm.state.value.search.local.map { it.id }).containsExactly(102L)
        vm.onSearchQuery("p")
        assertThat(vm.state.value.search.local).isEmpty()
        assertThat(CommunityViewModel.fold("  Žhavá Místa ")).isEqualTo("zhava mista")
    }

    @Test
    fun `local search by id`() = runTest(dispatcher) {
        val vm = vm()
        vm.onSearchQuery("#103")
        assertThat(vm.state.value.search.local.map { it.id }).containsExactly(103L)
    }

    @Test
    fun `local search by id finds untitled points`() = runTest(dispatcher) {
        val vm = vm()
        vm.onSearchQuery("#104")
        assertThat(vm.state.value.search.local.map { it.id }).containsExactly(104L)
    }

    @Test
    fun `server search only on submit`() = runTest(dispatcher) {
        val vm = vm()
        vm.onSearchQuery("  Procházka ")
        vm.submitSearch()
        assertThat(vm.state.value.search.remote).isEqualTo(Remote.Loading)
        runCurrent()
        assertThat(source.searchCalls).containsExactly("Procházka")
        val remote = vm.state.value.search.remote as Remote.Ready
        assertThat(remote.value.data.single().id).isEqualTo(555)

        vm.onSearchQuery("x")
        vm.submitSearch() // too short: ignored
        runCurrent()
        assertThat(source.searchCalls).hasSize(1)
    }

    @Test
    fun `selecting a search row closes search`() = runTest(dispatcher) {
        val vm = vm()
        vm.onSearchQuery("pribram")
        vm.selectSearchRow(SearchRow(RecordKind.POINT, 101, "Odval Příbram", 49.69, 14.01, 0.85, ID))
        runCurrent()
        assertThat(vm.state.value.search.active).isFalse()
        assertThat(vm.state.value.selection!!.id).isEqualTo(101)
    }

    @Test
    fun `searchRows enriches point hits with values`() {
        val rows = CommunityViewModel.searchRows(
            listOf(CommunitySearchHit(RecordKind.POINT, 103, "Lom", 50.2, 14.5), CommunitySearchHit(RecordKind.ROUTE, 555, "R", null, null)),
            POINTS,
        )
        assertThat(rows.map { it.microSvH }).containsExactly(3.2, null).inOrder()
    }

    // ---- near me ------------------------------------------------------------------------------

    @Test
    fun `near me waits for a location`() = runTest(dispatcher) {
        val vm = vm()
        vm.showPanel(Panel.NEAR_ME)
        assertThat(vm.state.value.nearMe).isEqualTo(NearMeState.Locating)
    }

    @Test
    fun `near me uses the position`() = runTest(dispatcher) {
        val vm = vm()
        vm.showPanel(Panel.NEAR_ME)
        vm.setPosition(MapPosition(50.0, 14.0, 5f))
        val ready = vm.state.value.nearMe as NearMeState.Ready
        assertThat(ready.fromPosition).isTrue()
        assertThat(ready.from).isEqualTo(LatLon(50.0, 14.0))
        assertThat(ready.items.first().id).isEqualTo(104L) // the point exactly at the position
        assertThat(ready.items.map { it.distanceM }).isInOrder()
    }

    @Test
    fun `near me falls back to the viewport centre without a position`() = runTest(dispatcher) {
        val vm = vm()
        vm.onViewport(viewport(12.0, lat = 49.7, lon = 14.0))
        runCurrent()
        vm.showPanel(Panel.NEAR_ME)
        val ready = vm.state.value.nearMe as NearMeState.Ready
        assertThat(ready.fromPosition).isFalse()
        assertThat(ready.from).isEqualTo(LatLon(49.7, 14.0))
        assertThat(ready.items.first().kind).isEqualTo(RecordKind.STATION) // station 11 is at the centre

        // A fix arrives: measured from the position from now on.
        vm.setPosition(MapPosition(50.1, 14.4, 5f))
        val fromFix = vm.state.value.nearMe as NearMeState.Ready
        assertThat(fromFix.fromPosition).isTrue()
        assertThat(fromFix.items.first().id).isEqualTo(102L)
    }

    @Test
    fun `near me honours filters`() = runTest(dispatcher) {
        val vm = vm()
        vm.setPosition(MapPosition(50.0, 14.0, 5f))
        vm.showPanel(Panel.NEAR_ME)
        vm.setFilter(ID, CommunityFilter(showStations = false, minMicroSvH = 1.0))
        val ready = vm.state.value.nearMe as NearMeState.Ready
        assertThat(ready.items.map { it.id }).containsExactly(103L)
    }

    @Test
    fun `small position jitter does not recompute near me`() = runTest(dispatcher) {
        val vm = vm()
        vm.showPanel(Panel.NEAR_ME)
        vm.setPosition(MapPosition(50.0, 14.0, 5f))
        val first = vm.state.value.nearMe
        vm.setPosition(MapPosition(50.0001, 14.0, 5f)) // ~11 m
        assertThat(vm.state.value.nearMe).isSameInstanceAs(first)
    }

    @Test
    fun `near me panel opened before the first viewport updates when it arrives`() = runTest(dispatcher) {
        val vm = vm()
        vm.showPanel(Panel.NEAR_ME)
        vm.onViewport(viewport(12.0, lat = 49.7, lon = 14.0))
        runCurrent()
        assertThat(vm.state.value.nearMe).isInstanceOf(NearMeState.Ready::class.java)
    }
}
