package app.fieldtick.community.vm

import app.fieldtick.community.data.LoadError
import app.fieldtick.community.data.AreaQuery
import app.fieldtick.community.data.Capability
import app.fieldtick.community.data.CommunityArea
import app.fieldtick.community.data.CommunityFilter
import app.fieldtick.community.data.CommunityPoint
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
import app.fieldtick.community.ui.CameraRequest
import app.fieldtick.community.ui.CommunityPrefs
import app.fieldtick.community.ui.CommunityViewModel
import app.fieldtick.community.ui.NearMeState
import app.fieldtick.community.ui.Panel
import app.fieldtick.community.ui.Selection
import app.fieldtick.map.Attribution
import app.fieldtick.map.LatLon
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CommunityAreasViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val now = 1_766_000_000_000L

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private val dump = CommunityArea(
        7, "Odval u Příbrami", "Popis", listOf(listOf(LatLon(50.0, 14.0), LatLon(50.0, 14.02), LatLon(50.02, 14.02), LatLon(50.02, 14.0))), null, null,
    )
    private val place = CommunityPoint(1, 50.01, 14.01, Reading(0.4, "µSv/h", 0.4), "V odvalu", null, null, null, null, false, false)

    private class Source(val areaList: List<CommunityArea>, val points: List<CommunityPoint>, now: Long, caps: Set<Capability>) : CommunitySource {
        override val info = SourceInfo(
            id = "s", displayName = "S", badge = "S", domain = "example.org", homepage = "https://example.org",
            attribution = Attribution("© S", "https://example.org"), licence = Licence("CC0", "https://example.org"),
            capabilities = caps, coverage = Coverage.Bulk, pointShape = MarkerShape.DIAMOND, layerPrefix = "s",
            texts = SourceTexts(description = 0, credit = 0, legendPoint = 0),
        )
        val areaCalls = ArrayList<Boolean>()
        private val stamp = now
        val detailCalls = ArrayList<Long>()
        var detailOffline = false
        override suspend fun pointDetail(id: Long, force: Boolean): LoadResult<app.fieldtick.community.data.CommunityPointDetail> =
            if (detailOffline) LoadResult.Failed(LoadError.OFFLINE).also { detailCalls += id } else LoadResult.Ok(Loaded(app.fieldtick.community.data.CommunityPointDetail(id.also { detailCalls += it }, "Skutečný název", null, null, null, null, null, null, null, null, null, null, null, emptyList(), emptyList(), false, false), stamp, fromCache = false, stale = false))
        override suspend fun points(area: AreaQuery?, force: Boolean) = LoadResult.Ok(Loaded(points, stamp, fromCache = false, stale = false))
        override suspend fun areas(force: Boolean): LoadResult<List<CommunityArea>> {
            areaCalls += force
            return LoadResult.Ok(Loaded(areaList, stamp, fromCache = false, stale = false))
        }
    }

    private lateinit var source: Source

    private fun TestScope.vm(caps: Set<Capability> = setOf(Capability.POINTS, Capability.AREAS)): CommunityViewModel {
        source = Source(listOf(dump), listOf(place), now, caps)
        return CommunityViewModel(listOf(source), CommunityPrefs.InMemory(enabled = setOf("s")), now = { now }).also { runCurrent() }
    }

    @Test
    fun `areas load with the layer and never for a source without the capability`() = runTest(dispatcher) {
        val vm = vm()
        assertThat(vm.state.value.layer("s")!!.areas).containsExactly(dump)
        assertThat(source.areaCalls).containsExactly(false)
        val none = vm(setOf(Capability.POINTS))
        assertThat(none.state.value.layer("s")!!.areas).isEmpty()
        assertThat(source.areaCalls).isEmpty()
    }

    @Test
    fun `toggle hides areas and does not request them again while hidden`() = runTest(dispatcher) {
        val vm = vm()
        vm.setFilter("s", CommunityFilter(showAreas = false))
        runCurrent()
        assertThat(vm.state.value.layer("s")!!.visibleAreas).isEmpty()
        vm.refresh(force = true)
        runCurrent()
        assertThat(source.areaCalls).containsExactly(false) // no refresh request while hidden
        vm.setFilter("s", CommunityFilter(showAreas = true))
        runCurrent()
        assertThat(vm.state.value.layer("s")!!.visibleAreas).containsExactly(dump)
    }

    @Test
    fun `manual refresh bypasses the cache age once a minute, a faster tap only says updated just now`() = runTest(dispatcher) {
        var clock = now
        source = Source(listOf(dump), listOf(place), now, setOf(Capability.POINTS, Capability.AREAS))
        val vm = CommunityViewModel(listOf(source), CommunityPrefs.InMemory(enabled = setOf("s")), now = { clock }).also { runCurrent() }
        assertThat(source.areaCalls).containsExactly(false)
        assertThat(vm.state.value.layer("s")!!.areasFetchedAtMs).isEqualTo(now)

        vm.refresh(force = true)
        runCurrent()
        assertThat(source.areaCalls).containsExactly(false, true).inOrder()
        assertThat(vm.state.value.layer("s")!!.refreshedJustNow).isFalse()

        clock += 30_000
        vm.refresh(force = true)
        runCurrent()
        assertThat(source.areaCalls).hasSize(2) // guarded: no new request
        assertThat(vm.state.value.layer("s")!!.refreshedJustNow).isTrue()
        advanceTimeBy(CommunityViewModel.JUST_NOW_MS + 1)
        runCurrent()
        assertThat(vm.state.value.layer("s")!!.refreshedJustNow).isFalse()

        clock += 31_000
        vm.refresh(force = true)
        runCurrent()
        assertThat(source.areaCalls).hasSize(3)
    }

    @Test
    fun `layer off hides areas`() = runTest(dispatcher) {
        val vm = vm()
        vm.setEnabled("s", false)
        assertThat(vm.state.value.layer("s")!!.visibleAreas).isEmpty()
    }

    @Test
    fun `a name learned from the point detail reaches the area's places and local search`() = runTest(dispatcher) {
        source = Source(listOf(dump), listOf(place.copy(title = null)), now, setOf(Capability.POINTS, Capability.AREAS))
        val vm = CommunityViewModel(listOf(source), CommunityPrefs.InMemory(enabled = setOf("s")), now = { now }).also { runCurrent() }
        assertThat(vm.state.value.layer("s")!!.allPoints.single().title).isNull()
        vm.onSearchQuery("#1")
        assertThat(vm.state.value.search.local.single().unnamed).isTrue()
        vm.selectPoint("s", place.id)
        runCurrent()
        assertThat(vm.state.value.layer("s")!!.allPoints.single().title).isEqualTo("Skutečný název")
        assertThat(vm.state.value.layer("s")!!.points.single().title).isEqualTo("Skutečný název")
        vm.onSearchQuery("#1")
        assertThat(vm.state.value.search.local.single().unnamed).isFalse()
    }

    @Test
    fun `lazy names fetch only the shown unnamed ids once, cap per opening, and fill the rows`() = runTest(dispatcher) {
        val many = (1L..30L).map { place.copy(id = it, title = null, lat = 50.0 + it * 0.0005) } + place.copy(id = 99, title = "Má jméno")
        source = Source(listOf(dump), many, now, setOf(Capability.POINTS, Capability.AREAS))
        val vm = CommunityViewModel(listOf(source), CommunityPrefs.InMemory(enabled = setOf("s")), now = { now }).also { runCurrent() }
        // Only the rows passed in (not the whole list), never the already named one.
        vm.requestPointNames("s", listOf(1L, 2L, 99L), "area:s:7")
        runCurrent()
        assertThat(source.detailCalls).containsExactly(1L, 2L).inOrder()
        assertThat(vm.state.value.layer("s")!!.allPoints.first { it.id == 1L }.title).isEqualTo("Skutečný název")
        assertThat(vm.state.value.layer("s")!!.allPoints.first { it.id == 3L }.title).isNull()
        // Same ids again: nothing new. Same opening: capped at 20 in total.
        vm.requestPointNames("s", listOf(1L, 2L) + (3L..30L).toList(), "area:s:7")
        runCurrent()
        assertThat(source.detailCalls).hasSize(20)
        assertThat(source.detailCalls.toSet()).hasSize(20)
    }

    @Test
    fun `a failed name lookup is retried and a reopened list gets a fresh budget`() = runTest(dispatcher) {
        val many = (1L..30L).map { place.copy(id = it, title = null, lat = 50.0 + it * 0.0005) }
        source = Source(listOf(dump), many, now, setOf(Capability.POINTS, Capability.AREAS))
        val vm = CommunityViewModel(listOf(source), CommunityPrefs.InMemory(enabled = setOf("s")), now = { now }).also { runCurrent() }
        source.detailOffline = true
        vm.requestPointNames("s", listOf(1L, 2L), "near:1")
        runCurrent()
        assertThat(source.detailCalls).containsExactly(1L, 2L).inOrder()
        // Back online: the same ids are asked again (failures are not remembered) and succeed.
        source.detailOffline = false
        vm.requestPointNames("s", listOf(1L, 2L), "near:2")
        runCurrent()
        assertThat(source.detailCalls).containsExactly(1L, 2L, 1L, 2L).inOrder()
        assertThat(vm.state.value.layer("s")!!.allPoints.first { it.id == 1L }.title).isEqualTo("Skutečný název")
        // A new opening key (Near me reopened) restores the full budget of 20.
        vm.requestPointNames("s", (3L..30L).toList(), "near:3")
        runCurrent()
        vm.requestPointNames("s", (3L..30L).toList(), "near:4")
        runCurrent()
        assertThat(source.detailCalls.drop(4).toSet().size).isEqualTo(28)
    }

    @Test
    fun `selecting an area fits it and keeps the loaded list`() = runTest(dispatcher) {
        val vm = vm()
        val moves = ArrayList<CameraRequest>()
        val job = backgroundScope.launch(dispatcher) { vm.camera.collect { moves += it } }
        runCurrent()
        vm.selectArea("s", 7)
        runCurrent()
        val sel = vm.state.value.selection as Selection.Area
        assertThat(sel.area).isEqualTo(dump)
        assertThat(moves.single()).isEqualTo(CameraRequest.Fit(dump.bounds))
        job.cancel()
        // An id that is not in the list falls back to the link to the original.
        vm.selectArea("s", 99, "Jinde")
        assertThat((vm.state.value.selection as Selection.Other).kind).isEqualTo(RecordKind.AREA)
    }

    @Test
    fun `search finds areas by name without diacritics and opens them`() = runTest(dispatcher) {
        val vm = vm()
        vm.onSearchQuery("pribrami")
        val row = vm.state.value.search.local.single { it.kind == RecordKind.AREA }
        assertThat(row.title).isEqualTo("Odval u Příbrami")
        vm.selectSearchRow(row)
        assertThat(vm.state.value.selection).isInstanceOf(Selection.Area::class.java)
        vm.onSearchQuery("#7")
        assertThat(vm.state.value.search.local.map { it.id }).contains(7L)
    }

    @Test
    fun `near me includes the area with zero distance inside`() = runTest(dispatcher) {
        val vm = vm()
        vm.showNearAt(LatLon(50.01, 14.01))
        runCurrent()
        val items = (vm.state.value.nearMe as NearMeState.Ready).items
        val a = items.single { it.kind == RecordKind.AREA }
        assertThat(a.distanceM).isEqualTo(0.0)
        vm.selectNearby(a)
        assertThat(vm.state.value.selection).isInstanceOf(Selection.Area::class.java)
        assertThat(vm.state.value.panel).isEqualTo(Panel.NONE)
    }
}
