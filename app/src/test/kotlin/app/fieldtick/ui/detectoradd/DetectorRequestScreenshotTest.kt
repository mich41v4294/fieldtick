package app.fieldtick.ui.detectoradd

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.model.DisplayConfig
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Capture-only sheets of the "Request support for a detector" flow: every step (start with and without a pre-check answer, discovery, the
 * three capture phases, review, report before and after saving, what happens next), each in light, dark and Slovak at font scale 1.3.
 * Nothing is compared; pictures go to `app/build/outputs/roborazzi/dreq_*.png`. The fixtures are made up (no real detector or device id).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class DetectorRequestScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private enum class Variant(val dark: Boolean, val qualifiers: String?, val font: Float, val suffix: String) {
        LIGHT(false, null, 1f, "light"),
        DARK(true, null, 1f, "dark"),
        SK_FONT(false, "+sk", 1.3f, "sk_font13"),
    }

    private val candidates = listOf(
        RequestCandidate("a", "Example EX-100", DetectorGuideTransport.BLE, signalDbm = -61, detail = "3 services"),
        RequestCandidate("b", "Radiacode", DetectorGuideTransport.BLE, known = true, driverName = "RadiaCode", signalDbm = -48),
        RequestCandidate("c", "BLE device with a rather long advertised name that wraps", DetectorGuideTransport.BLE, signalDbm = -83, detail = "7 services"),
    )
    private val facts = CaptureFacts(
        vendor = "Example", model = "EX-100", firmware = "1.2", transport = DetectorGuideTransport.BLE,
        capabilities = listOf("Count rate", "Battery", "Dose rate"), advertisedName = "Example EX-100", serviceUuids = listOf("180A", "FFE0"), frameCount = 212,
    )
    private val review = listOf(
        ReviewGroup(CaptureGroup.ADVERTISEMENT, 1, 120, "name: Example EX-100\nmanufacturer data: 4c 00 ...", "address replaced by a code", optional = false),
        ReviewGroup(CaptureGroup.SERVICES, 4, 400, "180A, FFE0"),
        ReviewGroup(CaptureGroup.RAW_FRAMES, 212, 9_000, "t=0.1 hex=aa55 01 02 ...\nt=0.2 hex=aa55 01 03 ..."),
        ReviewGroup(CaptureGroup.MARKERS, 2, 90, "t=12 Press the button"),
        ReviewGroup(CaptureGroup.NOTES, 1, 40, "Held a rock next to it"),
    )
    private val written = WrittenCapture(Uri.parse("content://fake/capture.zip"), "fieldtick-detector-request-example-ex-100.zip", 14_321)
    private val saved = SavedRequest("s1", "Example EX-100", "1.2", "", "Count rate", "capture-1.zip", System.currentTimeMillis() + 20L * 86_400_000L, File("capture-1.zip"))

    private val base = DetectorRequestState()
    private val states: List<Pair<String, DetectorRequestState>> = listOf(
        "01_start" to base,
        "02_start_experimental" to base.copy(transport = RequestTransport.BLE, query = "ScintiCore", consent = false, saved = listOf(saved),
            precheck = SupportCheckResult.Experimental(SupportEntry("scinticore", "ScintiCore", "Example Labs", experimental = true), switchOn = true)),
        "03_start_ready" to base.copy(transport = RequestTransport.BLE, query = "Example EX-100", consent = true, precheck = SupportCheckResult.NotFound),
        "04_discover" to base.copy(step = RequestStep.DISCOVER, transport = RequestTransport.BLE, candidates = candidates, selected = candidates[0]),
        "05_discover_scanning" to base.copy(step = RequestStep.DISCOVER, transport = RequestTransport.BLE, discovering = true),
        "06_capture_running" to base.copy(step = RequestStep.CAPTURE, selected = candidates[0], capturePhase = CapturePhase.RUNNING, stage = CaptureStage.LISTEN,
            stagesDone = setOf(CaptureStage.ADVERTISEMENT, CaptureStage.CONNECT, CaptureStage.SERVICES, CaptureStage.DEVICE_INFO), frames = 87, elapsedSeconds = 14),
        "07_capture_guided" to base.copy(step = RequestStep.CAPTURE, selected = candidates[0], capturePhase = CapturePhase.GUIDED, facts = facts,
            stagesDone = CaptureStage.entries.toSet(), frames = 212, markers = listOf(RequestMarker(12_000, GuidedAction.PRESS_BUTTON, ""))),
        // The failed capture is rendered by DetectorRequestFailedCaptureTest (this multi-state harness showed the previous state for it).
        "09_review" to base.copy(step = RequestStep.REVIEW, selected = candidates[0], facts = facts, capturePhase = CapturePhase.GUIDED, review = review,
            excluded = setOf(CaptureGroup.MARKERS), note = "Held a rock next to it"),
        "10_report" to base.copy(step = RequestStep.REPORT, selected = candidates[0], facts = facts, capturePhase = CapturePhase.GUIDED, review = review, written = written),
        "11_report_saved" to base.copy(step = RequestStep.REPORT, selected = candidates[0], facts = facts, capturePhase = CapturePhase.GUIDED, review = review, written = written, report = ReportPhase.SAVED),
        "12_next" to base.copy(step = RequestStep.NEXT, selected = candidates[0], facts = facts, capturePhase = CapturePhase.GUIDED, review = review, written = written, report = ReportPhase.SAVED),
    )

    private fun shoot(variant: Variant) {
        variant.qualifiers?.let { RuntimeEnvironment.setQualifiers(it) }
        if (variant.dark) RuntimeEnvironment.setQualifiers("+night")
        RuntimeEnvironment.setFontScale(variant.font)
        var index by androidx.compose.runtime.mutableIntStateOf(0)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = variant.dark, colorScheme = if (variant.dark) FieldTickPalettes.dark else FieldTickPalettes.light) {
                CompositionLocalProvider(LocalInspectionMode provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        // A fresh composition per state (key): re-using one composition kept showing the previous step's content, so several
                        // pictures were byte-identical to their neighbour (01=02, 03=04, 07=09, 10=11).
                        androidx.compose.runtime.key(index) {
                            Box(Modifier.fillMaxSize()) { DetectorRequestScreen(states[index].second, object : DetectorRequestActions {}) }
                        }
                    }
                }
            }
        }
        for ((i, entry) in states.withIndex()) {
            val name = entry.first
            compose.runOnIdle { index = i }
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.advanceTimeBy(500)
            compose.mainClock.advanceTimeByFrame()
            compose.onRoot().captureRoboImage("build/outputs/roborazzi/dreq_${name}_${variant.suffix}.png")
        }
    }

    @Test fun light() = shoot(Variant.LIGHT)
    @Test fun dark() = shoot(Variant.DARK)
    @Test fun slovakFont13() = shoot(Variant.SK_FONT)
}
