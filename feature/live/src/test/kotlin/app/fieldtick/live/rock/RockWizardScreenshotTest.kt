package app.fieldtick.live.rock

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.expressiveLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import app.fieldtick.model.DisplayConfig
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Screenshots of the standard rock measurement wizard and the help screen (`build/outputs/roborazzi/rock_*.png`). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w400dp-h880dp-xxhdpi")
class RockWizardScreenshotTest {
    @get:Rule val compose = createComposeRule()

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    private fun shoot(name: String, dark: Boolean = true, qualifiers: String? = null, content: @Composable () -> Unit) {
        qualifiers?.let { RuntimeEnvironment.setQualifiers(it) }
        if (dark) RuntimeEnvironment.setQualifiers("+night")
        compose.mainClock.autoAdvance = false
        compose.setContent {
            // The app's dark theme keeps a black background.
            val scheme = if (dark) darkColorScheme(background = Color.Black, surface = Color.Black) else expressiveLightColorScheme()
            MaterialExpressiveTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive()) {
                Surface(Modifier.fillMaxSize()) { content() }
            }
        }
        compose.mainClock.advanceTimeBy(1_500)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }

    private fun wizard(name: String, state: RockWizardUiState, dark: Boolean = true, qualifiers: String? = null) =
        shoot(name, dark, qualifiers) { RockWizardScreen(state, object : RockWizardActions {}) }

    @Test fun prepare() = wizard("rock_1_prepare", RockWizardSamples.prepare())
    @Test fun prepareLight() = wizard("rock_1_prepare_light", RockWizardSamples.prepareDone(), dark = false)
    @Test fun prepareOutcrop() = wizard("rock_1_prepare_outcrop", RockWizardSamples.prepareOutcrop())
    @Test fun prepareGlove() = wizard("rock_1_prepare_glove", RockWizardSamples.prepare(DisplayConfig(gloveMode = true)))
    @Test fun backgroundStale() = wizard("rock_2_background_stale", RockWizardSamples.backgroundStale())
    @Test fun backgroundCapturing() = wizard("rock_2_background_capturing", RockWizardSamples.backgroundCapturing())
    @Test fun backgroundOk() = wizard("rock_2_background_ok", RockWizardSamples.backgroundOk())
    @Test fun search() = wizard("rock_3_search", RockWizardSamples.search())
    @Test fun measuring() = wizard("rock_4_measuring", RockWizardSamples.measuring())
    @Test fun extending() = wizard("rock_4_extending", RockWizardSamples.extending())
    @Test fun result() = wizard("rock_5_result", RockWizardSamples.result())
    @Test fun resultGlove() = wizard("rock_5_result_glove", RockWizardSamples.result(DisplayConfig(gloveMode = true)))
    @Test fun resultNonStandard() = wizard("rock_5_result_non_standard", RockWizardSamples.resultNonStandard())
    @Test fun prepareSk() = wizard("rock_1_prepare_sk", RockWizardSamples.prepare(), qualifiers = "sk-w360dp-h800dp-xxhdpi")
    @Test fun searchCs() = wizard("rock_3_search_cs", RockWizardSamples.search(), qualifiers = "cs-w360dp-h800dp-xxhdpi")
    @Test fun resultSk() = wizard("rock_5_result_sk", RockWizardSamples.resultNonStandard(), qualifiers = "sk-w360dp-h800dp-xxhdpi")
    @Test fun resultCzech() = wizard("rock_5_result_cs", RockWizardSamples.resultNonStandard(), qualifiers = "+cs")
    @Test fun help() = shoot("rock_help") { RockHelpScreen(onBack = {}, onStart = {}) }
    @Test fun helpLight() = shoot("rock_help_light", dark = false) { RockHelpScreen(onBack = {}, onStart = {}) }
    @Test fun helpSlovak() = shoot("rock_help_sk", qualifiers = "+sk") { RockHelpScreen(onBack = {}) }
}
