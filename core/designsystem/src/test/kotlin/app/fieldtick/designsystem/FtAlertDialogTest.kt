package app.fieldtick.designsystem

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h700dp-xxhdpi")
class FtAlertDialogTest {
    @get:Rule val rule = createComposeRule()

    @Test fun confirmAndDismissButtonsFireTheirCallbacks() {
        var confirmed = 0
        var dismissed = 0
        rule.setContent {
            FieldTickTheme {
                FtAlertDialog(
                    onDismissRequest = {}, title = "Delete find?", message = "This cannot be undone.",
                    confirmLabel = "Delete", onConfirm = { confirmed++ }, dismissLabel = "Cancel", onDismiss = { dismissed++ }, destructive = true,
                )
            }
        }
        rule.onNodeWithText("Delete find?").assertExists()
        rule.onNodeWithText("This cannot be undone.").assertExists()
        rule.onNodeWithText("Cancel").performClick()
        rule.onNodeWithText("Delete").performClick()
        assertThat(dismissed).isEqualTo(1)
        assertThat(confirmed).isEqualTo(1)
    }

    @Test fun disabledConfirmDoesNotFire() {
        rule.setContent {
            FieldTickTheme { FtAlertDialog(onDismissRequest = {}, title = "Name", confirmLabel = "Save", onConfirm = {}, confirmEnabled = false) }
        }
        rule.onNodeWithText("Save").assertIsNotEnabled()
    }

    @Test fun slotOverloadShowsContent() {
        rule.setContent {
            FieldTickTheme {
                FtAlertDialog(onDismissRequest = {}, confirmButton = { FtDialogConfirmButton(onClick = {}) { androidx.compose.material3.Text("OK") } },
                    text = { androidx.compose.material3.Text("Custom body") })
            }
        }
        rule.onNodeWithText("Custom body").assertExists()
    }
}
