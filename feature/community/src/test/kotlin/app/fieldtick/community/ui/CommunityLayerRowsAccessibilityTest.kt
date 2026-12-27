package app.fieldtick.community.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.fieldtick.community.R
import app.fieldtick.community.data.Coverage
import app.fieldtick.community.data.Licence
import app.fieldtick.community.data.MarkerShape
import app.fieldtick.community.data.SourceInfo
import app.fieldtick.community.data.SourceTexts
import app.fieldtick.map.Attribution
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
class CommunityLayerRowsAccessibilityTest {
    @get:Rule val compose = createComposeRule()

    private fun show(layer: (SourceInfo) -> LayerState = { LayerState(info = it, enabled = false) }, actions: CommunityActions = CommunityActions(), nowMs: Long = 0L) {
        val info = SourceInfo(
            id = "test",
            displayName = "Test source",
            badge = "TS",
            domain = "example.org",
            homepage = "https://example.org",
            attribution = Attribution("© Example", "https://example.org"),
            licence = Licence("CC0", "https://example.org/licence"),
            capabilities = emptySet(),
            coverage = Coverage.Bulk,
            pointShape = MarkerShape.DIAMOND,
            layerPrefix = "test",
            texts = SourceTexts(R.string.cm_legend, R.string.cm_legend, R.string.cm_legend),
        )
        compose.setContent {
            MaterialTheme {
              androidx.compose.foundation.layout.Column {
                CommunityLayerSection(
                    layer = layer(info),
                    actions = actions,
                    onLegend = {},
                    nowMs = nowMs,
                )
              }
            }
        }
    }

    @Test fun rowIsTheOnlySwitchToggleTargetWithLocalizedState() {
        show()
        compose.onNodeWithText("Test source").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Off"),
        )
        assertThat(compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()).hasSize(1)
    }

    @Test
    @Config(sdk = [35], qualifiers = "cs-rCZ-w412dp-h892dp-xhdpi")
    fun stateDescriptionIsLocalized() {
        show()
        compose.onNodeWithText("Test source").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Vypnuto"),
        )
    }

    @Test fun enabledLayerShowsUpdatedAgeAndRefreshButton() {
        var refreshed = 0
        val hour = 3_600_000L
        show(
            layer = { LayerState(info = it, enabled = true, status = DataStatus(fetchedAtMs = 1_000_000L)) },
            actions = CommunityActions(onRefresh = { refreshed++ }),
            nowMs = 1_000_000L + 3 * hour,
        )
        compose.onNodeWithText("Updated 3\u00A0h ago").assertExists()
        compose.onNodeWithContentDescription("Refresh").performClick()
        assertThat(refreshed).isEqualTo(1)
    }

    @Test fun areasTimestampIsUsedWhenItIsNewer() {
        show(
            layer = { LayerState(info = it, enabled = true, status = DataStatus(fetchedAtMs = 0L), areasFetchedAtMs = 600_000L) },
            nowMs = 600_000L + 5 * 60_000L,
        )
        compose.onNodeWithText("Updated 5\u00A0min ago").assertExists()
    }

    @Test fun refreshedTooSoonShowsTheCalmNote() {
        show(layer = { LayerState(info = it, enabled = true, status = DataStatus(fetchedAtMs = 0L), refreshedJustNow = true) })
        compose.onNodeWithText("Updated just now").assertExists()
    }
}
