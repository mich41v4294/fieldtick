package app.fieldtick.ui.permissions

import android.graphics.Bitmap
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.model.DisplayConfig
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Starting or joining an outing asks for Nearby and, the first time, for notifications too (friends' finds and alarms arrive as
 * notifications; GroupRoutes `rememberNearbyPermissionRequest`). The explanation sheet lists both before Android asks.
 * Renders go to `build/group-fix-r1/` (no goldens).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class GroupPermissionSheetTest {
    @get:Rule val compose = createComposeRule()

    private var outcome: PermissionOutcome? = null

    private fun show(dark: Boolean = false) {
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = dark, colorScheme = if (dark) FieldTickPalettes.dark else FieldTickPalettes.light) {
                val gate = rememberPermissionGate()
                LaunchedEffect(Unit) { gate.ask(JitFeature.NEARBY, JitFeature.NOTIFICATIONS) { outcome = it } }
            }
        }
        compose.waitForIdle()
    }

    private fun save(name: String) {
        // The sheet is a window of its own: its scrolling column is captured.
        compose.mainClock.advanceTimeBy(2_000)
        val bmp = compose.onNode(hasScrollAction()).captureToImage().asAndroidBitmap()
        val dir = File("build/group-fix-r1").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun nearbyAndNotificationsAreExplainedTogether() {
        // Never asked before: the outing offers notifications with Nearby (never again after a plain "no").
        assertThat(PermissionLogic.status(JitFeature.NOTIFICATIONS, 35, object : PermissionProbe {
            override fun granted(permission: String) = false
            override fun asked(permission: String) = false
            override fun rationaleAllowed(permission: String) = false
        })).isEqualTo(PermissionStatus.NOT_ASKED)
        show()
        compose.onNodeWithText("Why FieldTick is asking").assertExists()
        compose.onNodeWithText("Nearby devices").assertExists()
        compose.onNodeWithText("Notifications").assertExists()
        compose.onNodeWithText("friends\u2019 finds and alarms", substring = true).assertExists()
        compose.onNodeWithText("Continue").performScrollTo().assertExists()
        save("outing_permissions_light")
        compose.onNodeWithText("Not now").performScrollTo().performClick()
        compose.waitForIdle()
        assertThat(outcome).isNotNull()
        assertThat(outcome!!.has(JitFeature.NEARBY)).isFalse()
        compose.onNodeWithText("Why FieldTick is asking").assertDoesNotExist()
    }

    @Test fun czechDarkLargeFont() {
        RuntimeEnvironment.setQualifiers("+cs"); RuntimeEnvironment.setQualifiers("+night")
        RuntimeEnvironment.setFontScale(1.5f)
        show(dark = true)
        compose.onNodeWithText("Proč se FieldTick ptá").assertExists()
        compose.onNodeWithText("Oznámení").assertExists()
        save("outing_permissions_cs_dark_font15")
    }
}
