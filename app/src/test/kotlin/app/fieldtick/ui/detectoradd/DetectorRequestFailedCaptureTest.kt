package app.fieldtick.ui.detectoradd

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.captureRoboImage
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.model.DisplayConfig
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A failed capture must never look finished, even when a partial capture exists. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class DetectorRequestFailedCaptureTest {
    @get:Rule val compose = createComposeRule()

    private class Rec : DetectorRequestActions {
        val calls = ArrayList<String>()
        override fun onRetryCapture() { calls += "retry" }
        override fun onContinue() { calls += "continue" }
    }

    private fun state(partial: Boolean) = DetectorRequestState(
        step = RequestStep.CAPTURE, capturePhase = CapturePhase.FAILED, failReason = "connection refused",
        facts = if (partial) CaptureFacts(advertisedName = "Example EX-100", frameCount = 0) else null,
    )

    private fun show(s: DetectorRequestState, a: DetectorRequestActions) = compose.setContent {
        FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = false, colorScheme = FieldTickPalettes.light) { DetectorRequestScreen(s, a) }
    }

    @Test fun failedWithPartialDataShowsTheFailureReasonAndBothActions() {
        val a = Rec()
        show(state(partial = true), a)
        compose.onNodeWithText("The capture did not finish").assertIsDisplayed()
        compose.onNodeWithText("Reason: connection refused", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Part of it was captured and can still be sent.").assertIsDisplayed()
        compose.onNodeWithText("Capture finished").assertDoesNotExist()
        compose.onNodeWithText("Try again").performClick()
        compose.onNodeWithText("Send what we have").performClick()
        assertThat(a.calls).containsExactly("retry", "continue").inOrder()
    }

    @Test fun failedWithNothingOffersOnlyTryAgain() {
        show(state(partial = false), Rec())
        compose.onNodeWithText("The capture did not finish").assertIsDisplayed()
        compose.onNodeWithText("Capture finished").assertDoesNotExist()
        compose.onNodeWithText("Try again").assertIsDisplayed()
        compose.onNodeWithText("Send what we have").assertDoesNotExist()
    }

    private fun shoot(name: String, dark: Boolean, qualifiers: String?, font: Float) {
        qualifiers?.let { org.robolectric.RuntimeEnvironment.setQualifiers(it) }
        if (dark) org.robolectric.RuntimeEnvironment.setQualifiers("+night")
        org.robolectric.RuntimeEnvironment.setFontScale(font)
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = dark, colorScheme = if (dark) FieldTickPalettes.dark else FieldTickPalettes.light) {
                // The screen draws no background of its own (the app's scaffold does): without it the dark scheme's pale
                // text landed on the white host window.
                androidx.compose.material3.Surface(androidx.compose.ui.Modifier.fillMaxSize(), color = androidx.compose.material3.MaterialTheme.colorScheme.background) {
                    DetectorRequestScreen(state(partial = true), Rec())
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("dreq_failed_title").assertExists()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/dreq_failed_$name.png")
    }

    @Test fun captureLight() = shoot("light", false, null, 1f)
    @Test fun captureDark() = shoot("dark", true, null, 1f)
    @Test fun captureSlovakFont13() = shoot("sk_font13", false, "+sk", 1.3f)
}
