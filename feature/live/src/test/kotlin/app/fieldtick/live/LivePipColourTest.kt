package app.fieldtick.live

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Regression for the picture-in-picture window's colour: it follows the Live hero (no data = connection lost, whatever
 * level was held over), so an old alarm level no longer colours the window while the link is reconnecting, and a lost
 * link colours it even when the held level is none.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w240dp-h180dp-xxhdpi")
class LivePipColourTest {
    @get:Rule val compose = createComposeRule()

    private var state by mutableStateOf<LiveUiState?>(null)

    private fun background(of: LiveUiState): Color {
        state = of
        compose.waitForIdle()
        val image = compose.onRoot().captureToImage().toPixelMap()
        return image[3, 3]
    }

    private fun setUp(first: LiveUiState) {
        state = first
        compose.setContent {
            FieldTickTheme(display = first.display, colorScheme = FieldTickPalettes.light) { state?.let { LivePip(it) } }
        }
        compose.waitForIdle()
    }

    @Test fun anOldAlarmLevelDoesNotColourTheWindowWhileReconnecting() {
        val res = RuntimeEnvironment.getApplication().resources
        setUp(LiveSamples.calm())
        val calm = background(LiveSamples.calm())
        val danger = background(LiveSamples.extreme(res))
        assertThat(danger).isNotEqualTo(calm)
        // Reconnecting (reading already stale) with the alarm level still held from before the drop: quiet window.
        val reconnecting = background(LiveSamples.reconnecting().copy(level = AlarmLevel.DANGER))
        assertThat(reconnecting).isEqualTo(calm)
    }

    @Test fun aLostLinkColoursTheWindowEvenWhenTheHeldLevelIsNone() {
        val res = RuntimeEnvironment.getApplication().resources
        setUp(LiveSamples.calm())
        val calm = background(LiveSamples.calm())
        val lost = background(LiveSamples.connectionLost(res))
        assertThat(lost).isNotEqualTo(calm)
        val noDataLevelNone = LiveSamples.connectionLost(res).let { it.copy(level = AlarmLevel.NONE, link = it.link.copy(state = LinkState.NO_DATA)) }
        assertThat(background(noDataLevelNone)).isEqualTo(lost)
    }
}
