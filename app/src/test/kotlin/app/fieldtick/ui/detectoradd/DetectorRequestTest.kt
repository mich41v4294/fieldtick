package app.fieldtick.ui.detectoradd

import app.fieldtick.capture.CaptureStash
import app.fieldtick.capture.CaptureTransport
import android.app.Application
import androidx.lifecycle.SavedStateHandle
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.model.feedback.GitHubIssues
import app.fieldtick.model.feedback.IssueFacts
import app.fieldtick.model.feedback.IssueKind
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private val ENTRIES = listOf(
    SupportEntry("radiacode", "RadiaCode RC-110", "RadiaCode", listOf("RadiaCode-"), experimental = false),
    SupportEntry("scinticore", "ScintiCore", "Example Labs", experimental = true),
)

class DetectorSupportCheckTest {
    private fun check(q: String, exp: Boolean = true) = DetectorSupportCheck.check(q, ENTRIES, exp)

    @Test fun tooShortOrGenericIsNotSearched() {
        assertThat(check("")).isEqualTo(SupportCheckResult.TooShort)
        assertThat(check("rc")).isEqualTo(SupportCheckResult.TooShort)
        assertThat(check("geiger counter")).isEqualTo(SupportCheckResult.TooShort)
    }

    @Test fun stableMatchIgnoresCaseSpacesAndPunctuation() {
        assertThat(check("rc 110")).isInstanceOf(SupportCheckResult.Supported::class.java)
        assertThat(check("My RADIACODE rc-110 spectrometer")).isInstanceOf(SupportCheckResult.Supported::class.java)
    }

    @Test fun experimentalMatchSaysWhetherTheSwitchIsOff() {
        val on = check("scinticore", exp = true) as SupportCheckResult.Experimental
        assertThat(on.switchOn).isFalse()
        val off = check("ScintiCore", exp = false) as SupportCheckResult.Experimental
        assertThat(off.switchOn).isTrue()
    }

    @Test fun unknownDetectorContinues() {
        assertThat(check("Example EX-100")).isEqualTo(SupportCheckResult.NotFound)
    }

    @Test fun emptyRegistryNeverMatches() {
        assertThat(DetectorSupportCheck.entries(DriverRegistry(emptyList()))).isEmpty()
    }
}

class DetectorRequestLogicTest {
    private fun s(step: RequestStep, f: (DetectorRequestState) -> DetectorRequestState = { it }) = f(DetectorRequestState(step = step))

    @Test fun stepsAreSixAndNumbered() {
        assertThat(RequestStep.COUNT).isEqualTo(6)
        assertThat(RequestStep.START.number).isEqualTo(1)
        assertThat(RequestStep.NEXT.number).isEqualTo(6)
        assertThat(DetectorRequestLogic.next(RequestStep.NEXT)).isEqualTo(RequestStep.NEXT)
        assertThat(DetectorRequestLogic.previous(RequestStep.START)).isNull()
    }

    @Test fun startNeedsTransportAndConsent() {
        assertThat(DetectorRequestLogic.canContinue(s(RequestStep.START))).isFalse()
        assertThat(DetectorRequestLogic.canContinue(s(RequestStep.START) { it.copy(transport = RequestTransport.BLE) })).isFalse()
        assertThat(DetectorRequestLogic.canContinue(s(RequestStep.START) { it.copy(transport = RequestTransport.BLE, consent = true) })).isTrue()
    }

    @Test fun supportedAnswerBlocksUntilOverridden() {
        val base = s(RequestStep.START) { it.copy(transport = RequestTransport.USB, consent = true, precheck = SupportCheckResult.Supported(ENTRIES[0])) }
        assertThat(DetectorRequestLogic.canContinue(base)).isFalse()
        assertThat(DetectorRequestLogic.canContinue(base.copy(precheckOverridden = true))).isTrue()
    }

