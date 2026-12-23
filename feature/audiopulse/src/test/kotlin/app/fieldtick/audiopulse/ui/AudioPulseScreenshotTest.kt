package app.fieldtick.audiopulse.ui

import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import app.fieldtick.settings.components.SettingsPreviewTheme
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val TALL = "w400dp-h2600dp-xhdpi"
private const val PHONE = "w412dp-h915dp-xhdpi"

/**
 * Screenshots of the audio-input setup screen, from the real DSP on synthetic signals. Record with
 * `./gradlew :feature:audiopulse:testDebugUnitTest -Proborazzi.test.record=true`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TALL)
class AudioPulseScreenshotTest {
    @get:Rule val rule = createComposeRule()

    private fun shoot(name: String, state: AudioPulseSetupUiState, curated: Boolean = true, dark: Boolean = false, glove: Boolean = false) {
        rule.setContent { SettingsPreviewTheme(dark = dark, glove = glove) { AudioPulseSetupScreen(state, NoAudioPulseSetupActions) } }
        rule.waitForIdle()
        val path = if (curated) "screenshots/$name.png" else "build/outputs/roborazzi/$name.png"
        rule.onRoot().captureRoboImage(path, roborazziOptions = RoborazziOptions(recordOptions = RoborazziOptions.RecordOptions(resizeScale = if (curated) 0.5 else 1.0)))
    }

    @Test fun wired_en() = shoot("audiopulse_wired_en", Samples.wired)

    @Config(qualifiers = "cs-$TALL")
    @Test fun acoustic_cs() = shoot("audiopulse_acoustic_cs", Samples.acoustic)

    @Config(qualifiers = "sk-$TALL")
    @Test fun spectrum_sk() = shoot("audiopulse_spectrum_sk", Samples.spectrum)

    @Test fun calibrated_en() = shoot("audiopulse_calibrated_en", Samples.calibrated)

    @Config(qualifiers = PHONE)
    @Test fun permission_en() = shoot("audiopulse_permission_en", Samples.permission)

    @Test fun calibrating_dark_glove() = shoot("audiopulse_calibrating_dark_glove", Samples.calibrating, dark = true, glove = true)

    @Config(qualifiers = PHONE)
    @Test fun silent_en() = shoot("audiopulse_silent_en", Samples.silent, curated = false)
}
