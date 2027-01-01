package app.fieldtick.designsystem

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private val STOPS = listOf(
    FtTimelineStop("1876\u20131880", "Military survey"),
    FtTimelineStop("1953", "Orthophoto"),
    FtTimelineStop("1988", "Orthophoto"),
    FtTimelineStop("2015", "Orthophoto"),
)

/** Semantics and behaviour of [FtTimeline]: stops are announced with their kind, the scrubber adjusts by stop, a tap selects. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h900dp-xhdpi")
class FtTimelineTest {
    @get:Rule val rule = createComposeRule()

    @Test fun stopDescriptionJoinsLabelAndKind() {
        assertThat(FtTimelineStop("1953", "Orthophoto").description).isEqualTo("1953, Orthophoto")
        assertThat(FtTimelineStop("1953").description).isEqualTo("1953")
    }

    @Test fun fullFormAnnouncesEveryStopAndTapSelectsIt() {
        var selected by mutableIntStateOf(0)
        rule.setContent { FieldTickTheme { FtTimeline(STOPS, selected, { selected = it }, title = "Imagery year") } }
        rule.onNodeWithContentDescription("1988, Orthophoto").performClick()
        rule.waitForIdle()
        assertThat(selected).isEqualTo(2)
    }

    @Test fun scrubberIsNamedAndAnnouncesTheSelectedStop() {
        rule.setContent { FieldTickTheme { FtTimeline(STOPS, 1, {}, title = "Imagery year") } }
        val node = rule.onNode(hasContentDescription("Imagery year")).fetchSemanticsNode()
        assertThat(node.config[SemanticsProperties.StateDescription]).isEqualTo("1953, Orthophoto")
    }

    @Test fun scrubberMovesOneStopPerAdjustGesture() {
        var selected by mutableIntStateOf(1)
        rule.setContent { FieldTickTheme { FtTimeline(STOPS, selected, { selected = it }, title = "Imagery year", compact = true) } }
        val scrubber = rule.onNode(hasContentDescription("Imagery year"))
        scrubber.performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
        rule.waitForIdle()
        assertThat(selected).isEqualTo(2)
    }

    @Test fun compactShowsTheSelectedStopAndTheTrailingControl() {
        var closed = 0
        rule.setContent {
            FieldTickTheme {
                FtTimeline(
                    STOPS, 3, {}, compact = true, title = "Imagery year",
                    trailing = { FtIconButton(Icons.Rounded.Close, "Close", onClick = { closed++ }) },
                )
            }
        }
        rule.onNodeWithText("2015").assertExists()
        rule.onNodeWithContentDescription("Close").performClick()
        assertThat(closed).isEqualTo(1)
    }

    @Test fun oneStopHasNoScrubber() {
        rule.setContent { FieldTickTheme { FtTimeline(STOPS.take(1), 0, {}, title = "Imagery year", compact = true) } }
        rule.onNodeWithText("1876\u20131880").assertExists()
        rule.onAllNodes(hasContentDescription("Imagery year")).assertCountEquals(0)
    }

    @Test fun emptyDrawsNothing() {
        rule.setContent { FieldTickTheme { Column(Modifier.padding(0.dp)) { FtTimeline(emptyList(), 0, {}) } } }
        rule.onRoot().assertExists()
    }
}

/**
 * The compact and the full timeline in English, font scale 1.0 and 2.0, light and dark.
 * Images: build/outputs/roborazzi/matrix/timeline_*.png (run with -Proborazzi.test.record=true; not committed).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h400dp-xhdpi")
class FtTimelineScreenshotTest {
    @get:Rule val rule = createComposeRule()

    private val variants = ScreenshotMatrix.variants(languages = listOf("en"), fontScales = listOf(1.0f, 2.0f))

    @Test fun full() = ScreenshotMatrix.capture(rule, "timeline_full", variants) {
        Column(Modifier.padding(16.dp)) { FtTimeline(STOPS, 1, {}, title = "Imagery year") }
    }

    @Test fun compact() = ScreenshotMatrix.capture(rule, "timeline_compact", variants) {
        Column(Modifier.padding(16.dp)) {
            FtTimeline(
                STOPS, 1, {}, compact = true, title = "Imagery year",
                trailing = { FtIconButton(Icons.Rounded.Close, "Close", onClick = {}) },
            )
        }
    }
}
