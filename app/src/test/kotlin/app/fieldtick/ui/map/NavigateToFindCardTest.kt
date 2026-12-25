package app.fieldtick.ui.map

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapPosition
import app.fieldtick.map.ui.NavigateToFindCard
import app.fieldtick.model.DisplayConfig
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The navigate-to compass card: the guidance text and its spoken description survive the change
 * from arrow to compass, with and without a heading (GPS-course fallback) and on arrival.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class NavigateToFindCardTest {
    @get:Rule val compose = createComposeRule()

    private val target = LatLon(50.0, 14.0)

    private fun show(position: MapPosition?, headingDeg: Float? = position?.headingDeg) {
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = false, colorScheme = FieldTickPalettes.light) {
                NavigateToFindCard(
                    targetName = "Odval u potoka 10",
                    target = target,
                    position = position,
                    headingDeg = headingDeg,
                )
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
    }

    @Test
    fun withAHeadingTheCompassCardAnnouncesTheTurn() {
        // ~100 m south of the target, facing east: the target lies to the left.
        show(MapPosition(50.0 - 100 / 111_320.0, 14.0, 4f, headingDeg = 90f))
        // The merged card describes itself; the turn text names the direction the compass shows.
        compose.onNodeWithContentDescription("Odval u potoka 10, 100 m, Turn left 90°", substring = true).assertExists()
    }

    @Test
    fun withoutAHeadingTheCompassIsNorthUp() {
        // ~50 m west of the target, no heading: the needle shows the absolute bearing.
        show(MapPosition(50.0, 14.0 - 50 / 111_320.0, 5f), headingDeg = null)
        compose.onNodeWithContentDescription("towards the east", substring = true).assertExists()
    }

    @Test
    fun withoutGpsTheCardWaits() {
        show(null)
        compose.onNodeWithContentDescription("Waiting for GPS", substring = true).assertExists()
        compose.onNodeWithText("–").assertExists()
    }

    @Test
    fun onArrivalTheCardShowsTheStar() {
        show(MapPosition(50.0 + 2 / 111_320.0, 14.0, 4f))
        compose.onNodeWithText("★").assertExists()
        compose.onNodeWithContentDescription("You are there", substring = true).assertExists()
    }
}
