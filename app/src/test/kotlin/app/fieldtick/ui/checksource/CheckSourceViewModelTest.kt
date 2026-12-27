package app.fieldtick.ui.checksource

import app.fieldtick.data.db.CheckRunRecord
import app.fieldtick.data.db.CheckSourceRecord
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.LinkState
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.signal.CheckStopReason
import app.fieldtick.signal.DriftState
import app.fieldtick.ui.live.LiveFixtures
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/** In-memory [CheckSourcePort]. */
class FakeCheckSourcePort : CheckSourcePort {
    val sourceList = MutableStateFlow<List<CheckSourceRecord>>(emptyList())
    val runList = MutableStateFlow<List<CheckRunRecord>>(emptyList())
    private var nextId = 1L
    override val sources: Flow<List<CheckSourceRecord>> = sourceList
    override val allRuns: Flow<List<CheckRunRecord>> = runList
    override suspend fun source(id: Long) = sourceList.value.firstOrNull { it.id == id }
    override suspend fun runs(sourceId: Long) = runList.value.filter { it.sourceId == sourceId }
    override suspend fun addSource(name: String, note: String, halfLifeDays: Double?): Long? {
        if (name.isBlank()) return null
        val s = CheckSourceRecord(id = nextId++, name = name.trim(), note = note, halfLifeDays = halfLifeDays, createdAtWallMs = 0)
        sourceList.value = sourceList.value + s
        return s.id
    }
    override suspend fun updateSource(id: Long, name: String, note: String, halfLifeDays: Double?): Boolean {
        sourceList.value = sourceList.value.map { if (it.id == id) it.copy(name = name, note = note, halfLifeDays = halfLifeDays) else it }
        return true
    }
    override suspend fun deleteSource(id: Long): Boolean {
        sourceList.value = sourceList.value.filter { it.id != id }
        runList.value = runList.value.filter { it.sourceId != id }
        return true
    }
    override suspend fun saveRun(run: CheckRunRecord): Long {
        val saved = run.copy(id = nextId++)
        runList.value = runList.value + saved
        return saved.id
    }
    override suspend fun deleteRun(id: Long): Boolean { runList.value = runList.value.filter { it.id != id }; return true }
    override suspend fun recentBackground(driver: String, key: String, simulated: Boolean): CheckRunRecord? =
        runList.value.filter { it.deviceDriver == driver && it.deviceKey == key && it.simulated == simulated }.maxByOrNull { it.backgroundWallMs }
}

