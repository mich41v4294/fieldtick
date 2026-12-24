package app.fieldtick.ui.live

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FindSavedDialogTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun openAndUndoAreIndependentActions() {
        var opened = 0
        var undone = 0
        rule.setContent {
            MaterialTheme {
                FindSavedDialog(
                    message = "Find saved",
                    onOpen = { opened++ },
                    onUndo = { undone++ },
                    onDismiss = {},
                )
            }
        }
        rule.onNodeWithText("Open").performClick()
        rule.onNodeWithText("Undo").performClick()
        assertThat(opened).isEqualTo(1)
        assertThat(undone).isEqualTo(1)
    }
}
