package app.fieldtick.community.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class PullDownSheetTest {
    @get:Rule val rule = createComposeRule()

    @Test fun routeSheetDragsDownWithoutBlockingTheMap() {
        var closed = false
        var mapClicks = 0
        rule.setContent {
            Box(Modifier.fillMaxSize()) {
                Button(
                    onClick = { mapClicks++ },
                    modifier = Modifier.align(Alignment.BottomCenter).testTag("map"),
                ) { Text("Map") }
                PullDownSheet(maxHeight = 300.dp, onClose = { closed = true }) {
                    Text("Route details")
                }
            }
        }

        rule.onNodeWithTag("community_pull_down_sheet").assertExists()
        rule.onNodeWithText("Route details").assertExists()
        rule.onNodeWithTag("map").performClick()
        assertThat(mapClicks).isEqualTo(1)

        rule.onNodeWithTag("community_pull_down_sheet_handle").performTouchInput {
            swipe(
                Offset(center.x, center.y),
                Offset(center.x, center.y + 500),
                durationMillis = 300,
            )
        }
        rule.waitForIdle()
        assertThat(closed).isTrue()
    }

    @Test fun shortDragSnapsBackWithoutClosing() {
        var closed = false
        rule.setContent {
            Box(Modifier.fillMaxSize()) {
                PullDownSheet(maxHeight = 300.dp, onClose = { closed = true }) {
                    Text("Point details")
                }
            }
        }

        // Below the dismiss distance (96 dp) and slow: the sheet must return to rest, not close.
        rule.onNodeWithTag("community_pull_down_sheet_handle").performTouchInput {
            swipe(
                Offset(center.x, center.y),
                Offset(center.x, center.y + 40),
                durationMillis = 600,
            )
        }
        rule.waitForIdle()
        assertThat(closed).isFalse()
        rule.onNodeWithTag("community_pull_down_sheet").assertExists()
        rule.onNodeWithText("Point details").assertExists()
    }

    @Test fun quickFlingClosesEvenBelowTheDismissDistance() {
        var closed = false
        rule.setContent {
            Box(Modifier.fillMaxSize()) {
                PullDownSheet(maxHeight = 300.dp, onClose = { closed = true }) {
                    Text("Layers")
                }
            }
        }

        rule.onNodeWithTag("community_pull_down_sheet_handle").performTouchInput {
            swipe(
                Offset(center.x, center.y),
                Offset(center.x, center.y + 60),
                durationMillis = 60,
            )
        }
        rule.waitForIdle()
        assertThat(closed).isTrue()
    }

    @Test fun closeButtonDismisses() {
        var closed = false
        rule.setContent {
            Box(Modifier.fillMaxSize()) {
                PullDownSheet(maxHeight = 300.dp, onClose = { closed = true }) {
                    Text("Detector details")
                }
            }
        }

        rule.onNodeWithContentDescription("Close").performClick()
        rule.waitForIdle()
        assertThat(closed).isTrue()
    }
}
