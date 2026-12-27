package app.fieldtick.ui.map

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.map.LatLon
import app.fieldtick.model.DisplayConfig
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The "Map layers" window on the Map tab: a non-modal pull-down sheet (shared PullDownSheet) that
 * closes on a pull-down of its handle, on a tap on the map away from it, and on the Layers button
 * itself — without blocking the map underneath. (The Layers button is the Prospecting layers button now; Base map has its own.)
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class MapLayersSheetInteractionTest {
    @get:Rule val compose = createComposeRule()

    /** MapContent over a fake map surface: every tap on it is a tap on empty map space. */
    private fun showMapContent(layersOpen: Boolean) {
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = false, colorScheme = FieldTickPalettes.light) {
                CompositionLocalProvider(
                    LocalInspectionMode provides true,
                    LocalMapSurface provides { p, m ->
                        Box(
                            m.fillMaxSize()
                                .testTag("fake_map")
                                .clickable { p.onMapClick(LatLon(49.699, 13.951)) },
                        )
                    },
                ) {
                    MapContent(
                        state = MapUiState(),
                        onFindClick = {},
                        onLongPress = {},
                        onViewport = {},
                        onCloseFocus = {},
                        onOpenOfflineMaps = {},
                        layersOpen = layersOpen,
                    )
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
    }

    @Test
    fun layersButtonOpensTheSheetAndTogglesItClosed() {
        showMapContent(layersOpen = false)
        compose.onNodeWithTag("community_pull_down_sheet").assertDoesNotExist()
        compose.onNodeWithContentDescription("Prospecting layers", substring = true).assertIsEnabled().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("community_pull_down_sheet").assertExists()
        // The button stays enabled while open and closes the sheet on the next tap.
        compose.onNodeWithContentDescription("Prospecting layers", substring = true).assertIsEnabled().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("community_pull_down_sheet").assertDoesNotExist()
    }

    @Test
    fun pullDownOfTheHandleClosesTheSheet() {
        showMapContent(layersOpen = true)
        compose.onNodeWithTag("community_pull_down_sheet_handle").assertExists()
        compose.onNodeWithTag("community_pull_down_sheet_handle").performTouchInput {
            swipe(
                Offset(center.x, center.y),
                Offset(center.x, center.y + 500),
                durationMillis = 300,
            )
        }
        compose.waitForIdle()
        compose.onNodeWithTag("community_pull_down_sheet").assertDoesNotExist()
    }

    @Test
    fun tapOnTheMapAwayFromTheSheetClosesIt() {
        showMapContent(layersOpen = true)
        compose.onNodeWithTag("community_pull_down_sheet").assertExists()
        compose.onNodeWithTag("fake_map").performTouchInput {
            // A point of bare map: below the top bar, above the sheet (which covers the bottom 60 %).
            // A zero-length swipe is a tap there; a centre click would land on the sheet.
            val bare = Offset(center.x, center.y - 700f)
            swipe(bare, bare, durationMillis = 50)
        }
        compose.waitForIdle()
        compose.onNodeWithTag("community_pull_down_sheet").assertDoesNotExist()
    }

    @Test
    fun sheetIsClosedByDefault() {
        showMapContent(layersOpen = false)
        compose.onNodeWithTag("community_pull_down_sheet").assertDoesNotExist()
    }
}
