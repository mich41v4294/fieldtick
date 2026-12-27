package app.fieldtick.ui.detectoradd

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import app.fieldtick.capture.CaptureStash
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.model.DisplayConfig
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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
import org.robolectric.annotation.GraphicsMode

/** Step 2 never spins forever: a scan times out into an empty state with "Scan again" and "Help". */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DetectorScanTimeoutTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    /** A BLE scan that finds nothing and, like the real one, never completes on its own. */
    private class SilentScanPort : DetectorCapturePort by FakeDetectorCapturePort() {
        var scans = 0
        override fun discover(transport: DetectorGuideTransport): Flow<List<RequestCandidate>> = flow {
            scans++
            emit(emptyList())
            awaitCancellation()
        }
    }

    private fun vm(port: DetectorCapturePort, timeoutMs: Long) = DetectorRequestViewModel(
        port = port, registry = DriverRegistry(emptyList()), experimentalDetectors = flowOf(true), setExperimental = {},
        stash = CaptureStash(tmp.newFolder()), openZip = { ByteArrayInputStream(ByteArray(4)) }, scheduleReminder = {},
        text = { _, _ -> "text" }, handle = SavedStateHandle(), io = dispatcher, discoverTimeoutMs = timeoutMs,
    )

    @Test fun aScanThatFindsNothingTimesOutAndCanBeRepeated() = runTest(dispatcher) {
        val port = SilentScanPort()
        val vm = vm(port, 30_000)
        vm.setTransport(RequestTransport.BLE); vm.setConsent(true); vm.continueFlow()
        advanceTimeBy(1_000)
        assertThat(vm.state.value.discovering).isTrue()
        assertThat(vm.state.value.discoverTimedOut).isFalse()
        advanceTimeBy(30_000)
        advanceUntilIdle()
        assertThat(vm.state.value.discovering).isFalse()
        assertThat(vm.state.value.discoverTimedOut).isTrue()
        assertThat(vm.state.value.candidates).isEmpty()
        vm.rescan(); advanceTimeBy(1_000)
        assertThat(vm.state.value.discovering).isTrue()
        assertThat(vm.state.value.discoverTimedOut).isFalse()
        assertThat(port.scans).isGreaterThan(1)
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h700dp-xxhdpi")
class DetectorRequestHintsTest {
    @get:Rule val compose = createComposeRule()

    private class Rec : DetectorRequestActions {
        val calls = ArrayList<String>()
        override fun onRescan() { calls += "rescan" }
    }

    private fun show(s: DetectorRequestState, a: DetectorRequestActions) = compose.setContent {
        FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = false, colorScheme = FieldTickPalettes.light) { DetectorRequestScreen(s, a) }
    }

    @Test fun emptyScanShowsTipsAndBothPillActions() {
        val a = Rec()
        show(DetectorRequestState(step = RequestStep.DISCOVER, transport = RequestTransport.BLE, discovering = false, discoverTimedOut = true), a)
        compose.onNodeWithText("No detector found").assertIsDisplayed()
        compose.onNodeWithText("Scan again").performClick()
        assertThat(a.calls).containsExactly("rescan")
        compose.onNodeWithText("Help").performClick()
        compose.onNodeWithText("Finding your detector").assertIsDisplayed()
        compose.onNodeWithText("Got it").performClick()
        compose.onNodeWithText("Finding your detector").assertDoesNotExist()
    }

    @Test fun scanningShowsNoEmptyState() {
        show(DetectorRequestState(step = RequestStep.DISCOVER, transport = RequestTransport.BLE, discovering = true), Rec())
        compose.onNodeWithText("Looking for devices nearby…").assertIsDisplayed()
        compose.onNodeWithText("No detector found").assertDoesNotExist()
    }

    @Test fun disabledContinueSaysWhyAndTheHintScrollsToConsent() {
        show(DetectorRequestState(step = RequestStep.START, transport = RequestTransport.BLE, consent = false), Rec())
        compose.onNodeWithTag("dreq_continue").assertIsNotEnabled()
        compose.onNodeWithText("Tick the consent box below to continue").assertIsDisplayed().performClick()
        compose.onNodeWithTag("dreq_consent").assertIsDisplayed()
    }

    @Test fun withoutATransportTheHintNamesTheMissingChoice() {
        show(DetectorRequestState(step = RequestStep.START), Rec())
        compose.onNodeWithText("Choose how the detector connects to continue").assertIsDisplayed()
        compose.onNodeWithTag("dreq_continue").assertIsNotEnabled()
    }

    @Test fun noHintOnceEverythingIsReady() {
        show(DetectorRequestState(step = RequestStep.START, transport = RequestTransport.BLE, consent = true), Rec())
        compose.onNodeWithText("Tick the consent box below to continue").assertDoesNotExist()
        compose.onNodeWithText("Choose how the detector connects to continue").assertDoesNotExist()
    }

    @Test fun render() {
        show(DetectorRequestState(step = RequestStep.DISCOVER, transport = RequestTransport.BLE, discoverTimedOut = true), Rec())
        app.fieldtick.testutil.R2aShots.save(compose.onRoot().captureToImage().asAndroidBitmap(), "dreq_nothing_found")
    }
}
