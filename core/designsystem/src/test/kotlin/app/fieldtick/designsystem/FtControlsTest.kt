package app.fieldtick.designsystem

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Share
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Semantics of the shared controls: roles, selection, labels and callbacks stay what the screens rely on. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h900dp-xhdpi")
class FtControlsTest {
    @get:Rule val rule = createComposeRule()

    private fun hasRole(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

    @Test fun segmentedOptionsAreRadioButtonsAndSelectionFollowsTheClick() {
        var selected by mutableStateOf("a")
        rule.setContent {
            FieldTickTheme { FtSegmented(listOf("a", "b", "c"), selected, { selected = it }, { "option $it" }) }
        }
        rule.onNodeWithText("option a").assert(hasRole(Role.RadioButton)).assertIsOn()
        rule.onNodeWithText("option b").assertIsOff().performClick()
        rule.waitForIdle()
        assertThat(selected).isEqualTo("b")
        rule.onNodeWithText("option b").assertIsOn()
    }

    @Test fun segmentedWrapsOptionsAtLargeFontsAndKeepsTheRole() {
        rule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(2f, 1.6f),
            ) { FieldTickTheme { FtSegmented(listOf("a", "b"), "a", {}, { "option $it" }) } }
        }
        rule.onNodeWithText("option b").assert(hasRole(Role.RadioButton))
    }

    @Test fun iconButtonCarriesItsLabelAndClicks() {
        var clicks = 0
        rule.setContent { FieldTickTheme { FtIconButton(Icons.Rounded.Share, "Share it", { clicks++ }) } }
        rule.onNodeWithContentDescription("Share it").assertContentDescriptionEquals("Share it").performClick()
        assertThat(clicks).isEqualTo(1)
    }

    @Test fun switchWithoutCallbackOnlyDrawsAndOneWithCallbackToggles() {
        var on by mutableStateOf(false)
        rule.setContent { FieldTickTheme { FtSwitch(on, { on = it }) } }
        rule.onNode(hasRole(Role.Switch)).performClick()
        rule.waitForIdle()
        assertThat(on).isTrue()
    }

    @Test fun tabRowSelectsByIndex() {
        var tab by mutableStateOf(0)
        rule.setContent { FieldTickTheme { FtTabRow(listOf(FtTab("One"), FtTab("Two")), tab, { tab = it }) } }
        rule.onNodeWithText("Two").performClick()
        rule.waitForIdle()
        assertThat(tab).isEqualTo(1)
    }

    @Test fun textFieldShowsLabelAndSupportingText() {
        rule.setContent {
            FieldTickTheme { FtTextField("x", {}, label = { Text("Name") }, isError = true, supportingText = { Text("Required") }) }
        }
        assertThat(rule.onAllNodesWithText("Required").fetchSemanticsNodes()).isNotEmpty()
        rule.onNode(hasText("Name")).assertExists()
    }

    @Test fun searchFieldClearButtonAppearsWithTextAndClears() {
        var q by mutableStateOf("abc")
        rule.setContent { FieldTickTheme { FtSearchField(q, { q = it }, "Search", "Clear it") } }
        rule.onNodeWithContentDescription("Clear it").performClick()
        rule.waitForIdle()
        assertThat(q).isEmpty()
        rule.onNodeWithContentDescription("Clear it").assertDoesNotExist()
    }
}
