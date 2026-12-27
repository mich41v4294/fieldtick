package app.fieldtick.spectrum

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The in-app calibration chip above the plot: only with an in-app calibration, stale in the warning style, opens the
 * wizard when live, read-only on a snapshot. Rendered at font scale 1.6 so a long label cannot push the top bar apart.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h2000dp-xhdpi", fontScale = 1.6f)
class CalibrationChipTest {
    @get:Rule val rule = createComposeRule()

    private val made = 1_766_570_400_000L // 24 Dec 2025
    private val base by lazy { stateFor(series("u", SyntheticSpectra.uraninite(), "Uraninite rock")) }

    private class Opens : SpectrumActions {
        var calls = 0
        override fun onOpenCalibration() { calls++ }
    }

    @Test fun noChipWithTheDetectorsOwnCalibration() {
        rule.setContent { TestThemed(TestTheme.LIGHT) { SpectrumScreen(base, SpectrumActions.None) } }
        rule.onNodeWithText("Calibrated in app", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Calibration outdated", substring = true).assertDoesNotExist()
    }

    @Test fun liveChipOpensTheWizardAndTheTopBarStillShowsTitleAndSubtitle() {
        val a = Opens()
        rule.setContent { TestThemed(TestTheme.LIGHT) { SpectrumScreen(base.copy(calibration = CalibrationBadge(3, made, stale = false)), a) } }
        rule.onNodeWithText("Calibrated in app", substring = true).assertIsDisplayed().assertHasClickAction().performClick()
        assertThat(a.calls).isEqualTo(1)
        rule.onNodeWithText("Spectrum").assertIsDisplayed()
        rule.onNodeWithText("RC-110", substring = true).assertIsDisplayed()
    }

    @Test fun staleChipSaysOutdatedAndExplainsWhyToTalkBack() {
        rule.setContent { TestThemed(TestTheme.LIGHT) { SpectrumScreen(base.copy(calibration = CalibrationBadge(3, made, stale = true)), SpectrumActions.None) } }
        rule.onNodeWithText("Calibration outdated", substring = true).assertIsDisplayed()
        rule.onNode(
            SemanticsMatcher("describes the change") { n ->
                n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.contains("own calibration has changed") }
            },
        ).assertExists()
    }

    @Test fun snapshotChipIsReadOnly() {
        val snap = base.copy(live = false, mode = SpectrumMode.SNAPSHOT, snapshotWallMs = made, calibration = CalibrationBadge(2, made, stale = false))
        rule.setContent { TestThemed(TestTheme.LIGHT) { SpectrumScreen(snap, SpectrumActions.None) } }
        rule.onNodeWithText("Calibrated in app", substring = true, useUnmergedTree = true).assertIsDisplayed()
        rule.onNode(
            SemanticsMatcher("chip") { n -> n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.startsWith("Calibrated in app") } },
        ).assertHasNoClickAction()
    }
}
