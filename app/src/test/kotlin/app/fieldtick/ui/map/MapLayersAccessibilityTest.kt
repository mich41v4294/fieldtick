package app.fieldtick.ui.map

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h892dp-xhdpi")
class MapLayersAccessibilityTest {
    @get:Rule val compose = createComposeRule()

    private fun show(checked: Boolean = true) {
        compose.setContent {
            MaterialTheme {
                LayerSwitch(Icons.Rounded.Route, "My track", null, checked, onChange = {})
            }
        }
    }

    @Test fun rowIsTheOnlySwitchToggleTargetWithLocalizedState() {
        show()
        compose.onNodeWithText("My track").assertIsOn()
        compose.onNodeWithText("My track").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "On"),
        )
        assertThat(compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()).hasSize(1)
    }

    @Test
    @Config(qualifiers = "cs-rCZ-w412dp-h892dp-xhdpi")
    fun stateDescriptionIsLocalized() {
        show(checked = false)
        compose.onNodeWithText("My track").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Vypnuto"),
        )
    }
}
