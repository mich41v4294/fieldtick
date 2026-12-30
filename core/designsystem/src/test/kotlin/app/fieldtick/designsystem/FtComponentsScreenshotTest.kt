package app.fieldtick.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import app.fieldtick.model.AppearanceMode
import app.fieldtick.model.DisplayConfig
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val TALL = "w412dp-h1700dp-xhdpi"

/**
 * Renders the shared component gallery in the variants that matter (light, dark, Czech, large font,
 * glove, sunlight). Images land in build/outputs/roborazzi/ft_*.png when run with
 * `-Proborazzi.test.record=true`; nothing is committed as a golden.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TALL)
class FtComponentsScreenshotTest {
    @get:Rule val rule = createComposeRule()

    private fun shoot(name: String, page: Int, display: DisplayConfig = DisplayConfig(dynamicColor = false), fontScale: Float = 1f) {
        rule.setContent {
            FieldTickTheme(display = display, darkTheme = display.appearance == AppearanceMode.DARK) {
                Scaled(fontScale) { FtGallery(page) }
            }
        }
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("build/outputs/roborazzi/ft_$name.png")
    }

    @Composable
    private fun Scaled(scale: Float, content: @Composable () -> Unit) {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, scale), content = content)
    }

    private val dark = DisplayConfig(dynamicColor = false, appearance = AppearanceMode.DARK)

    @Test fun rows_light() = shoot("rows_light", 0)
    @Test fun rows_dark() = shoot("rows_dark", 0, dark)
    @Test fun feedback_light() = shoot("feedback_light", 1)
    @Test fun feedback_dark() = shoot("feedback_dark", 1, dark)

    @Test fun controls_light() = shoot("controls_light", 3)
    @Test fun controls_dark() = shoot("controls_dark", 3, dark)
    @Test fun controls_largefont() = shoot("controls_largefont", 3, fontScale = 1.6f)
    @Test fun controls_glove() = shoot("controls_glove", 3, DisplayConfig(dynamicColor = false, gloveMode = true))
    @Test fun controls_sunlight() = shoot("controls_sunlight", 3, DisplayConfig(dynamicColor = false, sunlightMode = true))

    @Config(qualifiers = "cs-$TALL")
    @Test fun rows_cs() = shoot("rows_cs", 0)

    @Test fun sheets_light() = shoot("sheets_light", 2)
    @Test fun sheets_dark() = shoot("sheets_dark", 2, dark)

    @Config(qualifiers = "cs-w360dp-h700dp-xxhdpi")
    @Test fun dialog_destructive_cs() {
        rule.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false)) {
                FtAlertDialog(
                    onDismissRequest = {}, title = "Smazat nález?", message = "Nález se smaže i ze skupiny. Tuto akci nelze vrátit zpět.",
                    confirmLabel = "Smazat", onConfirm = {}, dismissLabel = "Zrušit", destructive = true,
                )
            }
        }
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("build/outputs/roborazzi/ft_dialog_destructive_cs.png")
    }

    @Test fun rows_largefont() = shoot("rows_largefont", 0, fontScale = 1.6f)
    @Test fun feedback_largefont() = shoot("feedback_largefont", 1, fontScale = 1.6f)
    @Test fun rows_glove() = shoot("rows_glove", 0, DisplayConfig(dynamicColor = false, gloveMode = true))
    @Test fun rows_sunlight() = shoot("rows_sunlight", 0, DisplayConfig(dynamicColor = false, sunlightMode = true))
    @Test fun feedback_sunlight() = shoot("feedback_sunlight", 1, DisplayConfig(dynamicColor = false, sunlightMode = true))
}
