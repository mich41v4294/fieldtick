package app.fieldtick.live.rock

import androidx.compose.ui.test.junit4.createComposeRule
import app.fieldtick.designsystem.ScreenshotMatrix
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The rock wizard and its help on the shared [FtScreenScaffold]: 360 dp, en/cs, font 1.0/1.5/2.0, light/dark (`build/outputs/roborazzi/matrix/`). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = ScreenshotMatrix.QUALIFIERS)
class RockScreensMatrixTest {
    @get:Rule val rule = createComposeRule()

    @Test fun wizard_search() = ScreenshotMatrix.capture(rule, "rock_wizard") { RockWizardScreen(RockWizardSamples.search(), object : RockWizardActions {}) }

    @Test fun help() = ScreenshotMatrix.capture(rule, "rock_help") { RockHelpScreen(onBack = {}, onStart = {}) }
}
