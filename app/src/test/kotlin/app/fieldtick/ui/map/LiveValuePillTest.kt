package app.fieldtick.ui.map

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DisplayConfig
import com.github.takahirom.roborazzi.captureRoboImage
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Map's live dose chip: one spoken description (value, level, recording) and a render at font scale 1.0 / 2.0. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h300dp-xxhdpi")
class LiveValuePillTest {
    @get:Rule val compose = createComposeRule()

    private fun show(state: MapUiState, font: Float, name: String) {
        RuntimeEnvironment.setFontScale(font)
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = false, colorScheme = FieldTickPalettes.light) {
                Box(Modifier.background(Color(0xFFE8EBD9)).padding(16.dp)) { LiveValuePill(state) }
            }
        }
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/map_live_pill_$name.png")
    }

    private val recording = MapUiState(liveDoseRateMicroSvH = 0.38, liveLevel = AlarmLevel.NONE, recording = true, surveying = true)

    @Test fun describesValueLevelAndRecording() {
        show(recording, 1f, "font100")
        val d = compose.onNodeWithContentDescription("0.38", substring = true).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].also { assertThat(it).hasSize(1) }.single()
        assertThat(d).contains("μSv/h")
        assertThat(d.split(",").size).isAtLeast(3) // value, level, recording
    }

    @Test fun staysOneChipAtFontScale2() {
        show(recording.copy(liveLevel = AlarmLevel.WARNING), 2f, "font200")
        compose.onNodeWithContentDescription("0.38", substring = true).assertExists()
    }
}
