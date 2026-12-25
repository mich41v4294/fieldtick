package app.fieldtick.ui.map

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import app.fieldtick.map.MapOrientation
import app.fieldtick.map.ui.MapLocateButton
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The locate / follow FAB cycles its picked states (off → follow north-up → heading-up → north-up)
 * with the M3E colour fade; the state machine and its spoken state must stay correct through the
 * animated transitions.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class MapControlsStateTest {
    @get:Rule val compose = createComposeRule()

    private fun show(hasPosition: Boolean = true, follow: Boolean = false, orientation: MapOrientation = MapOrientation.NORTH_UP) {
        var followState by mutableStateOf(follow)
        var orientationState by mutableStateOf(orientation)
        compose.setContent {
            MaterialTheme {
                MapLocateButton(
                    followPosition = followState,
                    hasPosition = hasPosition,
                    onFollowPositionChange = { followState = it },
                    orientation = orientationState,
                    onOrientationChange = { orientationState = it },
                    gloveMode = false,
                )
            }
        }
    }

    /** The node by its spoken state ("Not following", "Following, north up", …). */
    private fun stateNode(state: String) =
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, state))

    @Test
    fun cyclesThroughThePickedStatesWithLocalizedFeedback() {
        show()
        stateNode("Not following").assertExists()
        compose.onNodeWithContentDescription("Follow my position").performClick()
        compose.waitForIdle() // let the colour fade between the picked states run
        // Following, north up: one tap more turns the map with the heading…
        stateNode("Following, north up").assertExists()
        compose.onNodeWithContentDescription("Turn the map with my heading").performClick()
        compose.waitForIdle()
        // …and one more returns to north up.
        stateNode("Following, heading up").assertExists()
        compose.onNodeWithContentDescription("North up").performClick()
        compose.waitForIdle()
        stateNode("Following, north up").assertExists()
    }

    @Test
    fun stateIsSpokenAlongsideTheAction() {
        show(follow = true, orientation = MapOrientation.HEADING_UP)
        stateNode("Following, heading up").assertExists()
    }

    @Test
    fun disabledUntilThereIsAPosition() {
        show(hasPosition = false)
        compose.onNodeWithContentDescription("Follow my position").assertIsNotEnabled()
        // The state stays "not following" until a fix arrives; the disabled node ignores taps.
        stateNode("Not following").assertExists()
    }

    @Test
    fun enabledWithAPosition() {
        show()
        compose.onNodeWithContentDescription("Follow my position").assertIsEnabled()
    }
}