@OptIn(ExperimentalCoroutinesApi::class)
class CheckSourceViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val port = FakeCheckSourcePort()
    private val survey = MutableStateFlow(LiveFixtures.simulatorSurvey())
    private val prefs = MutableStateFlow(UiPrefs())
    private var now = 1_700_000_000_000L

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private suspend fun source(halfLifeDays: Double? = null): Long = port.addSource("Reference salt", "marked side", halfLifeDays)!!

    private fun runVm(sourceId: Long) = CheckRunViewModel(port, survey, prefs, sourceId) { now }

    /** The survey's own clock: the run starts from the latest reading. */
    private var elapsed = survey.value.reading!!.elapsedMs

    /** One 1 Hz reading of a constant rate: [cps] with a 10 % error (2 s filter at 50 cps). */
    private fun TestScope.tick(cps: Double, errPct: Double = 10.0) {
        elapsed += 1_000
        now += 1_000
        val base = survey.value
        survey.value = base.copy(reading = base.reading!!.copy(elapsedMs = elapsed, cps = cps, cpsErrPct = errPct, doseRateMicroSvH = cps / 77.0))
        advanceUntilIdle()
    }

    @Test fun waitsForAConnectedDetector() = runTest(dispatcher) {
        val id = source()
        survey.value = SurveyState()
        val vm = runVm(id)
        advanceUntilIdle()
        assertThat(vm.state.value.step).isEqualTo(RunStep.NO_DETECTOR)
        survey.value = LiveFixtures.simulatorSurvey()
        advanceUntilIdle()
        assertThat(vm.state.value.step).isEqualTo(RunStep.READY)
        assertThat(vm.state.value.detector!!.model).isEqualTo("RC-110")
        assertThat(vm.state.value.reusable).isNull()
    }

    @Test fun fullRunIsSavedAndComparedWithTheReference() = runTest(dispatcher) {
        val id = source()
        // Three earlier runs make the reference (net 90 +- 2.2), so the next one is judged.
        repeat(3) { port.saveRun(CheckSourceRepositoryRecords.run(id, wallMs = now - (4 - it) * 86_400_000L)) }
        val vm = runVm(id)
        advanceUntilIdle()
        assertThat(vm.state.value.step).isEqualTo(RunStep.READY)
        assertThat(vm.state.value.runsOnDetector).isEqualTo(3)
        vm.start(reuseBackground = false)
        advanceUntilIdle()
        assertThat(vm.state.value.step).isEqualTo(RunStep.BACKGROUND)
        while (vm.state.value.step == RunStep.BACKGROUND) tick(10.0)
        assertThat(vm.state.value.step).isEqualTo(RunStep.PLACE_SOURCE)
        tick(100.0) // ignored: the source is not declared in place yet
        assertThat(vm.state.value.step).isEqualTo(RunStep.PLACE_SOURCE)
        vm.beginSource()
        advanceUntilIdle()
        assertThat(vm.state.value.step).isEqualTo(RunStep.SOURCE)
        while (vm.state.value.step == RunStep.SOURCE) tick(100.0)
        val st = vm.state.value
        assertThat(st.step).isEqualTo(RunStep.RESULT)
        assertThat(st.result!!.net.cps).isWithin(1e-6).of(90.0)
        assertThat(st.result!!.stopReason).isEqualTo(CheckStopReason.TARGET_REACHED)
        assertThat(st.temperatureC).isEqualTo(14.5)
        assertThat(st.batteryPct).isEqualTo(82)
        vm.save()
        advanceUntilIdle()
        val saved = vm.state.value
        assertThat(saved.step).isEqualTo(RunStep.SAVED)
        assertThat(saved.saved!!.evaluation.state).isEqualTo(DriftState.WITHIN_LIMITS)
        val record = port.runList.value.last()
        assertThat(record.deviceKey).isEqualTo("RC-110-000042")
        assertThat(record.netCps).isWithin(1e-6).of(90.0)
        assertThat(record.backgroundReused).isFalse()
        assertThat(record.netDoseMicroSvH).isNotNull()
        assertThat(record.temperatureC).isEqualTo(14.5)
        assertThat(port.runList.value).hasSize(4)
    }

    @Test fun aSavedBackgroundCanBeReusedAndSkipsTheBackgroundPhase() = runTest(dispatcher) {
        val id = source()
        port.saveRun(CheckSourceRepositoryRecords.run(id, wallMs = now - 600_000))
        val vm = runVm(id)
        advanceUntilIdle()
        val reusable = vm.state.value.reusable
        assertThat(reusable).isNotNull()
        assertThat(reusable!!.ageMs).isAtLeast(600_000 - 120_000L)
        vm.start(reuseBackground = true)
        advanceUntilIdle()
        assertThat(vm.state.value.step).isEqualTo(RunStep.PLACE_SOURCE)
        vm.beginSource()
        while (vm.state.value.step == RunStep.SOURCE || vm.state.value.step == RunStep.PLACE_SOURCE) tick(100.0)
        vm.save()
        advanceUntilIdle()
        assertThat(port.runList.value.last().backgroundReused).isTrue()
        assertThat(port.runList.value.last().backgroundCps).isEqualTo(10.0)
    }

    @Test fun aRestartedDetectorClockDropsTheRun() = runTest(dispatcher) {
        val id = source()
        val vm = runVm(id)
        advanceUntilIdle()
        vm.start(reuseBackground = false)
        repeat(5) { tick(10.0) }
        elapsed = 500 // the survey restarted: its clock went backwards
        tick(10.0)
        assertThat(vm.state.value.step).isEqualTo(RunStep.READY)
        assertThat(vm.state.value.interrupted).isTrue()
        assertThat(port.runList.value).isEmpty()
    }

    @Test fun losingTheLinkPausesAndAnotherDetectorEndsTheRun() = runTest(dispatcher) {
        val id = source()
        val vm = runVm(id)
        advanceUntilIdle()
        vm.start(reuseBackground = false)
        repeat(5) { tick(10.0) }
        survey.value = survey.value.copy(link = survey.value.link.copy(state = LinkState.RECONNECTING))
        advanceUntilIdle()
        assertThat(vm.state.value.step).isEqualTo(RunStep.BACKGROUND)
        assertThat(vm.state.value.waitingForDetector).isTrue()
        survey.value = survey.value.copy(link = survey.value.link.copy(state = LinkState.CONNECTED), device = survey.value.device!!.copy(storageKey = "OTHER-1", serial = "OTHER-1"))
        advanceUntilIdle()
        assertThat(vm.state.value.interrupted).isTrue()
    }

    @Test fun cancelDiscardsWithoutSaving() = runTest(dispatcher) {
        val id = source()
        val vm = runVm(id)
        advanceUntilIdle()
        vm.start(reuseBackground = false)
        repeat(3) { tick(10.0) }
        vm.cancel()
        advanceUntilIdle()
        assertThat(vm.state.value.step).isEqualTo(RunStep.READY)
        assertThat(port.runList.value).isEmpty()
    }

    // ---- list and history -----------------------------------------------------------------------------------------

    private fun listVm(sourceId: Long? = null) = CheckSourceViewModel(port, survey, prefs, { t -> prefs.value = t(prefs.value) }, sourceId) { now }

    @Test fun listShowsSourcesAndFlagsOnesWhoseLatestRunIsOffReference() = runTest(dispatcher) {
        val a = source()
        val b = port.addSource("Potassium salt", "", null)!!
        repeat(3) { port.saveRun(CheckSourceRepositoryRecords.run(a, wallMs = 1_000L * (it + 1))) }
        port.saveRun(CheckSourceRepositoryRecords.run(a, wallMs = 10_000, net = 70.0)) // 22 % low
        repeat(3) { port.saveRun(CheckSourceRepositoryRecords.run(b, wallMs = 1_000L * (it + 1))) }
        val vm = listVm()
        advanceUntilIdle()
        val cards = vm.state.value.sources.associateBy { it.source.name }
        assertThat(cards.getValue("Reference salt").flagged).isTrue()
        assertThat(cards.getValue("Reference salt").runCount).isEqualTo(4)
        assertThat(cards.getValue("Potassium salt").flagged).isFalse()
        assertThat(vm.state.value.connected!!.model).isEqualTo("RC-110")
    }

    @Test fun historyUsesTheConnectedDetectorAndSeparatesSimulatedRuns() = runTest(dispatcher) {
        val a = source()
        repeat(3) { port.saveRun(CheckSourceRepositoryRecords.run(a, wallMs = 1_000L * (it + 1))) }
        port.saveRun(CheckSourceRepositoryRecords.run(a, wallMs = 9_000, deviceKey = "SIM-1", simulated = true))
        val vm = listVm(a)
        advanceUntilIdle()
        val h = vm.state.value.detail!!.history
        assertThat(h.detectors).hasSize(2)
        assertThat(h.selected!!.key).isEqualTo("RC-110-000042") // the connected one, though the simulator ran last
        assertThat(h.rows).hasSize(3)
        assertThat(h.reference!!.netCps).isWithin(1e-9).of(90.0)
        vm.selectDetector(DetectorChoice.idOf("radiacode", "SIM-1", true))
        advanceUntilIdle()
        assertThat(vm.state.value.detail!!.history.rows).hasSize(1)
        assertThat(vm.state.value.detail!!.history.rows.single().evaluation.state).isEqualTo(DriftState.NO_REFERENCE)
    }

    @Test fun deletingTheSourceMarksItsDetailMissing() = runTest(dispatcher) {
        val a = source()
        val vm = listVm(a)
        advanceUntilIdle()
        assertThat(vm.state.value.detailMissing).isFalse()
        vm.deleteSource(a)
        advanceUntilIdle()
        assertThat(vm.state.value.detailMissing).isTrue()
    }

    @Test fun settingsChangesReachTheStatistics() = runTest(dispatcher) {
        val vm = listVm()
        advanceUntilIdle()
        vm.update { it.copy(checkSourceTargetPercent = 2f, checkSourceMaxMinutes = 5, checkSourceDriftPercent = 0, checkSourceReferenceRuns = 4) }
        advanceUntilIdle()
        val s = vm.state.value.settings
        assertThat(s.config.targetRelativeUncertainty).isWithin(1e-9).of(0.02)
        assertThat(s.config.sourceMaxMs).isEqualTo(300_000)
        assertThat(s.drift.percentLimit).isEqualTo(0.0)
        assertThat(s.drift.referenceRuns).isEqualTo(4)
    }

    @Test fun exportProducesACsvWithoutTheSerial() = runTest(dispatcher) {
        val a = source()
        repeat(3) { port.saveRun(CheckSourceRepositoryRecords.run(a, wallMs = 1_700_000_000_000L + it * 86_400_000L)) }
        val vm = listVm(a)
        advanceUntilIdle()
        vm.exportCsv()
        advanceUntilIdle()
        val csv = vm.exports.first()
        assertThat(csv.fileName).endsWith(".csv")
        assertThat(csv.text).contains("Reference salt")
        assertThat(csv.text).doesNotContain("RC-110-000042")
    }
}

/** Run records for the tests. Synthetic detector key. */
object CheckSourceRepositoryRecords {
    fun run(sourceId: Long, wallMs: Long, net: Double = 90.0, deviceKey: String = "RC-110-000042", simulated: Boolean = false) = CheckRunRecord(
        sourceId = sourceId, deviceDriver = "radiacode", deviceKey = deviceKey, deviceModel = "RC-110", simulated = simulated,
        wallMs = wallMs, sourceCps = net + 10.0, sourceCpsSigma = 2.0, sourceDurationMs = 45_000,
        backgroundCps = 10.0, backgroundCpsSigma = 1.0, backgroundDurationMs = 120_000, backgroundWallMs = wallMs - 120_000,
        netCps = net, netCpsSigma = 2.236, stopReason = "TARGET_REACHED", targetRelativeUncertainty = 0.03,
    )
}
