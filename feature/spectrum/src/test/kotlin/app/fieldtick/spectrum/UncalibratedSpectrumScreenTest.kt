package app.fieldtick.spectrum

import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.fieldtick.signal.spectrum.EnergyCalibration
import app.fieldtick.signal.spectrum.SpectrumData
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A spectrum whose energy is the channel number (audio input before its two-peak calibration): channel axis, no isotope content, a chip to the wizard. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h1500dp-xhdpi")
class UncalibratedSpectrumScreenTest {
    @get:Rule val rule = createComposeRule()

    private class Opens : SpectrumActions {
        var calls = 0
        override fun onOpenCalibration() { calls++ }
    }

    private fun uncalibrated(): SpectrumUiState {
        val real = SyntheticSpectra.uraninite()
        val data = SpectrumData(real.counts, real.variance, real.liveTimeS, EnergyCalibration.fromStored(listOf(0.0, 1.0)))
        return stateFor(series("audio", data, "Audio input"))
    }

    @Test fun stateKnowsAndAnalysisIsEmpty() {
        val st = uncalibrated()
        assertThat(st.uncalibrated).isTrue()
        assertThat(st.analysis?.hint?.confidence).isEqualTo(app.fieldtick.signal.spectrum.HintConfidence.INSUFFICIENT)
        assertThat(st.analysis?.peaks).isEmpty()
        assertThat(st.analysis?.identification?.chains).isEmpty()
        assertThat(stateFor(series("u", SyntheticSpectra.uraninite(), "Rock")).uncalibrated).isFalse()
    }

    @Test fun chipOpensTheWizardAndTheIsotopeUiIsGone() {
        val a = Opens()
        rule.setContent { TestThemed(TestTheme.LIGHT) { SpectrumScreen(uncalibrated(), a) } }
        rule.onNodeWithText("Uncalibrated, run Energy calibration").assertIsDisplayed().assertHasClickAction().performClick()
        assertThat(a.calls).isEqualTo(1)
        // Controls that need keV are not offered.
        rule.onNodeWithText("cps/keV").assertDoesNotExist()
        rule.onNodeWithText("K·U·Th").assertDoesNotExist()
    }

    @Test fun calibratedSpectrumHasNoChipAndKeepsItsKevControls() {
        rule.setContent { TestThemed(TestTheme.LIGHT) { SpectrumScreen(stateFor(series("u", SyntheticSpectra.uraninite(), "Rock")), SpectrumActions.None) } }
        rule.onNodeWithText("Uncalibrated, run Energy calibration").assertDoesNotExist()
        rule.onNodeWithText("cps/keV").assertExists()
    }

    @Test fun snapshotChipIsReadOnly() {
        val snap = uncalibrated().copy(live = false, mode = SpectrumMode.SNAPSHOT, snapshotWallMs = 1_766_570_400_000L)
        rule.setContent { TestThemed(TestTheme.LIGHT) { SpectrumScreen(snap, SpectrumActions.None) } }
        rule.onNodeWithText("Uncalibrated, run Energy calibration", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun capture() {
        shot("uncalibrated_light", TestTheme.LIGHT) { SpectrumScreen(uncalibrated(), SpectrumActions.None) }
    }
}
