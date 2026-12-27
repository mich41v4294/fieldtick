package app.fieldtick.ui.map

import app.fieldtick.data.db.Find
import app.fieldtick.data.db.FindWithRock
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.engine.RecordingInfo
import app.fieldtick.engine.SurveyState
import app.fieldtick.map.LatLon
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AppSettings
import app.fieldtick.model.CustomMapLayer
import app.fieldtick.model.CustomMapPoint
import app.fieldtick.model.GeoFix
import app.fieldtick.ui.live.LiveFixtures
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import kotlinx.coroutines.flow.map
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MapViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val survey = MutableStateFlow(LiveFixtures.simulatorSurvey())
    private val focus = MutableStateFlow<MapFocus?>(null)
    private val samples = MutableStateFlow<List<SamplePoint>>(emptyList())
    private val finds = MutableStateFlow<List<FindWithRock>>(emptyList())
    private val customLayers = MutableStateFlow<List<CustomMapLayer>>(emptyList())
    private val failedLayers = MutableStateFlow<List<String>>(emptyList())
    private val created = mutableListOf<Find>()
    private val deleted = mutableListOf<Long>()
    private val ticks = MutableStateFlow(LiveFixtures.NOW)
    private var elapsed = LiveFixtures.NOW_ELAPSED

    private val sources = object : MapSources {
        override val settings: Flow<AppSettings> = MutableStateFlow(AppSettings())
        override fun finds(): Flow<List<FindWithRock>> = finds
        override fun customLayers(): Flow<CustomLayerSet> = customLayers.map { CustomLayerSet(it, failedLayers.value) }
        override suspend fun samplesAfter(sessionId: Long, afterRowId: Long, limit: Int) =
            samples.value.filter { it.sessionId == sessionId && it.rowId > afterRowId }.take(limit)
        override fun fixes(): Flow<GeoFix> = emptyFlow()
        override suspend fun createFind(find: Find): Long { created += find; return 42 }
        override suspend fun deleteFind(id: Long): Boolean { deleted += id; return true }
    }

    private fun setGpsBearing(bearingDeg: Float) {
        val state = survey.value
        survey.value = state.copy(gps = state.gps.copy(lastFix = LiveFixtures.fix().copy(bearingDeg = bearingDeg)))
    }

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun sample(row: Long, dose: Double, lat: Double? = 50.0 + row * 1e-5, acc: Float = 5f) =
        SamplePoint(rowId = row, sessionId = 7, wallMs = row * 1000, elapsedMs = row * 1000, cps = dose * 150, cpsErrPct = 5.0,
            doseRateMicroSvH = dose, lat = lat, lon = lat?.let { 12.0 }, accuracyM = acc)

    @Test
    fun `follows the recording incrementally and skips points without a good fix`() = runTest(dispatcher) {
        val vm = MapViewModel(survey, sources, focus, nowWallMs = { LiveFixtures.NOW }, ticks = ticks, elapsedNow = { elapsed })
        val job = launch { vm.state.collect {} }
        samples.value = listOf(sample(1, 0.1), sample(2, 1.5), sample(3, 0.2, lat = null), sample(4, 0.2, acc = 80f))
        runCurrent()
        assertThat(vm.state.value.track.map { it.doseRateMicroSvH }).containsExactly(0.1, 1.5).inOrder()
        assertThat(vm.state.value.track[1].level).isEqualTo(AlarmLevel.NOTICE)
        samples.update { it + sample(5, 12.0) }
        advanceTimeBy(2_100)
        runCurrent()
        assertThat(vm.state.value.track).hasSize(3)
        assertThat(vm.state.value.track.last().level).isEqualTo(AlarmLevel.WARNING)
        // Recording stops: no track.
        survey.update { it.copy(recording = RecordingInfo()) }
        runCurrent()
        assertThat(vm.state.value.track).isEmpty()
        job.cancel()
    }

    @Test
    fun `finds, position, live value and focus`() = runTest(dispatcher) {
        val vm = MapViewModel(survey, sources, focus, nowWallMs = { LiveFixtures.NOW }, ticks = ticks, elapsedNow = { elapsed })
        val job = launch { vm.state.collect {} }
        finds.value = listOf(
            FindWithRock(Find(id = 3, wallMs = 0, lat = 50.1, lon = 12.1, name = "Pitchblende", peakDoseRate = 2.5), null),
            FindWithRock(Find(id = 4, wallMs = 0), null),
        )
        focus.value = MapFocus.Target(50.2, 12.8, "Detector", isDetector = true)
        runCurrent()
        val s = vm.state.value
        assertThat(s.finds.map { it.title }).containsExactly("Pitchblende")
        assertThat(s.finds.single().level).isEqualTo(AlarmLevel.NOTICE)
        assertThat(s.position!!.lat).isEqualTo(LiveFixtures.fix.lat)
        assertThat(s.liveDoseRateMicroSvH).isWithin(1e-9).of(62.0 / 150)
        assertThat(s.detectorLastKnown!!.lat).isEqualTo(50.2)
        vm.clearFocus()
        runCurrent()
        assertThat(vm.state.value.focus).isNull()
        job.cancel()
    }

    @Test
    fun `a resubscribed map keeps the last imported layers until the reload completes`() = runTest(dispatcher) {
        val layer = CustomMapLayer(name = "Halda", waypoints = listOf(CustomMapPoint(50.0, 12.0)))
        var collections = 0
        // The first collection loads the layer; the reload after a resubscribe has not published anything yet.
        val reloading = object : MapSources by sources {
            override fun customLayers(): Flow<CustomLayerSet> = kotlinx.coroutines.flow.flow {
                if (collections++ == 0) emit(CustomLayerSet(listOf(layer)))
                kotlinx.coroutines.awaitCancellation()
            }
        }
        val vm = MapViewModel(survey, reloading, focus, nowWallMs = { LiveFixtures.NOW }, ticks = ticks, elapsedNow = { elapsed })
        val first = launch { vm.state.collect {} }
        runCurrent()
        assertThat(vm.state.value.customLayers).hasSize(1)
        first.cancel()
        advanceTimeBy(60_000)
        runCurrent()
        val second = launch { vm.state.collect {} }
        runCurrent()
        assertThat(collections).isEqualTo(2)
        assertThat(vm.state.value.customLayers).hasSize(1)
        second.cancel()
    }

    @Test
    fun `compass heading is used instead of GPS course`() = runTest(dispatcher) {
        setGpsBearing(45f)
        val headings = MutableStateFlow(90f)
        val vm = MapViewModel(survey, sources, focus, nowWallMs = { LiveFixtures.NOW }, ticks = ticks, headings = headings, elapsedNow = { elapsed })
        val job = launch { vm.state.collect {} }
        runCurrent()
        assertThat(vm.state.value.position!!.headingDeg).isEqualTo(90f)

        headings.value = 270f
        runCurrent()
        assertThat(vm.state.value.position!!.headingDeg).isEqualTo(270f)
        job.cancel()
    }

    @Test
    fun `gps course is retained without a compass sensor`() = runTest(dispatcher) {
        setGpsBearing(123f)
        val vm = MapViewModel(survey, sources, focus, nowWallMs = { LiveFixtures.NOW }, ticks = ticks, headings = emptyFlow(), elapsedNow = { elapsed })
        val job = launch { vm.state.collect {} }
        runCurrent()
        assertThat(vm.state.value.position!!.headingDeg).isEqualTo(123f)
        job.cancel()
    }

    @Test
    fun `persisted custom layers are exposed without a recording`() = runTest(dispatcher) {
        val vm = MapViewModel(survey, sources, focus, nowWallMs = { LiveFixtures.NOW }, ticks = ticks, elapsedNow = { elapsed })
        val job = launch { vm.state.collect {} }
        customLayers.value = listOf(CustomMapLayer(name = "Survey", waypoints = listOf(CustomMapPoint(49.0, 14.0))))
        runCurrent()
        assertThat(vm.state.value.customLayers.single().name).isEqualTo("Survey")
        assertThat(vm.state.value.customLayers.single().waypoints.single().lon).isEqualTo(14.0)
        job.cancel()
    }

    @Test
    fun `a failed custom layer is reported by name next to the layers that loaded`() = runTest(dispatcher) {
        val vm = MapViewModel(survey, sources, focus, nowWallMs = { LiveFixtures.NOW }, ticks = ticks, elapsedNow = { elapsed })
        val job = launch { vm.state.collect {} }
        failedLayers.value = listOf("Broken")
        customLayers.value = listOf(CustomMapLayer(name = "Good", waypoints = listOf(CustomMapPoint(49.0, 14.0))))
        runCurrent()
        assertThat(vm.state.value.customLayers.map { it.name }).containsExactly("Good")
        assertThat(vm.state.value.failedCustomLayers).containsExactly("Broken")
        job.cancel()
    }

    @Test
    fun `undo deletes a find added on the map`() = runTest(dispatcher) {
        val vm = MapViewModel(survey, sources, focus, nowWallMs = { LiveFixtures.NOW }, ticks = ticks, elapsedNow = { elapsed })
        val messages = mutableListOf<MapMessage>()
        val job = launch { vm.messages.collect { messages += it } }
        vm.undoFind(42)
        runCurrent()
        assertThat(deleted).containsExactly(42L)
        assertThat(messages).containsExactly(MapMessage.FindUndone)
        job.cancel()
    }

    @Test
    fun `long press where the user stands takes the current reading`() = runTest(dispatcher) {
        val vm = MapViewModel(survey, sources, focus, nowWallMs = { LiveFixtures.NOW }, ticks = ticks, elapsedNow = { elapsed })
        val messages = mutableListOf<MapMessage>()
        val job = launch { vm.messages.collect { messages += it } }
        // ~11 m north of the own fix (50.2106, 12.8669).
        val near = LatLon(LiveFixtures.fix.lat + 0.0001, LiveFixtures.fix.lon)
        vm.onLongPress(near)
        assertThat(vm.pendingFind.value).isEqualTo(near)
        vm.confirmPendingFind("quartz vein", "Placed on map")
        runCurrent()
        assertThat(vm.pendingFind.value).isNull()
        val f = created.single()
        assertThat(f.lat).isEqualTo(near.lat)
        assertThat(f.note).isEqualTo("quartz vein")
        assertThat(f.name).isEmpty()
        assertThat(f.peakCps).isWithin(1e-9).of(62.0)
        assertThat(f.sessionId).isEqualTo(7)
        assertThat(messages.single()).isEqualTo(MapMessage.FindSaved(42))
        job.cancel()
    }

    @Test
    fun `long press on a distant spot stores no reading and is labelled placed on map`() = runTest(dispatcher) {
        val vm = MapViewModel(survey, sources, focus, nowWallMs = { LiveFixtures.NOW }, ticks = ticks, elapsedNow = { elapsed })
        vm.onLongPress(LatLon(50.3, 12.9)) // ~10 km away from the own fix
        vm.confirmPendingFind("seen from the road", "Placed on map")
        runCurrent()
        val f = created.single()
        assertThat(f.peakCps).isEqualTo(0.0)
        assertThat(f.peakDoseRate).isEqualTo(0.0)
        assertThat(f.ratio).isNull()
        assertThat(f.name).isEqualTo("Placed on map")
        assertThat(f.sessionId).isEqualTo(7) // still recording: it belongs to the walk
        // A stale own fix can't vouch for "standing there" either.
        created.clear()
        elapsed += MapViewModel.STALE_FIX_MS + 1
        vm.onLongPress(LatLon(LiveFixtures.fix.lat, LiveFixtures.fix.lon))
        vm.confirmPendingFind("", "Placed on map")
        runCurrent()
        assertThat(created.single().peakCps).isEqualTo(0.0)
    }

    @Test
    fun `after stop recording new finds and the live track no longer attach to the finished session`() = runTest(dispatcher) {
        val vm = MapViewModel(survey, sources, focus, nowWallMs = { LiveFixtures.NOW }, ticks = ticks, elapsedNow = { elapsed })
        val job = launch { vm.state.collect {} }
        samples.value = listOf(sample(1, 0.1), sample(2, 0.2))
        runCurrent()
        assertThat(vm.state.value.track).hasSize(2)
        // The engine keeps the finished session's id (and stats) after "stop recording", with active = false.
        survey.update { it.copy(recording = it.recording.copy(active = false)) }
        runCurrent()
        assertThat(vm.state.value.track).isEmpty()
        vm.onLongPress(LatLon(LiveFixtures.fix.lat, LiveFixtures.fix.lon))
        vm.confirmPendingFind("", "Placed on map")
        runCurrent()
        assertThat(created.single().sessionId).isNull()
        assertThat(RecordingInfo(active = false, sessionId = 7).activeSessionId).isNull()
        assertThat(RecordingInfo(active = true, sessionId = 7).activeSessionId).isEqualTo(7)
        job.cancel()
    }

    @Test
    fun `a frozen reading disappears from the map pill`() = runTest(dispatcher) {
        val vm = MapViewModel(survey, sources, focus, ticks = ticks, elapsedNow = { elapsed })
        val job = launch { vm.state.collect {} }
        runCurrent()
        assertThat(vm.state.value.liveDoseRateMicroSvH).isNotNull()
        elapsed += 6_000
        ticks.value += 6_000
        runCurrent()
        assertThat(vm.state.value.liveDoseRateMicroSvH).isNull()
        assertThat(vm.state.value.position!!.stale).isFalse()
        elapsed += 15_000
        ticks.value += 15_000
        runCurrent()
        assertThat(vm.state.value.position!!.stale).isTrue()
        job.cancel()
    }

    @Test
    fun `no survey means no live value`() = runTest(dispatcher) {
        survey.value = SurveyState()
        val vm = MapViewModel(survey, sources, focus, ticks = ticks, elapsedNow = { elapsed })
        val job = launch { vm.state.collect {} }
        runCurrent()
        assertThat(vm.state.value.liveDoseRateMicroSvH).isNull()
        assertThat(vm.state.value.surveying).isFalse()
        job.cancel()
    }
}
