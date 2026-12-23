package app.fieldtick.community.vm

import app.fieldtick.community.data.AreaQuery
import app.fieldtick.community.data.Capability
import app.fieldtick.community.data.CommunityPoint
import app.fieldtick.community.data.CommunitySearchHit
import app.fieldtick.community.data.CommunitySource
import app.fieldtick.community.data.Coverage
import app.fieldtick.community.data.Licence
import app.fieldtick.community.data.LoadResult
import app.fieldtick.community.data.Loaded
import app.fieldtick.community.data.MarkerShape
import app.fieldtick.community.data.Reading
import app.fieldtick.community.data.RecordKind
import app.fieldtick.community.data.SourceInfo
import app.fieldtick.community.data.SourceTexts
import app.fieldtick.community.ui.CommunityPrefs
import app.fieldtick.community.ui.CommunityViewModel
import app.fieldtick.community.ui.NearMeState
import app.fieldtick.community.ui.Panel
import app.fieldtick.community.ui.Remote
import app.fieldtick.community.ui.Selection
import app.fieldtick.community.ui.attributions
import app.fieldtick.map.Attribution
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapPosition
import app.fieldtick.map.MapViewport
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/** Two sources at once: a bulk one and a viewport one (shaped like Žhavá místa + Safecast). */
@OptIn(ExperimentalCoroutinesApi::class)
class MultiSourceViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val now = 1_766_000_000_000L

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun info(id: String, coverage: Coverage, caps: Set<Capability>) = SourceInfo(
        id = id, displayName = id.uppercase(), badge = id.take(2).uppercase(), domain = "$id.example", homepage = "https://$id.example",
        attribution = Attribution("© $id", "https://$id.example"), licence = Licence("CC0", "https://$id.example/l"),
        capabilities = caps, coverage = coverage, pointShape = if (coverage is Coverage.Bulk) MarkerShape.DIAMOND else MarkerShape.HEXAGON,
        layerPrefix = id.take(2), texts = SourceTexts(0, 0, 0),
    )

    private fun pt(id: Long, lat: Double, lon: Double, v: Double) = CommunityPoint(id, lat, lon, Reading(v, "µSv/h", v), "P$id", null, null, null, null, false, false)

    private inner class Bulk : CommunitySource {
        override val info = info("bulk", Coverage.Bulk, setOf(Capability.POINTS, Capability.SEARCH))
        override suspend fun points(area: AreaQuery?, force: Boolean) = LoadResult.Ok(Loaded(listOf(pt(1, 50.0, 14.0, 0.5)), now, false, false))
        override suspend fun search(query: String) = LoadResult.Ok(Loaded(listOf(CommunitySearchHit(RecordKind.POINT, 1, "P1", 50.0, 14.0)), now, false, false))
    }

    private inner class View : CommunitySource {
        val areas = ArrayList<AreaQuery>()
        override val info = info("view", Coverage.Viewport(minZoom = 11.0, maxItems = 1000, ttlMs = 1), setOf(Capability.POINTS))
        override suspend fun points(area: AreaQuery?, force: Boolean): LoadResult<List<CommunityPoint>> {
            areas += area!!
            return LoadResult.Ok(Loaded(listOf(pt(7, 50.001, 14.0, 0.2), pt(8, 50.2, 14.0, 0.9)), now, false, false))
        }
    }

    private lateinit var bulk: Bulk
    private lateinit var view: View

    private fun TestScope.vm(enabled: Set<String> = setOf("bulk", "view")): CommunityViewModel {
        bulk = Bulk(); view = View()
        val vm = CommunityViewModel(listOf(view, bulk), CommunityPrefs.InMemory(enabled), now = { now }, viewportDebounceMs = 1_000)
        runCurrent()
        return vm
    }

    private fun vp(zoom: Double, lat: Double = 50.0) = MapViewport(GeoBounds(lat - 0.02, 13.97, lat + 0.02, 14.03), zoom, LatLon(lat, 14.0), 0.0)

    @Test
    fun `viewport source waits for zoom and debounce`() = runTest(dispatcher) {
        val vm = vm()
        assertThat(view.areas).isEmpty()
        vm.onViewport(vp(9.0))
        advanceTimeBy(1_100); runCurrent()
        assertThat(view.areas).isEmpty()
        assertThat(vm.state.value.layer("view")!!.needZoom).isTrue()
        // Rapid pans collapse into one request.
        vm.onViewport(vp(13.0, 50.0)); advanceTimeBy(300)
        vm.onViewport(vp(13.0, 50.01)); advanceTimeBy(300)
        vm.onViewport(vp(13.0, 50.02)); advanceTimeBy(1_100); runCurrent()
        assertThat(view.areas).hasSize(1)
        assertThat(view.areas.single().bounds.south).isWithin(1e-9).of(50.0)
        assertThat(vm.state.value.layer("view")!!.points).hasSize(2)
        assertThat(vm.state.value.layer("view")!!.needZoom).isFalse()
    }

    @Test
    fun `near me merges sources with their ids`() = runTest(dispatcher) {
        val vm = vm()
        vm.onViewport(vp(13.0)); advanceTimeBy(1_100); runCurrent()
        vm.setPosition(MapPosition(50.0, 14.0, 5f))
        vm.showPanel(Panel.NEAR_ME)
        val items = (vm.state.value.nearMe as NearMeState.Ready).items
        assertThat(items.map { it.sourceId to it.id }).containsExactly("bulk" to 1L, "view" to 7L, "view" to 8L).inOrder()
        vm.selectNearby(items[1])
        val sel = vm.state.value.selection as Selection.Point
        assertThat(sel.sourceId).isEqualTo("view")
        assertThat(sel.point!!.id).isEqualTo(7)
    }

    @Test
    fun `one selection across sources, switching a source off clears only its own`() = runTest(dispatcher) {
        val vm = vm()
        vm.onViewport(vp(13.0)); advanceTimeBy(1_100); runCurrent()
        vm.selectPoint("view", 7)
        vm.setEnabled("bulk", false)
        assertThat(vm.state.value.selection!!.sourceId).isEqualTo("view")
        vm.selectPoint("bulk", 1)
        vm.setEnabled("view", false)
        assertThat(vm.state.value.selection).isNotNull()
        vm.setEnabled("bulk", false)
        assertThat(vm.state.value.selection).isNull()
        assertThat(vm.state.value.enabled).isFalse()
    }

    @Test
    fun `attribution lists only enabled sources`() = runTest(dispatcher) {
        val vm = vm(enabled = setOf("view"))
        assertThat(vm.state.value.attributions().map { it.text }).containsExactly("© view")
        vm.setEnabled("bulk", true)
        assertThat(vm.state.value.attributions().map { it.text }).containsExactly("© view", "© bulk")
    }

    @Test
    fun `server search asks only sources that can search`() = runTest(dispatcher) {
        val vm = vm()
        vm.onSearchQuery("P1")
        vm.submitSearch(); runCurrent()
        val rows = (vm.state.value.search.remote as Remote.Ready).value.data
        assertThat(rows.map { it.sourceId }).containsExactly("bulk")
    }

    @Test
    fun `near a place switches the preferred source on when none is`() = runTest(dispatcher) {
        val vm = vm(enabled = emptySet())
        vm.showNearAt(LatLon(50.0, 14.0), preferredSource = "bulk")
        assertThat(vm.state.value.enabledLayers.map { it.id }).containsExactly("bulk")
        assertThat(vm.state.value.panel).isEqualTo(Panel.NEAR_ME)
        assertThat((vm.state.value.nearMe as NearMeState.Ready).anchored).isTrue()
    }

    @Test
    fun `disabled sources are never asked`() = runTest(dispatcher) {
        val vm = vm(enabled = setOf("bulk"))
        vm.onViewport(vp(14.0)); advanceTimeBy(1_100); runCurrent()
        assertThat(view.areas).isEmpty()
        vm.setEnabled("view", true); runCurrent()
        assertThat(view.areas).hasSize(1)
    }
}