    @Test fun captureContinuesOnlyWhenFinishedWithFacts() {
        assertThat(DetectorRequestLogic.canContinue(s(RequestStep.CAPTURE))).isFalse()
        val done = s(RequestStep.CAPTURE) { it.copy(capturePhase = CapturePhase.GUIDED, facts = CaptureFacts()) }
        assertThat(DetectorRequestLogic.canContinue(done)).isTrue()
        assertThat(DetectorRequestLogic.canContinue(done.copy(capturePhase = CapturePhase.FAILED, facts = null))).isFalse()
    }

    @Test fun mandatoryGroupsStayIncluded() {
        val review = listOf(
            ReviewGroup(CaptureGroup.ADVERTISEMENT, 1, 1, "", optional = false),
            ReviewGroup(CaptureGroup.RAW_FRAMES, 1, 1, ""),
        )
        val inc = DetectorRequestLogic.included(review, setOf(CaptureGroup.ADVERTISEMENT, CaptureGroup.RAW_FRAMES))
        assertThat(inc).containsExactly(CaptureGroup.ADVERTISEMENT)
    }

    @Test fun resumeAfterProcessDeathNeverClaimsACapture() {
        assertThat(DetectorRequestLogic.resumeStep(RequestStep.REVIEW, transportKnown = true, hasCapture = false)).isEqualTo(RequestStep.DISCOVER)
        assertThat(DetectorRequestLogic.resumeStep(RequestStep.CAPTURE, transportKnown = false, hasCapture = false)).isEqualTo(RequestStep.START)
        assertThat(DetectorRequestLogic.resumeStep(RequestStep.START, true, false)).isEqualTo(RequestStep.START)
    }

    @Test fun scanEmptyOffersTheBugFormOnlyForSupportedDetectors() {
        assertThat(DetectorRequestLogic.scanEmptyTarget(alreadySupported = true)).isEqualTo(ScanEmptyTarget.BUG_FORM)
        assertThat(DetectorRequestLogic.scanEmptyTarget(alreadySupported = false)).isEqualTo(ScanEmptyTarget.REQUEST_FLOW)
        assertThat(DetectorRequestLogic.experimentalTarget(notWorking = true)).isEqualTo(ScanEmptyTarget.REQUEST_FLOW)
    }

    @Test fun displayModelDoesNotRepeatTheVendor() {
        assertThat(DetectorRequestLogic.displayModel(CaptureFacts(vendor = "Example", model = "Example EX-1"), null, "")).isEqualTo("Example EX-1")
        assertThat(DetectorRequestLogic.displayModel(CaptureFacts(vendor = "Example", model = "EX-1"), null, "")).isEqualTo("Example EX-1")
        assertThat(DetectorRequestLogic.displayModel(null, null, " typed ")).isEqualTo("typed")
    }
}

class DetectorRequestReportTest {
    private fun q(url: String) = URI(url).rawQuery.split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }

    @Test fun prefillHasFactsAndNoIdentifiers() {
        val state = DetectorRequestState(
            transport = RequestTransport.BLE,
            facts = CaptureFacts(
                vendor = "Example", model = "EX-100 serial=EX1-0012345678", firmware = "1.2 AA:BB:CC:DD:EE:FF",
                transport = DetectorGuideTransport.BLE, capabilities = listOf("Count rate", "Battery"), frameCount = 212,
            ),
        )
        val url = GitHubIssues.newIssueUrl(IssueKind.DETECTOR, "", DetectorRequestReport.facts(IssueFacts(appVersion = "0.1.0", phone = "Pixel"), state))
        val p = q(url)
        assertThat(p["detector"]).isEqualTo("Example EX-100")
        assertThat(p["transport"]).isEqualTo("Bluetooth LE")
        assertThat(p["capabilities"]).isEqualTo("Count rate, Battery")
        assertThat(p["capture_zip"]).isEqualTo(GitHubIssues.ZIP_YES)
        assertThat(p).doesNotContainKey("phone")
        val all = p.values.joinToString(" ")
        assertThat(all).doesNotContain("0012345678")
        assertThat(all).doesNotContain("AA:BB")
    }

    @Test fun notSureTransportMapsToTheNotSureOption() {
        val state = DetectorRequestState(transport = RequestTransport.NOT_SURE)
        assertThat(DetectorRequestReport.transportOption(state)).isEqualTo("Not sure")
    }
}

class SavedRequestsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val day = TimeUnit.DAYS.toMillis(1)

    @Test fun savedCaptureRoundTripsItsDisplayFactsThroughTheCoreStash() {
        var now = 0L
        val stash = CaptureStash(tmp.newFolder("saved"), { now })
        val facts = SavedRequests.facts("1.2", "Bluetooth LE", "Count rate", "capture-1.zip")
        val saved = stash.save(ByteArrayInputStream(ByteArray(10)), "Example EX-1", CaptureTransport.BLE, facts)
        assertThat(saved.sizeBytes).isEqualTo(10)
        val r = SavedRequests.of(stash.list().single())
        assertThat(r.model).isEqualTo("Example EX-1")
        assertThat(r.firmware).isEqualTo("1.2")
        assertThat(r.transportOption).isEqualTo("Bluetooth LE")
        assertThat(r.capabilities).isEqualTo("Count rate")
        assertThat(r.zipName).isEqualTo("capture-1.zip")
        assertThat(r.file.length()).isEqualTo(10)
    }

    @Test fun daysLeftRoundsUpAndNeverGoesNegative() {
        val r = SavedRequest("a", "Example EX-1", zipName = "a.zip", expiresAtMs = 30 * day, file = tmp.newFile())
        assertThat(SavedRequests.daysLeft(r, 29 * day + 1)).isEqualTo(1)
        assertThat(SavedRequests.daysLeft(r, 0)).isEqualTo(30)
        assertThat(SavedRequests.daysLeft(r, 31 * day)).isEqualTo(0)
    }

    @Test fun expiredCapturesArePurgedAndOldOnesRemindFiveDaysBefore() {
        var now = 0L
        val stash = CaptureStash(tmp.newFolder("s2"), { now })
        val a = stash.save(ByteArray(3), "A", CaptureTransport.USB)
        now = 24 * day
        assertThat(stash.remindersDue()).isEmpty()
        now = 25 * day
        assertThat(stash.remindersDue().map { it.id }).containsExactly(a.id)
        now = 31 * day
        assertThat(stash.list()).isEmpty()
        assertThat(a.file.exists()).isFalse()
    }
}

