package app.fieldtick.designsystem

import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Dose comparison in English and Czech, font scale 1.0 and 2.0, light and dark, collapsed and with the ladder open.
 * Images: build/outputs/roborazzi/matrix/dose_comparison_*.png (run with -Proborazzi.test.record=true; not committed).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = ScreenshotMatrix.QUALIFIERS)
class DoseComparisonScreenshotTest {
    @get:Rule val rule = createComposeRule()

    private val variants = ScreenshotMatrix.variants(fontScales = listOf(1.0f, 2.0f))

    @Test fun collapsed() = ScreenshotMatrix.capture(rule, "dose_comparison", variants) { FtDoseComparison(250.0) }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h1800dp-xhdpi")
class DoseComparisonLadderScreenshotTest {
    @get:Rule val rule = createComposeRule()

    private val variants = ScreenshotMatrix.variants(fontScales = listOf(1.0f, 2.0f))

    @Test fun expanded() = ScreenshotMatrix.capture(rule, "dose_comparison_ladder", variants) {
        FtDoseComparison(250.0, initiallyExpanded = true)
    }
}
