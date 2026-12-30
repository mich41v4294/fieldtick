package app.fieldtick.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The shared map window: pull down / fling / close button dismiss it, a short drag does not, the map behind stays live. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h700dp-xxhdpi")
class FtMapSheetTest {
    @get:Rule val rule = createComposeRule()

    private fun show(onClose: () -> Unit, onMap: () -> Unit = {}) = rule.setContent {
        FieldTickTheme {
            Box(Modifier.fillMaxSize()) {
                Button(onClick = onMap, modifier = Modifier.align(Alignment.TopCenter).testTag("map")) { Text("Map") }
                FtMapDetailSheet(
                    title = "Find 12", subtitle = "Layer · 49.1, 17.2", onClose = onClose, maxHeight = 300.dp,
                    modifier = Modifier.align(Alignment.BottomCenter),
                    actions = { Button(onClick = {}) { Text("Navigate") } },
                ) { Text("Body text") }
            }
        }
    }

    private fun swipeHandle(dyDp: Float, ms: Long) = rule.onNodeWithTag(FtMapSheetTags.HANDLE).performTouchInput {
        swipe(Offset(center.x, center.y), Offset(center.x, center.y + dyDp.dp.toPx()), durationMillis = ms)
    }

    @Test fun showsHeaderBodyAndActionsAndKeepsTheMapLive() {
        var map = 0
        show({}, { map++ })
        rule.onNodeWithText("Find 12").assertExists()
        rule.onNodeWithText("Layer · 49.1, 17.2").assertExists()
        rule.onNodeWithText("Body text").assertExists()
        rule.onNodeWithText("Navigate").assertExists()
        rule.onNodeWithTag("map").performClick()
        assertThat(map).isEqualTo(1)
    }

    @Test fun pullDownDismisses() {
        var closed = false
        show({ closed = true })
        swipeHandle(160f, 300)
        rule.waitForIdle()
        assertThat(closed).isTrue()
    }

    @Test fun quickFlingDismisses() {
        var closed = false
        show({ closed = true })
        swipeHandle(40f, 60)
        rule.waitForIdle()
        assertThat(closed).isTrue()
    }

    @Test fun shortSlowDragSnapsBack() {
        var closed = false
        show({ closed = true })
        swipeHandle(20f, 600)
        rule.waitForIdle()
        assertThat(closed).isFalse()
        rule.onNodeWithTag(FtMapSheetTags.SHEET).assertExists()
    }

    @Test fun closeButtonDismisses() {
        var closed = false
        show({ closed = true })
        rule.onNodeWithContentDescription("Close").performClick()
        rule.waitForIdle()
        assertThat(closed).isTrue()
    }

    @Test fun handleTouchTargetIsAtLeast48dp() {
        show({})
        rule.onNodeWithTag(FtMapSheetTags.HANDLE).assertHeightIsAtLeast(48.dp)
    }

    @Test fun nonDraggableMapSheet() {
        var closed = false
        rule.setContent {
            FieldTickTheme {
                Box(Modifier.fillMaxSize()) {
                    FtMapSheet(
                        onClose = { closed = true }, draggable = false, modifier = Modifier.align(Alignment.BottomCenter),
                        header = { Text("Navigating") },
                    ) { Text("Body text") }
                }
            }
        }
        rule.onNodeWithTag(FtMapSheetTags.HANDLE).assertDoesNotExist()
        rule.onNodeWithTag(FtMapSheetTags.SHEET).performTouchInput {
            swipe(Offset(center.x, 10f), Offset(center.x, 10f + 200.dp.toPx()), durationMillis = 60)
        }
        rule.waitForIdle()
        assertThat(closed).isFalse()
        rule.onNodeWithContentDescription("Close").performClick()
        rule.waitForIdle()
        assertThat(closed).isTrue()
    }

    @Test fun sheetComesBackWhenTheCallerIgnoresOnClose() {
        var closes = 0
        show({ closes++ })
        rule.onNodeWithContentDescription("Close").performClick()
        rule.mainClock.advanceTimeBy(1_500)
        rule.waitForIdle()
        assertThat(closes).isEqualTo(1)
        rule.onNodeWithText("Body text").assertIsDisplayed()
        rule.onNodeWithContentDescription("Close").performClick() // not stuck in the closing state
        rule.waitForIdle()
        assertThat(closes).isEqualTo(2)
    }
}
