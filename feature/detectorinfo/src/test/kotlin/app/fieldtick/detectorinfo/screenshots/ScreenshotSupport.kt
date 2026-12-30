package app.fieldtick.detectorinfo.screenshots

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onRoot
import app.fieldtick.designsystem.FieldTickPalettes
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import java.util.TimeZone

/** Curated reference screenshots live here (committed); everything else goes to build/outputs. */
const val CURATED_DIR = "screenshots"

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PreviewTheme(dark: Boolean, content: @Composable () -> Unit) {
    MaterialExpressiveTheme(
        colorScheme = if (dark) FieldTickPalettes.dark else FieldTickPalettes.light,
        motionScheme = MotionScheme.expressive(),
    ) {
        // The app draws every screen on the theme surface; without it a dark fixture would sit on the white test window.
        Surface(color = MaterialTheme.colorScheme.background, content = content)
    }
}

fun ComposeContentTestRule.shoot(
    name: String,
    curated: Boolean = false,
    dark: Boolean = false,
    dialog: Boolean = false,
    before: ComposeContentTestRule.() -> Unit = {},
    content: @Composable () -> Unit,
) {
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    setContent { PreviewTheme(dark, content) }
    waitForIdle()
    before()
    waitForIdle()
    val options = RoborazziOptions(recordOptions = RoborazziOptions.RecordOptions(resizeScale = if (curated) 0.5 else 1.0))
    val path = if (curated) "$CURATED_DIR/$name.png" else "build/outputs/roborazzi/$name.png"
    if (dialog) captureScreenRoboImage(path, roborazziOptions = options) else onRoot().captureRoboImage(path, roborazziOptions = options)
}
