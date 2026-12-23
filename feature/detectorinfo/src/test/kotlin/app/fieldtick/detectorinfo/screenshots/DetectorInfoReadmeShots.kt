package app.fieldtick.detectorinfo.screenshots

import androidx.compose.ui.test.junit4.createComposeRule
import app.fieldtick.detectorinfo.DetectorInfoScreen
import app.fieldtick.detectorinfo.DetectorInfoUiState
import app.fieldtick.detectorinfo.NoDetectorInfoActions
import app.fieldtick.screenshotkit.PhoneTab
import app.fieldtick.screenshotkit.ReadmeShots
import app.fieldtick.screenshotkit.readmePhone
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** README screenshot of Detector details with the firmware card (run by `./gradlew readmeScreenshots`). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = ReadmeShots.PHONE)
class DetectorInfoReadmeShots {
    @get:Rule val compose = createComposeRule()

    @Test fun details() = compose.readmePhone("phone_detector_details_dark", PhoneTab.SETTINGS, dark = true) {
        DetectorInfoScreen(
            DetectorInfoUiState(diagnostics = Samples.rc110, officialAppInstalled = true, experimentalAvailable = true),
            NoDetectorInfoActions,
        )
    }
}
