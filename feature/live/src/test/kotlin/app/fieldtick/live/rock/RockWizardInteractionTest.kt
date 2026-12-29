package app.fieldtick.live.rock

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h880dp")
class RockWizardInteractionTest {
    @get:Rule val compose = createComposeRule()

    private class Recorder : RockWizardActions {
        val calls = mutableListOf<String>()
        override fun onNext() { calls += "next" }
        override fun onCaseRemoved(removed: Boolean) { calls += "case:$removed" }
        override fun onBagged(bagged: Boolean) { calls += "bag:$bagged" }
        override fun onSensorMarkFound(found: Boolean) { calls += "mark:$found" }
        override fun onGeometry(geometry: WizardGeometry) { calls += "geo:$geometry" }
        override fun onCaptureBackground() { calls += "bg" }
        override fun onSkipBackground() { calls += "skip" }
        override fun onStartCounting() { calls += "count" }
        override fun onResetPeak() { calls += "reset" }
        override fun onStop() { calls += "stop" }
        override fun onCancelMeasurement() { calls += "cancel" }
        override fun onRepeat() { calls += "repeat" }
        override fun onDone() { calls += "done" }
        override fun onDiscard() { calls += "discard" }
        override fun onOpenFind() { calls += "find" }
        override fun onHelp() { calls += "help" }
    }

    private fun show(state: RockWizardUiState): Recorder {
        val r = Recorder()
        compose.setContent { MaterialTheme { RockWizardScreen(state, r) } }
        return r
    }

    @Test
    fun prepareChecklistTogglesAndNext() {
        val r = show(RockWizardSamples.prepare())
        compose.onNodeWithText("Detector is out of its protective case").performScrollTo().performClick()
        compose.onNodeWithText("Rock is in a thin plastic bag").performScrollTo().performClick()
        compose.onNodeWithText("I know where the sensor mark is").performScrollTo().performClick()
        compose.onNodeWithText("Outcrop / boulder").performClick()
        compose.onNodeWithText("With the case on, the result will be saved but not ranked.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Next").performClick()
        assertThat(r.calls).containsExactly("case:true", "bag:true", "mark:true", "geo:OUTCROP", "next").inOrder()
    }

    @Test
    fun checklistRowsExposeCheckedToggleableState() {
        show(RockWizardSamples.prepareDone())
        compose.onNodeWithText("Detector is out of its protective case").assertIsOn()
        compose.onNodeWithText("Rock is in a thin plastic bag").assertIsOn()
        compose.onNodeWithText("I know where the sensor mark is").assertIsOn()
    }

    @Test
    fun staleBackgroundOffersCaptureAndSkip() {
        val r = show(RockWizardSamples.backgroundStale())
        compose.onNodeWithText("Background is 1\u00A0h old — measure it again here").assertIsDisplayed()
        compose.onNodeWithText("Measure background (60\u00A0s)").performClick()
        compose.onNodeWithText("Skip (not standard)").performClick()
        assertThat(r.calls).containsExactly("bg", "skip").inOrder()
    }

    @Test
    fun searchStartsCountingAndResetsPeak() {
        val r = show(RockWizardSamples.search())
        compose.onNodeWithText("Peak 455\u00A0cps  ·  ×48").assertIsDisplayed()
        compose.onNodeWithText("Reset peak").performClick()
        compose.onNodeWithText("Start counting").performClick()
        assertThat(r.calls).containsExactly("reset", "count").inOrder()
    }

    @Test
    fun startCountingDisabledWithoutDetector() {
        show(RockWizardSamples.search().copy(connected = false))
        compose.onNodeWithText("Start counting").assertIsNotEnabled()
        compose.onNodeWithText("No detector data. Connect the detector to measure.").assertIsDisplayed()
    }

    @Test
    fun measuringShowsRemainingAndStops() {
        val r = show(RockWizardSamples.measuring())
        compose.onNodeWithText("1:52").assertIsDisplayed()
        compose.onNodeWithText("1:08 of 3:00 counted").assertIsDisplayed()
        compose.onNodeWithText("Stop early").performClick()
        compose.onNodeWithText("Cancel").performClick()
        assertThat(r.calls).containsExactly("stop", "cancel").inOrder()
    }

    @Test
    fun resultShowsBadgeFlagsAndActions() {
        val r = show(RockWizardSamples.resultNonStandard())
        compose.onNodeWithText("Not standard — not ranked").assertIsDisplayed()
        compose.onNodeWithText("Case on").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Counted under 3\u00A0min").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Repeat differs by −27\u00A0% — placement not reproducible").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Reading spectrum…").performScrollTo().assertIsDisplayed()
        // No repeat while the previous spectrum is still being read.
        compose.onNodeWithText("Repeat placement").assertIsNotEnabled()
        compose.onNodeWithText("Photo & note").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Discard").performClick()
        assertThat(r.calls).containsExactly("find", "done", "discard").inOrder()
    }

    @Test
    fun repeatAfterSpectrumIsSaved() {
        val r = show(RockWizardSamples.result())
        compose.onNodeWithText("Repeat placement").performClick()
        assertThat(r.calls).containsExactly("repeat")
    }

    @Test
    fun standardResultShowsHint() {
        show(RockWizardSamples.result())
        compose.onNodeWithText("Standard · FieldTick Rock Protocol v1").assertIsDisplayed()
        compose.onNodeWithText("Uranium series (Bi-214) · medium confidence").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("#2 of 14 standard measurements").performScrollTo().assertIsDisplayed()
    }
}
