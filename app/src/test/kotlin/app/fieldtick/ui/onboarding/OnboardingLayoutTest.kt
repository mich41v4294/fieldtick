package app.fieldtick.ui.onboarding

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.screenshotkit.STATUS_BAR_DP
import app.fieldtick.screenshotkit.SimulatedSystemBars
import app.fieldtick.settings.ui.WelcomeScreen
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The two full-screen hero steps of the first-run flow — the screen shown right after installation
 * ([WelcomeScreen]) and "Ready to go" ([ReadyScreen]) — draw edge-to-edge like the rest of the app
 * (`enableEdgeToEdge()` in MainActivity). Their content must start below the status bar / display
 * cutout, with the screen's own margin on top of that inset, never pressed against the top of the
 * window. Robolectric has no system bars, so the insets are simulated the way [StatusBarTest] does.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class OnboardingLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    /** Both heroes: top margin (48dp) + icon shape (112dp) + spacer before the title (32dp). */
    private val aboveTitleDp = 48 + 112 + 32

    @Test
    fun `welcome screen keeps its content below the status bar`() {
        compose.setContent {
            SimulatedSystemBars()
            FieldTickTheme(colorScheme = FieldTickPalettes.light) { WelcomeScreen(onNext = {}) }
        }
        compose.waitForIdle()
        assertTitleClearOfSystemBars("FieldTick")
    }

    @Test
    fun `ready screen keeps its content below the status bar`() {
        compose.setContent {
            SimulatedSystemBars()
            FieldTickTheme(colorScheme = FieldTickPalettes.light) {
                ReadyScreen(onFinish = {}, onTrySimulator = {}, onBack = {})
            }
        }
        compose.waitForIdle()
        assertTitleClearOfSystemBars("Ready to go")
    }

    /** The title must sit at least the simulated status bar plus the hero block below the top. */
    private fun assertTitleClearOfSystemBars(title: String) {
        val top = compose.onNodeWithText(title).fetchSemanticsNode().boundsInRoot.top
        val density = compose.activity.resources.displayMetrics.density
        val min = (STATUS_BAR_DP + aboveTitleDp) * density
        assertThat(top).isAtLeast(min.toInt())
    }
}