package app.fieldtick.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import com.github.takahirom.roborazzi.captureRoboImage
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The shared snackbar host: the action moves under the text at large font scales and the text keeps whole words. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h700dp-xxhdpi")
class FtSnackbarTest {
    @get:Rule val rule = createComposeRule()

    private val message = "A survey is running, so the alarms cannot be tested now"

    private fun shoot(name: String, fontScale: Float, dark: Boolean = false) {
        rule.setContent {
            FieldTickTheme(darkTheme = dark) {
                val d = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) {
                    val host = remember { SnackbarHostState() }
                    LaunchedEffect(Unit) { host.showSnackbar(message, "Stop survey", duration = SnackbarDuration.Indefinite) }
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Box(Modifier.fillMaxSize()) { FtSnackbarHost(host, Modifier.align(Alignment.BottomCenter)) }
                    }
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText(message).assertIsDisplayed()
        rule.onNodeWithText("Stop survey").assertIsDisplayed()
        rule.onRoot().captureRoboImage("build/outputs/roborazzi/ft_snackbar_$name.png")
    }

    @Test fun normal() = shoot("100", 1f)
    @Test fun large() = shoot("150_dark", 1.5f, dark = true)
    @Test fun huge() = shoot("200", 2f)

    /** The content-style overload: a bar composed directly into the tree (no host) with a custom action row. */
    private fun shootContent(name: String, fontScale: Float) {
        rule.setContent {
            FieldTickTheme {
                val d = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                            FtSnackbar(action = { Text("Stop survey") }) { Text(message) }
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText(message).assertIsDisplayed()
        rule.onNodeWithText("Stop survey").assertIsDisplayed()
        rule.onRoot().captureRoboImage("build/outputs/roborazzi/ft_snackbar_content_$name.png")
    }

    @Test fun contentStyle() = shootContent("100", 1f)
    @Test fun contentStyleStacksAtLargeFont() = shootContent("150", 1.5f)

    @Test fun actionStacksFromOnePointOneFive() {
        assertThat(1.15f > SNACKBAR_STACK_FONT_SCALE).isFalse()
        assertThat(1.3f > SNACKBAR_STACK_FONT_SCALE).isTrue()
    }

    @Test fun capLimitsFontScale() {
        assertThat(cappedFontScale(2f, 1.15f)).isEqualTo(1.15f)
        assertThat(cappedFontScale(1f, 1.15f)).isEqualTo(1f)
    }
}
