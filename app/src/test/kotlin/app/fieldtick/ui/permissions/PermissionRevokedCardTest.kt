package app.fieldtick.ui.permissions

import android.app.Application
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import app.fieldtick.designsystem.FieldTickTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The folded Live notice for a permission that was turned off. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h500dp-xxhdpi")
class PermissionRevokedCardTest {
    @get:Rule val rule = createComposeRule()

    private fun shot(name: String) {
        val dir = java.io.File(System.getenv("AUDIT_DIR") ?: "build/auditshots").also { it.mkdirs() }
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        java.io.File(dir, "revoked_$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun locationNoticeNamesWhatNeedsItAndFixAsks() {
        var fixed = 0
        var dismissed = 0
        rule.setContent {
            FieldTickTheme { PermissionRevokedCard(listOf(JitFeature.LOCATION), surveyRunning = false, onFix = { fixed++ }, onDismiss = { dismissed++ }) }
        }
        rule.onNodeWithText("Location access was turned off. Recording needs it.").assertExists()
        shot("location")
        rule.onNodeWithText("Fix").performClick()
        assertThat(fixed).isEqualTo(1)
        assertThat(dismissed).isEqualTo(0)
    }

    @Test fun aRunningSurveySaysItKeepsRecordingWithoutPositions() {
        rule.setContent { FieldTickTheme { PermissionRevokedCard(listOf(JitFeature.LOCATION), surveyRunning = true, onFix = {}, onDismiss = {}) } }
        rule.onNodeWithText("Location access was turned off. The survey keeps recording, but without positions.").assertExists()
    }

    @Test fun severalRevokedAreOneNoticeThatNamesThem() {
        rule.setContent {
            FieldTickTheme { PermissionRevokedCard(listOf(JitFeature.LOCATION, JitFeature.NOTIFICATIONS), surveyRunning = false, onFix = {}, onDismiss = {}) }
        }
        rule.onNodeWithText("These were turned off: Location, Notifications.", substring = true).assertExists()
        shot("several")
    }

    @Test @Config(sdk = [35], application = Application::class, qualifiers = "cs-w360dp-h500dp-night-xxhdpi")
    fun czechDark() {
        rule.setContent { FieldTickTheme(darkTheme = true) { PermissionRevokedCard(listOf(JitFeature.LOCATION), surveyRunning = false, onFix = {}, onDismiss = {}) } }
        rule.onNodeWithText("Přístup k poloze byl vypnut. Záznam ho potřebuje.").assertExists()
        shot("location_cs_dark")
    }
}
