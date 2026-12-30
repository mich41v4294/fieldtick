package app.fieldtick.designsystem

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The dose comparison: what it says for a dose, that it hides for unusable doses, the ladder and the info dialog. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = ScreenshotMatrix.QUALIFIERS)
class FtDoseComparisonTest {
    @get:Rule val rule = createComposeRule()

    private fun show(microSv: Double, expanded: Boolean = false) =
        rule.setContent { FieldTickTheme { FtDoseComparison(microSv, initiallyExpanded = expanded) } }

    @Test fun showsComparisonsForADose() {
        show(300.0)
        rule.onNodeWithText("In everyday terms").assertExists()
        // 300 µSv is three chest X-rays (100 µSv each).
        rule.onNodeWithText("≈\u00A03×\u00A0chest X-ray", substring = true).assertExists()
    }

    @Test fun ratiosAndReferenceValuesHaveTwoSignificantDigits() {
        show(250.0, expanded = true)
        // 250 / 100 = 2.5 (not 2.50); the ladder shows the reference values trimmed and the user's dose with three digits.
        rule.onNodeWithText("≈\u00A02.5×\u00A0chest X-ray", substring = true).assertExists()
        rule.onNodeWithText("0.1\u00A0\u03BCSv").assertExists()
        rule.onNodeWithText("4\u00A0\u03BCSv").assertExists()
        rule.onNodeWithText("1.6\u00A0mSv").assertExists()
        rule.onNodeWithText("20\u00A0mSv").assertExists()
        rule.onNodeWithText("250\u00A0\u03BCSv").assertExists()
    }

    @Test fun tinyDoseSaysLessThanOneBanana() {
        show(0.01)
        rule.onNodeWithText("Less than one banana", substring = true).assertExists()
    }

    private fun assertHidden(v: Double) {
        show(v)
        rule.onNodeWithText("In everyday terms").assertDoesNotExist()
    }

    @Test fun drawsNothingForZero() = assertHidden(0.0)
    @Test fun drawsNothingForNegative() = assertHidden(-3.0)
    @Test fun drawsNothingForNaN() = assertHidden(Double.NaN)
    @Test fun drawsNothingForInfinity() = assertHidden(Double.POSITIVE_INFINITY)

    @Test fun ladderExpandsAndMarksTheUsersDose() {
        show(300.0)
        rule.onNodeWithText("Your dose").assertDoesNotExist()
        rule.onNodeWithText("Show all reference points").performClick()
        rule.onNodeWithText("Your dose").assertExists()
        rule.onNodeWithText("annual limit for radiation workers").assertExists()
        rule.onNodeWithText("Hide reference points").performClick()
        rule.onNodeWithText("Your dose").assertDoesNotExist()
    }

    @Test fun infoDialogSaysApproximateAndDifferentQuantity() {
        show(300.0)
        rule.onNodeWithContentDescription("What does “About these comparisons” mean?").performClick()
        rule.onNodeWithText("H*(10)", substring = true).assertExists()
    }
}
