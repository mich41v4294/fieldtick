package app.fieldtick.ui.map

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.map.GroupMapFind
import app.fieldtick.map.GroupMapMember
import app.fieldtick.map.GroupMapState
import app.fieldtick.model.DisplayConfig
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The "Group" section of the map layers sheet: the master switch and one switch per member, persisted on the device. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class GroupLayerSectionTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    private val state = GroupMapState(
        members = listOf(GroupMapMember("a", "Petr", 0xFFE69F00.toInt(), 50.0, 14.0, lastHeardMs = 1_000)),
        finds = listOf(GroupMapFind("f", "b", "Jana", 0xFF0072B2.toInt(), 50.0, 14.0, "Rock", 0xFFFF0000.toInt())),
        nowMs = 2_000,
    )

    @Before fun reset() {
        GroupMapVisibility.setShown(context, true)
        for (id in listOf("a", "b")) GroupMapVisibility.setMemberVisible(context, id, true)
    }

    private fun show(s: GroupMapState) = compose.setContent {
        FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = false, colorScheme = FieldTickPalettes.light) {
            Column { GroupLayerSection(s) }
        }
    }

    @Test fun masterSwitchAndPerMemberSwitchesPersistAndFeedTheMapState() {
        show(state)
        compose.onNodeWithText("Group").assertIsOn()
        compose.onNodeWithText("Petr").assertIsOn()
        compose.onNodeWithText("Jana").assertIsOn()

        compose.onNodeWithText("Jana").performClick()
        compose.onNodeWithText("Jana").assertIsOff()
        assertThat(GroupMapVisibility.hidden(context).value).containsExactly("b")
        assertThat(state.hiding(GroupMapVisibility.hidden(context).value).isVisible("b")).isFalse()
        assertThat(state.hiding(GroupMapVisibility.hidden(context).value).isVisible("a")).isTrue()

        compose.onNodeWithText("Jana").performClick()
        assertThat(GroupMapVisibility.hidden(context).value).isEmpty()

        compose.onNodeWithText("Group").performClick()
        assertThat(GroupMapVisibility.shown(context).value).isFalse()
        // switched off: the member rows disappear
        compose.onNodeWithText("Petr").assertDoesNotExist()
    }

    @Test fun inAnOutingWithNobodyHeardYetTheSheetSaysSo() {
        show(GroupMapState.EMPTY)
        compose.onNodeWithText("Members appear here once they share their position.").assertExists()
    }

}
