package app.fieldtick.community.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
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

    private fun show() {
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
                CommunityLayerSection(
                    layer = LayerState(info = info, enabled = false),
                    actions = CommunityActions(),
                    onLegend = {},
                )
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
}
