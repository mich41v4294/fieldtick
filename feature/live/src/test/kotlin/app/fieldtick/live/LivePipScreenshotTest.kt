package app.fieldtick.live

import android.content.res.Resources
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.HeroValue
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The picture-in-picture window ([LivePip]) at the sizes the system gives it: the smallest 4:3 window (144 × 108 dp, no
 * chart), a typical one (240 × 180 dp) and a window the user enlarged (320 × 240 dp, with the footer). Images land in
 * `feature/live/build/outputs/roborazzi/` like the rest of the Live catalogue.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w240dp-h180dp-xxhdpi")
class LivePipScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun shoot(name: String, buildState: (Resources) -> LiveUiState, dark: Boolean = false, qualifiers: String? = null) {
        qualifiers?.let { RuntimeEnvironment.setQualifiers(it) }
        if (dark) RuntimeEnvironment.setQualifiers("+night")
        val state = buildState(RuntimeEnvironment.getApplication().resources)
        compose.setContent {
            FieldTickTheme(
                display = state.display,
                darkTheme = dark,
                colorScheme = if (state.display.sunlightMode) null else if (dark) FieldTickPalettes.dark else FieldTickPalettes.light,
            ) {
                LivePip(state)
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }

    @Test fun calm() = shoot("live_pip_calm", { LiveSamples.calm() })
    @Test fun calmDark() = shoot("live_pip_calm_dark", { LiveSamples.calm() }, dark = true)
    @Test fun cpsHero() = shoot("live_pip_cps_hero", { LiveSamples.calm(DisplayConfig(hero = HeroValue.CPS)) })
    @Test fun notice() = shoot("live_pip_notice", { LiveSamples.notice(it) })
    @Test fun danger() = shoot("live_pip_danger", { LiveSamples.extreme(it) })
    @Test fun connectionLost() = shoot("live_pip_connection_lost", { LiveSamples.connectionLost(it) })
    @Test fun reconnecting() = shoot("live_pip_reconnecting", { LiveSamples.reconnecting() })
    @Test fun sunlight() = shoot("live_pip_sunlight", { LiveSamples.notice(it, DisplayConfig(sunlightMode = true)) })
    @Test fun smallest() = shoot("live_pip_smallest", { LiveSamples.calm() }, qualifiers = "w144dp-h108dp-xxhdpi")
    @Test fun smallestDanger() = shoot("live_pip_smallest_danger", { LiveSamples.extreme(it) }, qualifiers = "w144dp-h108dp-xxhdpi")
    @Test fun enlarged() = shoot("live_pip_enlarged", { LiveSamples.notice(it) }, qualifiers = "w320dp-h240dp-xxhdpi")
    @Test fun enlargedCs() = shoot("live_pip_enlarged_cs", { LiveSamples.notice(it) }, qualifiers = "cs-w320dp-h240dp-xxhdpi")
    @Test fun enlargedSk() = shoot("live_pip_enlarged_sk", { LiveSamples.danger(it) }, qualifiers = "sk-w320dp-h240dp-xxhdpi")

    @Test fun `the footer shows cps and the session dose once the window is tall enough`() {
        RuntimeEnvironment.setQualifiers("w320dp-h240dp-xxhdpi")
        val state = LiveSamples.calm()
        compose.setContent { FieldTickTheme(display = state.display, colorScheme = FieldTickPalettes.light) { LivePip(state) } }
        compose.onNodeWithText("Dose", substring = true).assertExists()
        compose.onNodeWithText("cps", substring = true).assertExists()
    }

    @Test fun `the smallest window keeps the value and drops the footer`() {
        RuntimeEnvironment.setQualifiers("w144dp-h108dp-xxhdpi")
        val state = LiveSamples.calm()
        compose.setContent { FieldTickTheme(display = state.display, colorScheme = FieldTickPalettes.light) { LivePip(state) } }
        compose.onNodeWithText("Sv/h", substring = true).assertExists()
        compose.onNodeWithText("Dose", substring = true).assertDoesNotExist()
    }
}