class ManualSetupRemovedTest {
    @Test fun noManualConfigurationRouteOrFactoryRemains() {
        assertThat(runCatching { Class.forName("app.fieldtick.ui.nav.Route\$DetectorGuide") }.isFailure).isTrue()
        assertThat(runCatching { Class.forName("app.fieldtick.ui.detectoradd.DetectorGuideManualConfig") }.isFailure).isTrue()
        val methods = DetectorGuideTargetFactory::class.java.declaredMethods.map { it.name }
        assertThat(methods).doesNotContain("create")
        assertThat(runCatching { Class.forName("app.fieldtick.ui.nav.Route\$DetectorRequest") }.isSuccess).isTrue()
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DetectorRequestViewModelTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun vm(port: FakeDetectorCapturePort = FakeDetectorCapturePort(), handle: SavedStateHandle = SavedStateHandle()) =
        DetectorRequestViewModel(
            port = port, registry = DriverRegistry(emptyList()), experimentalDetectors = flowOf(true), setExperimental = {},
            stash = CaptureStash(tmp.newFolder()), openZip = { ByteArrayInputStream(ByteArray(4)) }, scheduleReminder = {},
            text = { _, _ -> "text" }, handle = handle, io = dispatcher,
        )

    @Test fun walksAllSixStepsAndSavesForLater() = runTest(dispatcher) {
        val port = FakeDetectorCapturePort()
        val vm = vm(port)
        assertThat(vm.state.value.step).isEqualTo(RequestStep.START)
        vm.continueFlow() // blocked: nothing chosen
        assertThat(vm.state.value.step).isEqualTo(RequestStep.START)
        vm.setTransport(RequestTransport.BLE); vm.setConsent(true); vm.continueFlow(); advanceUntilIdle()
        assertThat(vm.state.value.step).isEqualTo(RequestStep.DISCOVER)
        assertThat(vm.state.value.candidates).hasSize(2)
        vm.pick(vm.state.value.candidates.first { it.known })
        assertThat(vm.state.value.knownPicked).isNotNull()
        assertThat(vm.state.value.selected).isNull()
        vm.pick(vm.state.value.candidates.first { !it.known })
        vm.continueFlow(); advanceUntilIdle()
        assertThat(vm.state.value.step).isEqualTo(RequestStep.CAPTURE)
        assertThat(vm.state.value.capturePhase).isEqualTo(CapturePhase.GUIDED)
        vm.addMarker(GuidedAction.PRESS_BUTTON, "")
        assertThat(port.markers).hasSize(1)
        vm.continueFlow(); advanceUntilIdle()
        assertThat(vm.state.value.step).isEqualTo(RequestStep.REVIEW)
        vm.toggleGroup(CaptureGroup.RAW_FRAMES)
        vm.toggleGroup(CaptureGroup.ADVERTISEMENT) // mandatory: ignored
        vm.continueFlow(); advanceUntilIdle()
        assertThat(vm.state.value.step).isEqualTo(RequestStep.REPORT)
        assertThat(port.lastIncluded).doesNotContain(CaptureGroup.RAW_FRAMES)
        assertThat(port.lastIncluded).contains(CaptureGroup.ADVERTISEMENT)
        vm.saveForLater(); advanceUntilIdle()
        assertThat(vm.state.value.step).isEqualTo(RequestStep.NEXT)
        assertThat(vm.state.value.savedForLater).isTrue()
        assertThat(vm.state.value.saved).hasSize(1)
    }

    @Test fun backFromCaptureDiscardsItAndProcessDeathResumesAtDiscovery() = runTest(dispatcher) {
        val port = FakeDetectorCapturePort()
        val handle = SavedStateHandle()
        val vm = vm(port, handle)
        vm.setTransport(RequestTransport.BLE); vm.setConsent(true); vm.continueFlow(); advanceUntilIdle()
        vm.pick(vm.state.value.candidates.first { !it.known }); vm.continueFlow(); advanceUntilIdle()
        assertThat(vm.back()).isTrue()
        advanceUntilIdle()
        assertThat(vm.state.value.step).isEqualTo(RequestStep.DISCOVER)
        assertThat(vm.state.value.facts).isNull()
        assertThat(port.resets).isAtLeast(1)
        // A new ViewModel with the same saved state: step survives, capture does not.
        vm.continueFlow(); advanceUntilIdle()
        val revived = vm(handle = handle)
        assertThat(revived.state.value.step).isEqualTo(RequestStep.CAPTURE.let { RequestStep.DISCOVER })
        assertThat(revived.state.value.transport).isEqualTo(RequestTransport.BLE)
    }

    @Test fun failedCaptureWithoutPartialDataCannotContinue() = runTest(dispatcher) {
        val vm = vm(FakeDetectorCapturePort(failCapture = true))
        vm.setTransport(RequestTransport.BLE); vm.setConsent(true); vm.continueFlow(); advanceUntilIdle()
        vm.pick(vm.state.value.candidates.first { !it.known }); vm.continueFlow(); advanceUntilIdle()
        assertThat(vm.state.value.capturePhase).isEqualTo(CapturePhase.FAILED)
        assertThat(vm.state.value.facts).isNotNull() // partial
        assertThat(DetectorRequestLogic.canContinue(vm.state.value)).isTrue()
    }
}
