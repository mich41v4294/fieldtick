package app.fieldtick.designsystem

import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The jargon info icon: announced with the term, opens a short explanation, closes again. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h700dp-xxhdpi")
class FtInfoButtonTest {
    @get:Rule val rule = createComposeRule()

    private fun show() = rule.setContent { FieldTickTheme { FtInfoButton("Residual", "How far a peak ends up from the fit.") } }

    @Test fun opensTheExplanationAndClosesIt() {
        show()
        rule.onNodeWithText("How far a peak ends up from the fit.").assertDoesNotExist()
        rule.onNodeWithContentDescription("What does “Residual” mean?").performClick()
        rule.onNodeWithText("How far a peak ends up from the fit.").assertExists()
        rule.onNodeWithText("Residual").assertExists() // the dialog title
        rule.onNodeWithText("Close").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("How far a peak ends up from the fit.").assertDoesNotExist()
    }

    @Test @Config(sdk = [35], qualifiers = "cs-w360dp-h700dp-xxhdpi")
    fun czechLabels() {
        show()
        rule.onNodeWithContentDescription("Co znamená „Residual“?").performClick()
        rule.onNodeWithText("Zavřít").assertExists()
        val dir = java.io.File(System.getenv("AUDIT_DIR") ?: "build/auditshots").also { it.mkdirs() }
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        java.io.File(dir, "info_dialog_cs.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }
}
