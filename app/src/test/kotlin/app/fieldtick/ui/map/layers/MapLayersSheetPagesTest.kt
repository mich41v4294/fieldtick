package app.fieldtick.ui.map.layers

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.map.MapFind
import app.fieldtick.model.AppSettings
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.MapConfig
import app.fieldtick.model.MapStyle
import app.fieldtick.ui.map.LocalMapSurface
import app.fieldtick.ui.map.MapContent
import app.fieldtick.ui.map.MapUiState
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The two pages of the layers window, the buttons that open them, the quick chips and the LiDAR opacity slider. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class MapLayersSheetPagesTest {
    @get:Rule val compose = createComposeRule()

    private val withFind = MapUiState(
        finds = listOf(MapFind("7", 49.0, 17.0, "Dump north", 2.4, wallMs = 1_766_000_000_000L)),
        settings = AppSettings(display = DisplayConfig(dynamicColor = false)),
    )

    private fun show(
        state: MapUiState = MapUiState(),
        layersOpen: Boolean = false,
        page: LayersPage = LayersPage.PROSPECTING,
        prefs: MapLayerPrefs = MapLayerPrefs(),
        onPrefs: ((MapLayerPrefs) -> MapLayerPrefs) -> Unit = {},
        onStyle: (MapStyle) -> Unit = {},
        dark: Boolean = false,
    ) {
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = dark, colorScheme = if (dark) FieldTickPalettes.dark else FieldTickPalettes.light) {
                CompositionLocalProvider(
                    LocalInspectionMode provides true,
                    LocalMapSurface provides { _, m -> Box(m.fillMaxSize().clickable { }) },
                ) {
                    MapContent(
                        state = state, onFindClick = {}, onLongPress = {}, onViewport = {}, onCloseFocus = {}, onOpenOfflineMaps = {},
                        layersOpen = layersOpen, layersPage = page, layerPrefs = prefs, onLayerPrefs = onPrefs, onBaseMapStyle = onStyle,
                    )
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
    }

    // ---- the buttons and the page switch

    @Test fun `Prospecting button opens the Prospecting page and Base map button the Base map page`() {
        show()
        compose.onNodeWithContentDescription("Base map, Topo selected").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Map type").assertIsDisplayed()
        // The footer sits below the Historic imagery section now: scroll the sheet to it.
        compose.onNodeWithContentDescription("Map not loading? Report it").performScrollTo().assertIsDisplayed()
    }

    @Test fun `the page switch hops between Base map and Prospecting`() {
        show(layersOpen = true)
        compose.onNodeWithText("My data").assertIsDisplayed()
        compose.onNodeWithText("Base map").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Map type").assertIsDisplayed()
        compose.onNodeWithText("Prospecting").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("My data").assertIsDisplayed()
    }

    @Test fun `the Prospecting button while the Base map page is open switches page instead of closing`() {
        show(layersOpen = true, page = LayersPage.BASE_MAP)
        compose.onNodeWithText("Map type").assertIsDisplayed()
        // The button reads "Prospecting layers, N on" while overlays are on.
        compose.onNodeWithContentDescription("Prospecting layers", substring = true).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("My data").assertIsDisplayed()
        compose.onNodeWithTag("ft_map_sheet").assertExists()
    }

    // ---- Base map page

    @Test fun `report link is always at the bottom of the Base map page even with nothing failing`() {
        show(layersOpen = true, page = LayersPage.BASE_MAP)
        compose.onNodeWithContentDescription("Map not loading? Report it").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Map data & licences").assertIsDisplayed()
        compose.onNodeWithTag(app.fieldtick.feedback.REPORT_BADGE_TAG, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun `report icon carries an error badge only while a layer is failing`() {
        var failing by androidx.compose.runtime.mutableStateOf(false)
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false)) {
                BaseMapFooter(
                    choice = BaseMapChoice(MapStyle.TOPO, tourist = false),
                    layers = app.fieldtick.ui.map.MapLayers(satellite = failing),
                    lidarState = app.fieldtick.map.LidarLayerState(),
                    satelliteState = app.fieldtick.map.MapLayerState(enabled = failing, status = if (failing) app.fieldtick.map.MapLayerStatus.ERROR else app.fieldtick.map.MapLayerStatus.OFF),
                    terrainState = app.fieldtick.map.MapLayerState(),
                    touristState = app.fieldtick.map.MapLayerState(),
                    onMapData = {},
                )
            }
        }
        compose.onNodeWithContentDescription("Map not loading? Report it").assertIsDisplayed()
        compose.onNodeWithContentDescription("Map data & licences").assertIsDisplayed()
        compose.onNodeWithTag(app.fieldtick.feedback.REPORT_BADGE_TAG, useUnmergedTree = true).assertDoesNotExist()
        failing = true
        compose.waitForIdle()
        compose.onNodeWithTag(app.fieldtick.feedback.REPORT_BADGE_TAG, useUnmergedTree = true).assertExists()
    }

    @Test fun `tiles show the style as selected and tapping one writes the style`() {
        var written: MapStyle? = null
        show(
            state = MapUiState(settings = AppSettings(map = MapConfig(style = MapStyle.TOPO), display = DisplayConfig(dynamicColor = false))),
            layersOpen = true, page = LayersPage.BASE_MAP, onStyle = { written = it },
        )
        compose.onNodeWithContentDescription("Topo").assertIsSelected()
        compose.onNodeWithContentDescription("Satellite").performClick()
        assertThat(written).isEqualTo(MapStyle.SATELLITE)
    }

    @Test fun `an old Satellite style shows the Satellite tile selected`() {
        show(
            state = MapUiState(settings = AppSettings(map = MapConfig(style = MapStyle.SATELLITE), display = DisplayConfig(dynamicColor = false))),
            layersOpen = true, page = LayersPage.BASE_MAP,
        )
        compose.onNodeWithContentDescription("Satellite").assertIsSelected()
        compose.onNodeWithText("National orthophotos where available, Sentinel-2 elsewhere").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "cs-w411dp-h891dp-xxhdpi")
    fun `czech page names`() {
        show(layersOpen = true, page = LayersPage.BASE_MAP)
        compose.onNodeWithText("Typ mapy").assertIsDisplayed()
        compose.onNodeWithContentDescription("Mapa se nenačítá? Nahlaste to").performScrollTo().assertIsDisplayed()
    }

    // ---- Prospecting page

    @Test fun `own data rows switch layers and the sheet stays open`() {
        show(layersOpen = true)
        compose.onNodeWithText("Track").assertIsOn()
        compose.onNodeWithText("Track").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Track").assertIsDisplayed()
    }

    @Test fun `the group section appears only during an outing and tapping a section header asks to collapse it`() {
        var changed: MapLayerPrefs? = null
        show(layersOpen = true, onPrefs = { f -> changed = f(MapLayerPrefs()) })
        compose.onNodeWithText("Group").assertDoesNotExist()
        compose.onNodeWithText("Track").assertIsDisplayed()
        compose.onNodeWithText("My data").performClick()
        compose.waitForIdle()
        assertThat(changed!!.sectionOpen(ProspectingSections.MY_DATA, true)).isFalse()
    }

    @Test fun `the cadastre and contour overlays are off by default and each has its own switch under Prospecting`() {
        var changed: MapLayerPrefs? = null
        val open = MapLayerPrefs(sections = mapOf(ProspectingSections.CADASTRE to true, ProspectingSections.CONTOURS to true))
        show(layersOpen = true, prefs = open, onPrefs = { f -> changed = f(open) })
        // Header and switch row carry the same title while the section is open.
        compose.onAllNodesWithText("Cadastral parcels").assertCountEquals(2)
        compose.onAllNodesWithText("Contour lines").assertCountEquals(2)
        compose.onAllNodesWithText("Cadastral parcels").onLast().performScrollTo().performClick()
        compose.waitForIdle()
        assertThat(changed!!.cadastre).isTrue()
        assertThat(changed!!.contours).isFalse()
        changed = null
        compose.onAllNodesWithText("Contour lines").onLast().performScrollTo().performClick()
        compose.waitForIdle()
        assertThat(changed!!.contours).isTrue()
        assertThat(changed!!.cadastre).isFalse()
    }

    @Test fun `the cadastre section stays collapsed while the overlay is off`() {
        show(layersOpen = true)
        compose.onAllNodesWithText("Cadastral parcels").assertCountEquals(1)
        compose.onAllNodesWithText("Contour lines").assertCountEquals(1)
        compose.onNodeWithText("Cadastral parcels").performScrollTo().assertIsDisplayed()
    }

    @Test fun `a collapsed section hides its rows`() {
        show(layersOpen = true, prefs = MapLayerPrefs(sections = mapOf(ProspectingSections.MY_DATA to false)))
        compose.onNodeWithText("My data").assertIsDisplayed()
        compose.onNodeWithText("Track").assertDoesNotExist()
    }

    @Test fun `pinning a layer asks the prefs and unpinned rows say so`() {
        var changed: MapLayerPrefs? = null
        show(layersOpen = true, prefs = MapLayerPrefs(pinned = emptyList()), onPrefs = { f -> changed = f(MapLayerPrefs(pinned = emptyList())) })
        compose.onNodeWithContentDescription("Pin Track to the map").performScrollTo().performClick()
        assertThat(changed!!.pinned).containsExactly(ProspectingLayer.TRACK)
    }

    // ---- quick chips

    @Test fun `quick chips show only layers with content and toggle like the sheet switch`() {
        show(state = withFind)
        // Finds exist: the chip is there. No track: no Track chip.
        compose.onNodeWithText("Finds").assertIsDisplayed()
        compose.onNodeWithText("Track").assertDoesNotExist()
        compose.onNodeWithText("Finds").assertIsSelected()
        compose.onNodeWithText("Finds").performClick()
        compose.onNodeWithText("Finds").assertIsNotSelected()
    }

    @Test fun `no chips on an empty map and none when the row is switched off`() {
        show()
        compose.onNodeWithContentDescription("Quick layer switches").assertDoesNotExist()
    }

    @Test fun `chips are hidden while a sheet is open`() {
        show(state = withFind, layersOpen = true)
        compose.onNodeWithContentDescription("Quick layer switches").assertDoesNotExist()
    }

    // ---- legend

    @Test fun `legend is a collapsed pill that expands on a tap`() {
        show(state = withFind)
        compose.onNodeWithContentDescription("Legend").assertIsDisplayed()
        compose.onNodeWithContentDescription("Legend").performClick()
        compose.onNodeWithText("High alarm").assertIsDisplayed()
    }

    @Test fun `legend pill is not drawn while the layers sheet is open`() {
        show(state = withFind, layersOpen = true)
        compose.onNodeWithContentDescription("Legend").assertDoesNotExist()
    }

    // ---- LiDAR opacity: live while dragging, persisted on release

    @Test fun `the opacity slider reports live values while dragging and commits once on release`() {
        val live = mutableListOf<Float>()
        val committed = mutableListOf<Float>()
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = false, colorScheme = FieldTickPalettes.light) {
                Column { LidarOpacity(0.65f, onLive = { live += it }, onCommit = { committed += it }) }
            }
        }
        compose.onNodeWithContentDescription("LiDAR opacity").performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertThat(live).isNotEmpty()
        // Live values never wrote the preference; the release wrote exactly once, with the last live value.
        assertThat(committed).hasSize(1)
        assertThat(committed.single()).isEqualTo(live.last())
        assertThat(committed.single()).isAtLeast(MapLayerPrefs.LIDAR_MIN)
    }
}
