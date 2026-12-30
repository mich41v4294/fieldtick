package app.fieldtick.designsystem

import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h700dp-xxhdpi")
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
class FtModalSheetTest {
    @get:Rule val rule = createComposeRule()

    @Test fun showsTitleAndContent() {
        rule.setContent { FieldTickTheme { FtModalSheet(onDismissRequest = {}, title = "Pick a unit") { Text("Body") } } }
        rule.waitForIdle()
        rule.onNodeWithText("Pick a unit").assertExists()
        rule.onNodeWithText("Body").assertExists()
    }

    @Test fun handleSharesTheMapSheetLabelAndDismisses() {
        var dismissed = false
        rule.setContent { FieldTickTheme { FtModalSheet(onDismissRequest = { dismissed = true }) { Text("Body") } } }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Pull down to close").performTouchInput { click() }
        rule.waitForIdle()
        assert(dismissed)
    }

    @Test fun handleExposesExactlyOneClickableNode() {
        rule.setContent { FieldTickTheme { FtModalSheet(onDismissRequest = {}) { Text("Body") } } }
        rule.waitForIdle()
        val handle = rule.onNodeWithContentDescription("Pull down to close").getBoundsInRoot()
        val sameBounds = rule.onAllNodes(hasClickAction(), useUnmergedTree = true)
        // Material's wrapper is the only clickable node at the handle's bounds (no inner duplicate)
        val count = (0 until sameBounds.fetchSemanticsNodes().size).count {
            val n = sameBounds[it].getBoundsInRoot()
            n.left == handle.left && n.top == handle.top && n.right == handle.right && n.bottom == handle.bottom
        }
        assert(count == 1) { "clickable nodes at handle bounds: $count" }
    }
}
