package app.fieldtick.designsystem

import androidx.compose.material3.Text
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

private const val TALL = "w412dp-h3400dp-xhdpi"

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

    @Test fun cards_light() = shoot("cards_light", 6)
    @Test fun cards_dark() = shoot("cards_dark", 6, dark)
    @Test fun cards_sunlight() = shoot("cards_sunlight", 6, DisplayConfig(dynamicColor = false, sunlightMode = true))
    @Test fun cards_largefont() = shoot("cards_largefont", 6, fontScale = 2f)

    @Test fun controls_light() = shoot("controls_light", 7)
    @Test fun controls_dark() = shoot("controls_dark", 7, dark)
    @Test fun controls_largefont() = shoot("controls_largefont", 7, fontScale = 1.6f)
    @Test fun controls_glove() = shoot("controls_glove", 7, DisplayConfig(dynamicColor = false, gloveMode = true))
    @Test fun controls_sunlight() = shoot("controls_sunlight", 7, DisplayConfig(dynamicColor = false, sunlightMode = true))


    @Config(qualifiers = "cs-$TALL")
    @Test fun rows_cs() = shoot("rows_cs", 0)

    @Test fun sheets_light() = shoot("sheets_light", 5)
    @Test fun sheets_dark() = shoot("sheets_dark", 5, dark)
    @Test fun charts_light() = shoot("charts_light", 8)
    @Test fun charts_dark() = shoot("charts_dark", 8, dark)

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

    private fun shootContent(name: String, display: DisplayConfig, content: @Composable () -> Unit) {
        rule.setContent { FieldTickTheme(display = display, darkTheme = display.appearance == AppearanceMode.DARK, content = content) }
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("build/outputs/roborazzi/ft_$name.png")
    }

    @Composable
    private fun SampleDialog() = FtAlertDialog(
        onDismissRequest = {}, title = "Delete this find?", message = "The find is removed from the group too. This cannot be undone.",
        confirmLabel = "Delete", onConfirm = {}, dismissLabel = "Cancel", destructive = true,
    )

    @Composable
    private fun SampleSheet() = FtModalSheet(onDismissRequest = {}, title = "Pick a unit") {
        Text("µSv/h")
        Text("nSv/h")
    }

    @Test fun dialog_light() = shootContent("dialog_light", DisplayConfig(dynamicColor = false)) { SampleDialog() }
    @Test fun dialog_dark() = shootContent("dialog_dark", dark) { SampleDialog() }
    @Test fun modal_sheet_light() = shootContent("modal_sheet_light", DisplayConfig(dynamicColor = false)) { SampleSheet() }
    @Test fun modal_sheet_dark() = shootContent("modal_sheet_dark", dark) { SampleSheet() }

    @Test fun rows_largefont() = shoot("rows_largefont", 0, fontScale = 1.6f)
    @Test fun rows_font200() = shoot("rows_font200", 0, fontScale = 2f)
    @Test fun feedback_largefont() = shoot("feedback_largefont", 1, fontScale = 1.6f)
    @Test fun rows_glove() = shoot("rows_glove", 0, DisplayConfig(dynamicColor = false, gloveMode = true))
    @Test fun rows_sunlight() = shoot("rows_sunlight", 0, DisplayConfig(dynamicColor = false, sunlightMode = true))
    // Pages 2 buttons, 3 labels and misc, 4 tokens: light, dark, sunlight, glove, large font.
    @Test fun buttons_light() = shoot("buttons_light", 2)
    @Test fun buttons_dark() = shoot("buttons_dark", 2, dark)
    @Test fun buttons_sunlight() = shoot("buttons_sunlight", 2, DisplayConfig(dynamicColor = false, sunlightMode = true))
    @Test fun buttons_glove() = shoot("buttons_glove", 2, DisplayConfig(dynamicColor = false, gloveMode = true))
    @Test fun buttons_largefont() = shoot("buttons_largefont", 2, fontScale = 1.6f)
    @Test fun misc_light() = shoot("misc_light", 3)
    @Test fun misc_dark() = shoot("misc_dark", 3, dark)
    @Test fun misc_sunlight() = shoot("misc_sunlight", 3, DisplayConfig(dynamicColor = false, sunlightMode = true))
    @Test fun misc_glove() = shoot("misc_glove", 3, DisplayConfig(dynamicColor = false, gloveMode = true))
    @Test fun misc_largefont() = shoot("misc_largefont", 3, fontScale = 1.6f)
    // Tiles, action row and avatars at the largest system font.
    @Test fun misc_font200() = shoot("misc_font200", 3, fontScale = 2f)
    @Test fun tokens_light() = shoot("tokens_light", 4)
    @Test fun tokens_dark() = shoot("tokens_dark", 4, dark)
    @Test fun tokens_sunlight() = shoot("tokens_sunlight", 4, DisplayConfig(dynamicColor = false, sunlightMode = true))
    @Test fun tokens_largefont() = shoot("tokens_largefont", 4, fontScale = 1.6f)

    @Config(qualifiers = "cs-$TALL")
    @Test fun misc_cs() = shoot("misc_cs", 3)

    @Test fun feedback_sunlight() = shoot("feedback_sunlight", 1, DisplayConfig(dynamicColor = false, sunlightMode = true))
}
