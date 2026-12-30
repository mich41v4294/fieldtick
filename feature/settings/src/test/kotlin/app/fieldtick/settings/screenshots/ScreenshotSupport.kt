package app.fieldtick.settings.screenshots

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onRoot
import app.fieldtick.settings.components.SettingsPreviewTheme
import app.fieldtick.settings.ui.LocalNowWallMs
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import java.util.TimeZone

/** Pinned "now" for reproducible relative times: 2026-12-23 14:00 UTC. */
const val NOW = 1_798_034_400_000L

/** Curated reference screenshots live here (committed); everything else goes to build/outputs. */
const val CURATED_DIR = "screenshots"

fun ComposeContentTestRule.shoot(
    name: String,
    curated: Boolean = false,
    dark: Boolean = false,
    sunlight: Boolean = false,
    glove: Boolean = false,
    fontScale: Float? = null,
    dialog: Boolean = false,
    /** False when [before] leaves something that never idles under Robolectric (a dialog's text-selection handles). */
    idleAfterBefore: Boolean = true,
    before: ComposeContentTestRule.() -> Unit = {},
    content: @Composable () -> Unit,
) {
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    // Dialogs and sheets are their own windows and ignore a LocalDensity override: scale the real configuration too.
    if (fontScale != null) org.robolectric.RuntimeEnvironment.setFontScale(fontScale)
    setContent {
        SettingsPreviewTheme(dark = dark, sunlight = sunlight, glove = glove, fontScale = fontScale) {
            CompositionLocalProvider(LocalNowWallMs provides NOW, content = content)
        }
    }
    waitForIdle()
    before()
    if (idleAfterBefore) waitForIdle()
    val options = RoborazziOptions(recordOptions = RoborazziOptions.RecordOptions(resizeScale = if (curated) 0.5 else 1.0))
    val path = if (curated) "$CURATED_DIR/$name.png" else "build/outputs/roborazzi/$name.png"
    if (dialog) captureScreenRoboImage(path, roborazziOptions = options)
    else onRoot().captureRoboImage(path, roborazziOptions = options)
}
