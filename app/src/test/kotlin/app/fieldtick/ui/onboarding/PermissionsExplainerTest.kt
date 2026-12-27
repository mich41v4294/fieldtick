package app.fieldtick.ui.onboarding

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The onboarding permission page only explains: it lists every permission and never makes a system request. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class PermissionsExplainerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `lists what may be asked, and asks for nothing`() {
        var continued = 0
        compose.setContent {
            FieldTickTheme(colorScheme = FieldTickPalettes.light) { PermissionsExplainerScreen(onContinue = { continued++ }, onBack = {}) }
        }
        compose.waitForIdle()
        compose.onNodeWithText("What FieldTick may ask for, and why").assertExists()
        compose.onNodeWithText("Bluetooth").assertExists()
        compose.onNodeWithText("Location").assertExists()
        compose.onNodeWithText("Notifications").assertExists()
        compose.onNodeWithText("Microphone").assertExists()
        compose.onNodeWithText("Camera").assertExists()
        compose.onNodeWithText("Continue").performClick()
        compose.waitForIdle()
        assertThat(continued).isEqualTo(1)
        assertThat(shadowOf(compose.activity).lastRequestedPermission).isNull()
    }
}
