package app.fieldtick.live

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.printToLog
import androidx.compose.ui.test.performScrollTo
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The peak locator on Live: the estimate card, the status-row switch and the pinpoint screen (en and cs at 360 dp). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h740dp-xxhdpi")
class PeakScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private val estimate = PeakEstimateUi(distanceM = 6.4, side = PeakSideUi.BEHIND, radiusM = 4.2, inside = false, ageMs = 8_000)
    private val pinpoint = PinpointUi(percent = 72, holdPercent = 88, barFill = 0.72f, trend = PinpointTrendUi.HOTTER, holdDoseRateMicroSvH = 1.8, holdCps = 54.0, waiting = false)

    private fun shoot(name: String, state: LiveUiState, actions: LiveActions = LiveActions(), qualifiers: String? = null, check: () -> Unit = {}) {
        qualifiers?.let { RuntimeEnvironment.setQualifiers(it) }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            FieldTickTheme(display = state.display, darkTheme = false, colorScheme = FieldTickPalettes.light) {
                Surface(Modifier.fillMaxSize()) { LiveScreen(state, actions) }
            }
        }
        compose.mainClock.advanceTimeBy(2_500)
        compose.mainClock.advanceTimeBy(500)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
        try { check() } catch (e: AssertionError) { compose.onRoot(useUnmergedTree = true).printToLog("PEAKTREE"); throw e }
    }

    private fun base(peak: PeakUiState) = LiveSamples.notice(RuntimeEnvironment.getApplication().resources).copy(peak = peak, surveying = true)

    @Test fun cardEn360() = shoot("live_peak_card_360", base(PeakUiState(estimate = estimate))) {
        compose.onNodeWithText("Peak about 6\u00A0m behind you").assertIsDisplayed()
        compose.onNodeWithText("Navigate to").assertIsDisplayed()
        compose.onNodeWithText("Mark as find").assertIsDisplayed()
    }

    @Test fun cardCs360() = shoot("live_peak_card_cs_360", base(PeakUiState(estimate = estimate)), qualifiers = "cs-w360dp-h740dp-xxhdpi") {
        compose.onNodeWithText("Vrchol asi 6\u00A0m za vámi").assertIsDisplayed()
    }

    @Test fun cardInsideEn360() = shoot("live_peak_card_inside_360", base(PeakUiState(estimate = estimate.copy(distanceM = 2.0, inside = true, side = null))))

    @Test fun unavailableEn360() = shoot("live_peak_unavailable_360", base(PeakUiState(unavailable = PeakUnavailableUi.POOR_GPS)))

    @Test fun chipTogglesAndLongPress() {
        var enabled: Boolean? = null
        var located = false
        val state = base(PeakUiState(enabled = true))
        shoot("live_peak_chip_on_360", state, LiveActions(onPeakEnabledChange = { enabled = it }, onPeakLocate = { located = true })) {
            compose.onNode(hasContentDescription("Peak locator on")).assertIsDisplayed().performClick()
        }
        assert(enabled == false)
        assert(!located)
    }

    @Test fun chipOffEn360() = shoot("live_peak_chip_off_360", base(PeakUiState(enabled = false))) {
        compose.onNode(hasContentDescription("Peak locator off")).assertIsDisplayed()
    }

    /** The status row at a normal width (the pill keeps its name) and at 360 dp in Czech (the pill squeezed to its icon, centred). */
    @Test fun statusRowNormalWidth() = shoot("live_peak_chip_on_411", base(PeakUiState(enabled = true)), qualifiers = "w411dp-h915dp-xxhdpi")
    @Test fun statusRowCs360() = shoot("live_peak_chip_cs_360", base(PeakUiState(enabled = true)), qualifiers = "cs-w360dp-h740dp-xxhdpi")

    /** Master switch off in Settings: no chip at all (the detector pill keeps the width), at 360 dp in Czech. */
    @Test fun chipAbsentWhenUnavailableCs360() = shoot(
        "live_peak_unavailable_chip_cs_360", base(PeakUiState(enabled = false, available = false)), qualifiers = "cs-w360dp-h740dp-xxhdpi",
    ) {
        val res = RuntimeEnvironment.getApplication().resources
        assert(res.getString(R.string.live_peak_chip_on).startsWith("Hledač"))
        compose.onAllNodes(hasContentDescription(res.getString(R.string.live_peak_chip_on))).assertCountEquals(0)
        compose.onAllNodes(hasContentDescription(res.getString(R.string.live_peak_chip_off))).assertCountEquals(0)
    }

    @Test fun pinpointEn360() = shoot("live_pinpoint_360", base(PeakUiState(estimate = estimate, pinpoint = pinpoint))) {
        compose.onNodeWithText("72\u00A0%").assertIsDisplayed()
        compose.onNodeWithText("Hotter").assertIsDisplayed()
    }

    @Test fun pinpointCs360() = shoot("live_pinpoint_cs_360", base(PeakUiState(estimate = estimate, pinpoint = pinpoint)), qualifiers = "cs-w360dp-h740dp-xxhdpi") {
        compose.onNodeWithText("Tepleji").assertIsDisplayed()
    }

    @Test fun pinpointAtPeakEn360() = shoot("live_pinpoint_at_peak_360", base(PeakUiState(pinpoint = pinpoint.copy(percent = 96, holdPercent = 100, barFill = 0.96f, atPeak = true, trend = PinpointTrendUi.STEADY))))

    @Test fun pinpointWaitingEn360() = shoot("live_pinpoint_waiting_360", base(PeakUiState(pinpoint = PinpointUi())))

    @Test fun pinpointExitButton() {
        var exited = false
        // Moving away from the peak: a different picture from live_pinpoint_360 (it used to be byte-identical).
        shoot("live_pinpoint_exit_360", base(PeakUiState(pinpoint = pinpoint.copy(percent = 31, barFill = 0.31f, trend = PinpointTrendUi.COLDER))), LiveActions(onPinpointExit = { exited = true })) {
            compose.onNode(hasText("Back to Live")).performClick()
        }
        assert(exited)
    }
}
