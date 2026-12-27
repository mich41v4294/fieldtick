package app.fieldtick.ui.rock

import app.fieldtick.audio.speech.RockPrompt
import app.fieldtick.engine.RockInfo
import app.fieldtick.engine.SurveyCommands
import app.fieldtick.live.rock.WizardBackground
import app.fieldtick.live.rock.WizardFlag
import app.fieldtick.live.rock.WizardGeometry
import app.fieldtick.live.rock.WizardStep
import app.fieldtick.model.AppSettings
import app.fieldtick.signal.BackgroundSource
import app.fieldtick.signal.RockAssessment
import app.fieldtick.signal.RockFlag
import app.fieldtick.signal.RockGeometry
import app.fieldtick.signal.RockPhase
import app.fieldtick.signal.RockProtocolSetup
import app.fieldtick.signal.RockResult
import app.fieldtick.ui.live.LiveFixtures
import app.fieldtick.ui.live.LiveFixtures.NOW
import app.fieldtick.ui.shell.FakeCommands
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RockWizardViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val survey = MutableStateFlow(LiveFixtures.simulatorSurvey())
    private val armed = mutableListOf<RockProtocolSetup?>()
    private val started = mutableListOf<RockProtocolSetup>()
    private val startedFindIds = mutableListOf<Long?>()
    private val prompts = mutableListOf<RockPrompt>()
    private val base = FakeCommands()
    private val commands = object : SurveyCommands by base {
        override fun armRockProtocol(setup: RockProtocolSetup?, findId: Long?) { armed += setup }
        override fun startStandardRockMeasurement(setup: RockProtocolSetup, findId: Long?) {
            started += setup
            startedFindIds += findId
        }
        override fun speakRockPrompt(prompt: RockPrompt) { prompts += prompt }
    }
    private val discarded = mutableListOf<Long?>()
    private val records = object : RockWizardRecords {
        val rankedGeometries = mutableListOf<String>()
        override suspend fun standardRank(rockId: Long, geometry: String): Pair<Int, Int> { rankedGeometries += geometry; return 1 to 3 }
        override suspend fun discardRock(rockId: Long?, findId: Long?, spectrumId: Long?, startedAtWallMs: Long) { discarded += rockId }
    }

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun vm(findId: Long? = null) = RockWizardViewModel(
        survey, commands, MutableStateFlow(AppSettings()), records,
        rankText = { r, t -> "#$r of $t" }, nowWallMs = { NOW }, findId = findId,
    )

    private fun result(net: Double = 2.68, started: Long = NOW - 200_000) = RockResult(
        detectorModel = "RC-110", detectorSerial = "RC-110-000042", cpsPerMicroSvH = 77.0, startedAtWallMs = started,
        durationMs = 195_000, accumulatedMs = 181_000, samples = 360, grossCps = 420.0, grossCpsSigma = 1.5,
        backgroundKnown = true, backgroundCps = 18.0, backgroundCpsSigma = 0.5, netCps = net * 77, netCpsSigma = 1.6,
        ratio = 23.3, ratioSigma = 0.8, grossMicroSvH = net + 0.12, netMicroSvH = net, netMicroSvHSigma = 0.03,
        peakCps = 450.0, peakMicroSvH = 3.0, settled = true, significant = true, backgroundSource = BackgroundSource.CAPTURED,
    )

    @Test
    fun `find wizard passes its find to the engine`() = runTest(dispatcher) {
        val vm = vm(42)
        vm.onStartCounting()
        testScheduler.advanceUntilIdle()
        assertThat(startedFindIds).containsExactly(42L)
    }

    @Test
    fun fullStandardRunFromChecklistToRankedResult() = runTest(dispatcher) {
        val vm = vm()
        testScheduler.advanceUntilIdle()
        assertThat(prompts).containsExactly(RockPrompt.PREPARE)
        assertThat(armed.last()!!.caseOn).isTrue() // nothing confirmed yet
        assertThat(vm.state.value.step).isEqualTo(WizardStep.PREPARE)

        vm.onCaseRemoved(true); vm.onBagged(true); vm.onSensorMarkFound(true); vm.onGeometry(WizardGeometry.OUTCROP)
        assertThat(armed.last()).isEqualTo(RockProtocolSetup(geometry = RockGeometry.OUTCROP, caseOn = false, bagged = true, crystalOnHotSpot = true))
        vm.onNext()
        testScheduler.advanceUntilIdle()
        // The fixture's background is an hour old: stale.
        assertThat(vm.state.value.step).isEqualTo(WizardStep.BACKGROUND)
        assertThat(vm.state.value.background).isEqualTo(WizardBackground.STALE)

        vm.onCaptureBackground()
        assertThat(base.calls).contains("captureBackground")
        // A reading arrives before the engine reports the capture: that is not "capture finished".
        survey.update { it.copy(reading = it.reading!!.copy(cps = 19.0)) }
        testScheduler.advanceUntilIdle()
        assertThat(vm.state.value.step).isEqualTo(WizardStep.BACKGROUND)
        survey.update { it.copy(background = it.background.copy(captureProgress = 0.5f, captureMeanCps = 17.0)) }
        testScheduler.advanceUntilIdle()
        assertThat(vm.state.value.backgroundCapture).isEqualTo(0.5f)
        survey.update { it.copy(background = it.background.copy(captureProgress = null, capturedAtWallMs = NOW - 1_000)) }
        testScheduler.advanceUntilIdle()
        assertThat(vm.state.value.step).isEqualTo(WizardStep.SEARCH)
        assertThat(prompts).containsAtLeast(RockPrompt.BACKGROUND_START, RockPrompt.BACKGROUND_DONE, RockPrompt.SEARCH).inOrder()

        // Peak hold while searching.
        survey.update { it.copy(reading = it.reading!!.copy(cps = 900.0, ratio = 50.0)) }
        testScheduler.advanceUntilIdle()
        survey.update { it.copy(reading = it.reading!!.copy(cps = 300.0, ratio = 16.0)) }
        testScheduler.advanceUntilIdle()
        assertThat(vm.state.value.peakCps).isEqualTo(900.0)
        assertThat(vm.state.value.peakRatio).isEqualTo(50.0)

        // An old protocol result still in the engine state must not end the new count.
        survey.update { it.copy(rock = RockInfo(phase = RockPhase.SETTLED, result = result(started = NOW - 3_600_000), protocol = RockProtocolSetup())) }
        vm.onStartCounting()
        testScheduler.advanceUntilIdle()
        assertThat(started.single().searchPeakCps).isEqualTo(900.0)
        assertThat(started.single().geometry).isEqualTo(RockGeometry.OUTCROP)
        assertThat(vm.state.value.step).isEqualTo(WizardStep.MEASURE)

        survey.update { it.copy(rock = RockInfo(running = true, phase = RockPhase.MEASURING, progress = 0.5f, elapsedMs = 100_000, result = result().copy(accumulatedMs = 92_000), protocol = started.single())) }
        testScheduler.advanceUntilIdle()
        assertThat(vm.state.value.accumulatedMs).isEqualTo(92_000)
        assertThat(vm.state.value.targetMs).isEqualTo(180_000)

        survey.update {
            it.copy(
                rock = RockInfo(
                    phase = RockPhase.SETTLED, progress = 1f, result = result(), protocol = started.single(), savedRockId = 7, savedFindId = 3,
                    assessment = RockAssessment(setOf(RockFlag.NOT_BAGGED)), spectrumPending = true,
                ),
            )
        }
        testScheduler.advanceUntilIdle()
        val s = vm.state.value
        assertThat(s.step).isEqualTo(WizardStep.RESULT)
        val r = s.result!!
        assertThat(r.compliant).isTrue()
        assertThat(r.flags).containsExactly(WizardFlag.NOT_BAGGED)
        assertThat(r.spectrumPending).isTrue()
        assertThat(r.rankText).isEqualTo("#1 of 3")
        assertThat(records.rankedGeometries).containsExactly("OUTCROP")
        assertThat(r.saved).isTrue()
    }

    @Test
    fun repeatComparesWithFirstPlacement() = runTest(dispatcher) {
        val vm = vm()
        survey.update { it.copy(rock = RockInfo(running = true, phase = RockPhase.MEASURING, result = result(), protocol = RockProtocolSetup())) }
        testScheduler.advanceUntilIdle()
        // The watch button started it: the wizard jumps to counting.
        assertThat(vm.state.value.step).isEqualTo(WizardStep.MEASURE)
        survey.update { it.copy(rock = RockInfo(phase = RockPhase.SETTLED, result = result(2.0), protocol = RockProtocolSetup(), savedRockId = 1, assessment = RockAssessment(emptySet()))) }
        testScheduler.advanceUntilIdle()
        assertThat(vm.state.value.step).isEqualTo(WizardStep.RESULT)

        vm.onRepeat()
        testScheduler.advanceUntilIdle()
        assertThat(prompts).contains(RockPrompt.REPEAT)
        assertThat(vm.state.value.step).isEqualTo(WizardStep.SEARCH)
        assertThat(vm.state.value.isRepeat).isTrue()
        assertThat(armed.last()!!.repeatOfRockId).isEqualTo(1L)

        vm.onStartCounting()
        survey.update { it.copy(rock = RockInfo(running = true, phase = RockPhase.MEASURING, result = result(), protocol = started.last())) }
        testScheduler.advanceUntilIdle()
        survey.update { it.copy(rock = RockInfo(phase = RockPhase.SETTLED, result = result(3.0), protocol = started.last(), savedRockId = 2, assessment = RockAssessment(emptySet()))) }
        testScheduler.advanceUntilIdle()
        val rep = vm.state.value.result!!.repeat!!
        assertThat(rep.differencePct).isWithin(0.1).of(40.0)
        assertThat(rep.reproducible).isFalse()
    }

    @Test
    fun peakHoldStartsFreshOnEverySearchEntry() = runTest(dispatcher) {
        val vm = vm()
        vm.onNext()
        vm.onSkipBackground()
        testScheduler.advanceUntilIdle()
        // The reading on screen when the step opened is from before the step: no "maximum" before a new reading arrives.
        survey.update { it.copy(rock = RockInfo()) }
        testScheduler.advanceUntilIdle()
        assertThat(vm.state.value.peakCps).isNull()
        survey.update { it.copy(reading = it.reading!!.copy(cps = 301.0, ratio = 13.0)) }
        testScheduler.advanceUntilIdle()
        assertThat(vm.state.value.peakCps).isEqualTo(301.0)
        // Back into the search after a cancelled count: the old maximum is gone.
        vm.onStartCounting()
        vm.onCancelMeasurement()
        testScheduler.advanceUntilIdle()
        assertThat(vm.state.value.step).isEqualTo(WizardStep.SEARCH)
        assertThat(vm.state.value.peakCps).isNull()
        assertThat(vm.state.value.peakRatio).isNull()
    }

    @Test
    fun skipBackgroundCancelAndDiscard() = runTest(dispatcher) {
        val vm = vm()
        vm.onNext()
        vm.onSkipBackground()
        testScheduler.advanceUntilIdle()
        assertThat(vm.state.value.step).isEqualTo(WizardStep.SEARCH)
        vm.onStartCounting()
        vm.onCancelMeasurement()
        assertThat(base.calls).contains("cancelRock")
        assertThat(vm.state.value.step).isEqualTo(WizardStep.SEARCH)

        survey.update { it.copy(rock = RockInfo(running = true, phase = RockPhase.MEASURING, result = result(), protocol = RockProtocolSetup())) }
        testScheduler.advanceUntilIdle()
        survey.update { it.copy(rock = RockInfo(phase = RockPhase.SETTLED, result = result(), protocol = RockProtocolSetup(), savedRockId = 9, savedFindId = 4, savedFindCreated = true)) }
        testScheduler.advanceUntilIdle()
        vm.onDiscard()
        testScheduler.advanceUntilIdle()
        assertThat(discarded).containsExactly(9L)
    }

    @Test
    fun noDetectorDisablesCounting() = runTest(dispatcher) {
        survey.value = LiveFixtures.simulatorSurvey().copy(reading = null)
        val vm = vm()
        testScheduler.advanceUntilIdle()
        assertThat(vm.state.value.connected).isFalse()
    }
}
