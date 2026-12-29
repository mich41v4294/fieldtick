package app.fieldtick.detectorinfo.screenshots

import app.fieldtick.detectorinfo.DetectorInfoScreen
import app.fieldtick.detectorinfo.DetectorInfoUiState
import app.fieldtick.detectorinfo.NoDetectorInfoActions
import androidx.compose.ui.test.junit4.createComposeRule
import app.fieldtick.designsystem.ScreenshotMatrix
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Detector details on the shared [FtScreenScaffold]: 360 dp, en/cs, font 1.0/1.5/2.0, light/dark (`build/outputs/roborazzi/matrix/`). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = ScreenshotMatrix.QUALIFIERS)
class DetectorInfoMatrixTest {
    @get:Rule val rule = createComposeRule()

    @Test fun details() = ScreenshotMatrix.capture(rule, "detectorinfo") {
        DetectorInfoScreen(DetectorInfoUiState(diagnostics = Samples.rc110, officialAppInstalled = true), NoDetectorInfoActions)
    }
}
