package app.fieldtick.ui.map

import app.fieldtick.data.db.Find
import app.fieldtick.data.db.FindWithRock
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.engine.RecordingInfo
import app.fieldtick.engine.SurveyState
import app.fieldtick.map.LatLon
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AppSettings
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
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MapViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val survey = MutableStateFlow(LiveFixtures.simulatorSurvey())
    private val focus = MutableStateFlow<MapFocus?>(null)
    private val samples = MutableStateFlow<List<SamplePoint>>(emptyList())
    private val finds = MutableStateFlow<List<FindWithRock>>(emptyList())
    private val created = mutableListOf<Find>()
    private val ticks = MutableStateFlow(LiveFixtures.NOW)
    private var elapsed = LiveFixtures.NOW_ELAPSED

    private val sources = object : MapSources {
        override val settings: Flow<AppSettings> = MutableStateFlow(AppSettings())
        override fun finds(): Flow<List<FindWithRock>> = finds
        override suspend fun samplesAfter(sessionId: Long, afterRowId: Long, limit: Int) =
            samples.value.filter { it.sessionId == sessionId && it.rowId > afterRowId }.take(limit)
        override fun fixes(): Flow<GeoFix> = emptyFlow()
        override suspend fun createFind(find: Find): Long { created += find; return 42 }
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
    fun `long press creates a find with the current reading after confirmation`() = runTest(dispatcher) {
        val vm = MapViewModel(survey, sources, focus, nowWallMs = { LiveFixtures.NOW }, ticks = ticks, elapsedNow = { elapsed })
        val messages = mutableListOf<MapMessage>()
        val job = launch { vm.messages.collect { messages += it } }
        vm.onLongPress(LatLon(50.3, 12.9))
        assertThat(vm.pendingFind.value).isEqualTo(LatLon(50.3, 12.9))
        vm.confirmPendingFind("quartz vein")
        runCurrent()
        assertThat(vm.pendingFind.value).isNull()
        val f = created.single()
        assertThat(f.lat).isEqualTo(50.3)
        assertThat(f.note).isEqualTo("quartz vein")
        assertThat(f.peakCps).isWithin(1e-9).of(62.0)
        assertThat(f.sessionId).isEqualTo(7)
        assertThat(messages.single()).isEqualTo(MapMessage.FindSaved(42))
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
