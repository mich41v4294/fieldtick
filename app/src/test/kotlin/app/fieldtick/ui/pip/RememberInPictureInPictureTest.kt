package app.fieldtick.ui.pip

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** [rememberInPictureInPicture] follows the hosting activity's picture-in-picture mode changes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RememberInPictureInPictureTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun show() {
        compose.setContent { Text(if (rememberInPictureInPicture()) "small window" else "full screen") }
        compose.waitForIdle()
    }

    private fun modeChanged(inPip: Boolean) {
        compose.runOnUiThread {
            val config = Configuration(compose.activity.resources.configuration)
            compose.activity.onPictureInPictureModeChanged(inPip, config)
        }
        compose.waitForIdle()
    }

    @Test fun `starts full screen`() {
        show()
        compose.onNodeWithText("full screen").assertExists()
    }

    @Test fun `flips when the activity enters and leaves picture-in-picture`() {
        show()
        modeChanged(true)
        compose.onNodeWithText("small window").assertExists()
        modeChanged(false)
        compose.onNodeWithText("full screen").assertExists()
        modeChanged(true)
        compose.onNodeWithText("small window").assertExists()
    }

    @Test fun `stops listening when it leaves the composition`() {
        val state = androidx.compose.runtime.mutableStateOf(true)
        compose.setContent { if (state.value) Text(if (rememberInPictureInPicture()) "small window" else "full screen") }
        compose.waitForIdle()
        compose.runOnIdle { state.value = false }
        compose.waitForIdle()
        // No listener left behind: a later change reaches nobody and nothing crashes.
        modeChanged(true)
        compose.onNodeWithText("small window").assertDoesNotExist()
        compose.runOnIdle { state.value = true }
        compose.waitForIdle()
        // Composed again: starts from the activity's own mode (full screen here) and listens again.
        compose.onNodeWithText("full screen").assertExists()
        modeChanged(true)
        compose.onNodeWithText("small window").assertExists()
    }
}
