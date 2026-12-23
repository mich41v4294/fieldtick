package app.fieldtick.detectorinfo.screenshots

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.fieldtick.detectorinfo.DetectorInfoScreen
import app.fieldtick.detectorinfo.DetectorInfoUiState
import app.fieldtick.detectorinfo.NoDetectorInfoActions
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val LONG = "w412dp-h4200dp-xhdpi"
private const val PHONE = "w412dp-h915dp-xhdpi"

/**
 * Screenshots of the Detector details screen. Record with
 * `./gradlew :feature:detectorinfo:testDebugUnitTest -Proborazzi.test.record=true`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = LONG)
class DetectorInfoScreenshotTest {
    @get:Rule val rule = createComposeRule()

    private val full = DetectorInfoUiState(diagnostics = Samples.rc110, officialAppInstalled = true, experimentalAvailable = true)

    @Test fun full_en() = rule.shoot("detectorinfo_full_en", curated = true) { DetectorInfoScreen(full, NoDetectorInfoActions) }

    @Config(qualifiers = "cs-$LONG")
    @Test fun full_cs() = rule.shoot("detectorinfo_full_cs", curated = true) { DetectorInfoScreen(full, NoDetectorInfoActions) }

    @Config(qualifiers = "sk-$LONG")
    @Test fun full_sk() = rule.shoot("detectorinfo_full_sk") { DetectorInfoScreen(full, NoDetectorInfoActions) }

    @Config(qualifiers = PHONE)
    @Test fun top_dark() = rule.shoot("detectorinfo_top_dark", curated = true, dark = true) { DetectorInfoScreen(full, NoDetectorInfoActions) }

    @Config(qualifiers = PHONE)
    @Test fun old_firmware() = rule.shoot("detectorinfo_old_firmware", curated = true) {
        DetectorInfoScreen(DetectorInfoUiState(diagnostics = Samples.rc110Old, officialAppInstalled = false), NoDetectorInfoActions)
    }

    @Config(qualifiers = PHONE)
    @Test fun handoff_dialog() = rule.shoot("detectorinfo_handoff_dialog", curated = true, dialog = true, before = {
        onNodeWithText("Update with the official app").performClick()
    }) { DetectorInfoScreen(full, NoDetectorInfoActions) }

    @Test fun registers_search() = rule.shoot("detectorinfo_registers_search", curated = true) {
        DetectorInfoScreen(full.copy(registerQuery = "temp"), NoDetectorInfoActions)
    }

    @Test fun simulated_experimental() = rule.shoot("detectorinfo_simulated") {
        DetectorInfoScreen(DetectorInfoUiState(diagnostics = Samples.simulated, experimental = true, experimentalAvailable = true), NoDetectorInfoActions)
    }

    @Test fun catalog_fallback_with_errors() = rule.shoot("detectorinfo_catalog_errors") {
        DetectorInfoScreen(DetectorInfoUiState(diagnostics = Samples.catalogOnly, connected = false), NoDetectorInfoActions)
    }

    @Config(qualifiers = PHONE)
    @Test fun loading() = rule.shoot("detectorinfo_loading", curated = true) { DetectorInfoScreen(DetectorInfoUiState(loading = true), NoDetectorInfoActions) }

    @Config(qualifiers = PHONE)
    @Test fun disconnected() = rule.shoot("detectorinfo_disconnected") { DetectorInfoScreen(DetectorInfoUiState(connected = false), NoDetectorInfoActions) }
}
