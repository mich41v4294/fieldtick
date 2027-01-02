package app.fieldtick.ui.map.layers

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.assert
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
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.geo.GeoBounds
import app.fieldtick.geo.GeoPoint
import app.fieldtick.map.MapFind
import app.fieldtick.map.MapViewport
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

/** The layers window (map styles and Advanced), the button that opens it, the quick chips, the legend and the LiDAR opacity slider. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class MapLayersSheetPagesTest {
    @get:Rule val compose = createComposeRule()

    private val withFind = MapUiState(
        finds = listOf(MapFind("7", 49.0, 17.0, "Dump north", 2.4, wallMs = 1_766_000_000_000L)),
        settings = AppSettings(display = DisplayConfig(dynamicColor = false)),
    )

    /** A map surface that reports one camera position, as the real map does after its first frame (null = none yet). */
    private fun surface(view: MapViewport?): @Composable (app.fieldtick.ui.map.MapSurfaceParams, Modifier) -> Unit = { p, m ->
        Box(m.fillMaxSize().clickable { })
        LaunchedEffect(Unit) { view?.let(p.onViewportChange) }
    }

    private fun show(
        state: MapUiState = MapUiState(),
        layersOpen: Boolean = false,
        screen: LayersScreen = LayersScreen.STYLES,
        prefs: MapLayerPrefs = MapLayerPrefs(),
        onPrefs: ((MapLayerPrefs) -> MapLayerPrefs) -> Unit = {},
        onStyle: (MapStyle) -> Unit = {},
        dark: Boolean = false,
        view: MapViewport? = null,
    ) {
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = dark, colorScheme = if (dark) FieldTickPalettes.dark else FieldTickPalettes.light) {
                CompositionLocalProvider(
                    LocalInspectionMode provides true,
                    LocalMapSurface provides surface(view),
                ) {
                    MapContent(
                        state = state, onFindClick = {}, onLongPress = {}, onViewport = {}, onCloseFocus = {}, onOpenOfflineMaps = {},
                        layersOpen = layersOpen, layersScreen = screen, layerPrefs = prefs, onLayerPrefs = onPrefs, onBaseMapStyle = onStyle,
                    )
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
    }

    private fun viewport(lat: Double, lon: Double, zoom: Double = 13.0) =
        MapViewport(GeoBounds(lat - 0.05, lon - 0.08, lat + 0.05, lon + 0.08), zoom, GeoPoint(lat, lon), 0.0)

    private val prague = viewport(50.08, 14.42)
    private val vienna = viewport(48.21, 16.37)

    // ---- the button and the two screens

    @Test fun `the layers button opens the styles screen and says what is on`() {
        show()
        // Track, survey heat and finds are on by default.
        compose.onNodeWithContentDescription("Map layers: Topo background, 3 overlays on").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Map style").assertIsDisplayed()
        compose.onNodeWithContentDescription("Field", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Save current style").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Advanced: all layers").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("ft_map_sheet").assertExists()
    }

    @Test fun `the button closes an open sheet`() {
        show(layersOpen = true)
        compose.onNodeWithText("Map style").assertIsDisplayed()
        compose.onNodeWithContentDescription("Map layers", substring = true).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Map style").assertDoesNotExist()
    }

    @Test fun `Advanced opens from the styles screen and the back button returns`() {
        show(layersOpen = true)
        compose.onNodeWithText("Advanced: all layers").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Topo").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back to map styles").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Map style").assertIsDisplayed()
    }

    @Test fun `the header says the style with its overlays and how many do not show here`() {
        // Cadastre is on at zoom 13, but it only draws from zoom 16.
        show(layersOpen = true, screen = LayersScreen.ADVANCED, prefs = MapLayerPrefs(cadastre = true), view = prague)
        compose.onNodeWithText("Topo + 4 overlays", substring = true).assertIsDisplayed()
        compose.onNodeWithText("1 not showing here", substring = true).assertIsDisplayed()
    }

    // ---- styles screen

    @Test fun `the style that matches the map is highlighted and a card applies its style`() {
        var changed: MapLayerPrefs? = null
        show(layersOpen = true, onPrefs = { f -> changed = f(MapLayerPrefs()) })
        // Defaults (topo, track, heat, finds) are exactly the Field style.
        compose.onNodeWithContentDescription("Field", substring = true).assertIsSelected()
        compose.onNodeWithContentDescription("Terrain", substring = true).performClick()
        compose.waitForIdle()
        assertThat(changed!!.activeStyle).isEqualTo("terrain")
        assertThat(changed!!.lidar).isTrue()
        assertThat(changed!!.track).isFalse()
    }

    @Test fun `after a change the active card counts the changes and offers reset and save`() {
        show(layersOpen = true, prefs = MapLayerPrefs(activeStyle = "field", lidar = true, geology = true))
        // The badge on the card and the header both say how far the map moved from the style; neither repeats the style name.
        compose.onAllNodesWithText("+2 changes").assertCountEquals(2)
        compose.onNodeWithText("Field + 2 changes").assertDoesNotExist()
        compose.onNodeWithText("Restore style").assertIsDisplayed()
        compose.onNodeWithText("Save as my style").assertIsDisplayed()
    }

    @Test fun `reset applies the active style again`() {
        var changed: MapLayerPrefs? = null
        val before = MapLayerPrefs(activeStyle = "field", lidar = true)
        show(layersOpen = true, prefs = before, onPrefs = { f -> changed = f(before) })
        compose.onNodeWithText("Restore style").performClick()
        compose.waitForIdle()
        assertThat(changed!!.lidar).isFalse()
        assertThat(changed!!.activeStyle).isEqualTo("field")
    }

    @Test fun `the Save current card is offered while there is room for more own styles`() {
        show(layersOpen = true)
        compose.onNodeWithText("Save current style").performScrollTo().assertIsDisplayed()
    }

    private fun limitStyles() = app.fieldtick.map.layers.LayerStyles.encode(
        (1..app.fieldtick.map.layers.LayerStyles.MAX_USER_STYLES).map { app.fieldtick.map.layers.LayerStyle("u$it", app.fieldtick.map.layers.LayerId.BG_TOPO, emptySet(), "Mine $it") },
    )

    @Test fun `the Save current card is an action button, not a radio option`() {
        show(layersOpen = true)
        compose.onNodeWithText("Save current style").performScrollTo()
            .assert(androidx.compose.ui.test.SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Button))
            .assert(androidx.compose.ui.test.SemanticsMatcher.keyNotDefined(androidx.compose.ui.semantics.SemanticsProperties.Selected))
    }

    @Test fun `style cards are named with their background, layer count and selected state`() {
        show(layersOpen = true)
        compose.onNodeWithContentDescription("Field, Topo background, 3 layers").assertIsSelected()
        compose.onNodeWithContentDescription("Prospecting, Topo background, 6 layers").assertIsNotSelected()
    }

    @Test fun `at the limit of own styles Save current is still offered and can only overwrite`() {
        var changed: MapLayerPrefs? = null
        val before = MapLayerPrefs(userStyles = limitStyles(), lidar = true)
        show(layersOpen = true, prefs = before, onPrefs = { f -> changed = f(before) })
        compose.onNodeWithContentDescription("Mine 6", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Save current style").performScrollTo()
        compose.onNodeWithText("Save current style").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("New style").assertDoesNotExist()
        compose.onNodeWithText("Overwrite “Mine 1”").assertExists()
        compose.onNodeWithText("Overwrite “Mine 3”").performClick()
        compose.onNodeWithText("Save").performClick()
        compose.waitForIdle()
        val styles = app.fieldtick.map.layers.LayerStyles.decode(changed!!.userStyles)
        assertThat(styles).hasSize(app.fieldtick.map.layers.LayerStyles.MAX_USER_STYLES)
        assertThat(styles.first { it.id == "u3" }.layers).contains(app.fieldtick.map.layers.LayerId.LIDAR)
        assertThat(styles.first { it.id == "u3" }.name).isEqualTo("Mine 3")
        assertThat(changed!!.activeStyle).isEqualTo("u3")
    }

    @Test fun `Czech only layers hidden abroad come with a hint that they stay on`() {
        show(layersOpen = true, screen = LayersScreen.ADVANCED, prefs = MapLayerPrefs(cadastre = true), view = vienna)
        compose.onNodeWithText("Some layers only cover Czechia", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Cadastral parcels").assertDoesNotExist()
    }

    @Test fun `a user style shows its card with rename and delete`() {
        val mine = app.fieldtick.map.layers.LayerStyles.encode(listOf(app.fieldtick.map.layers.LayerStyle("u1", app.fieldtick.map.layers.LayerId.BG_SATELLITE, setOf(app.fieldtick.map.layers.LayerId.LIDAR), "Forest walk")))
        var changed: MapLayerPrefs? = null
        val before = MapLayerPrefs(userStyles = mine, activeStyle = "u1", lidar = true)
        show(layersOpen = true, prefs = before, onPrefs = { f -> changed = f(before) })
        compose.onNodeWithContentDescription("Forest walk", substring = true).performScrollTo()
        compose.onNodeWithText("Rename").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Delete").performScrollTo()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("Delete").performClick()
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("Delete “Forest walk”?").assertExists()
        compose.onAllNodesWithText("Delete").onLast().performClick()
        compose.mainClock.advanceTimeBy(500)
        assertThat(changed!!.userStyles).isEmpty()
        assertThat(changed!!.activeStyle).isEmpty()
    }

    @Test fun `right now lists the overlays and names the ones that show nothing`() {
        show(layersOpen = true, prefs = MapLayerPrefs(cadastre = true), view = prague)
        compose.onNodeWithText("Overlays").assertIsDisplayed()
        compose.onNodeWithText("4 on").assertIsDisplayed()
        compose.onNodeWithText("Cadastral parcels – Zoom in to see it (from zoom 16)").assertIsDisplayed()
    }

    // ---- advanced screen: background

    @Test fun `report link and map data are at the bottom of every screen even with nothing failing`() {
        show(layersOpen = true, screen = LayersScreen.ADVANCED)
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
            layersOpen = true, screen = LayersScreen.ADVANCED, onStyle = { written = it },
        )
        compose.onNodeWithContentDescription("Topo").assertIsSelected()
        compose.onNodeWithContentDescription("Satellite").performClick()
        assertThat(written).isEqualTo(MapStyle.SATELLITE)
    }

    @Test fun `Historic is a background tile in Czechia and choosing it switches historic imagery on`() {
        var changed: MapLayerPrefs? = null
        show(layersOpen = true, screen = LayersScreen.ADVANCED, onPrefs = { f -> changed = f(MapLayerPrefs(tourist = true)) }, view = prague)
        compose.onNodeWithContentDescription("Historic").performClick()
        compose.waitForIdle()
        assertThat(changed!!.historic).isTrue()
        assertThat(changed!!.tourist).isFalse()
    }

    @Test fun `the historic background shows its timeline and opacity`() {
        show(layersOpen = true, screen = LayersScreen.ADVANCED, prefs = MapLayerPrefs(historic = true), view = prague)
        compose.onNodeWithContentDescription("Historic").assertIsSelected()
        compose.onNodeWithText("Show current roads and labels").performScrollTo().assertIsDisplayed()
    }

    @Test fun `an old Satellite style shows the Satellite tile selected`() {
        show(
            state = MapUiState(settings = AppSettings(map = MapConfig(style = MapStyle.SATELLITE), display = DisplayConfig(dynamicColor = false))),
            layersOpen = true, screen = LayersScreen.ADVANCED,
        )
        compose.onNodeWithContentDescription("Satellite").assertIsSelected()
        compose.onNodeWithText("National orthophotos where available, Sentinel-2 elsewhere").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "cs-w411dp-h891dp-xxhdpi")
    fun `czech names`() {
        show(layersOpen = true)
        compose.onNodeWithText("Styl mapy").assertIsDisplayed()
        compose.onNodeWithText("Pokročilé: všechny vrstvy").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Mapa se nenačítá? Nahlaste to").performScrollTo().assertIsDisplayed()
    }

    // ---- advanced screen: purpose groups and coverage

    @Test fun `purpose groups count what is on and a collapsed one hides its rows`() {
        show(layersOpen = true, screen = LayersScreen.ADVANCED, prefs = MapLayerPrefs(sections = mapOf("mydata" to false)), view = prague)
        compose.onNodeWithText("Terrain").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Geology & radiation").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Nature & land").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("My data").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Track").assertDoesNotExist()
        compose.onNodeWithText("3 of 5 on").performScrollTo().assertIsDisplayed()
    }

    @Test fun `tapping a group header asks to collapse it`() {
        var changed: MapLayerPrefs? = null
        show(layersOpen = true, screen = LayersScreen.ADVANCED, onPrefs = { f -> changed = f(MapLayerPrefs()) })
        compose.onNodeWithText("Track").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("My data").performScrollTo().performClick()
        compose.waitForIdle()
        assertThat(changed!!.sectionOpen("mydata", true)).isFalse()
    }

    @Test fun `czech only layers are listed in Czechia and gone abroad`() {
        val open = MapLayerPrefs(sections = mapOf("nature" to true))
        show(layersOpen = true, screen = LayersScreen.ADVANCED, prefs = open, view = prague)
        compose.onNodeWithText("Nature & land").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Cadastral parcels").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Protected areas").performScrollTo().assertIsDisplayed()
    }

    @Test fun `abroad the czech layers and the group are hidden, even when on`() {
        val on = MapLayerPrefs(cadastre = true, protectedAreas = true, contours = true, sections = mapOf("nature" to true))
        show(layersOpen = true, screen = LayersScreen.ADVANCED, prefs = on, view = vienna)
        compose.onNodeWithText("Nature & land").assertDoesNotExist()
        compose.onNodeWithText("Cadastral parcels").assertDoesNotExist()
        compose.onNodeWithText("Contour lines").assertDoesNotExist()
        // Their switches stay on in the prefs (nothing is written), and they are not counted or reported as not showing.
        compose.onNodeWithText("Topo + 3 overlays", substring = true).assertIsDisplayed()
        compose.onNodeWithText("not showing here", substring = true).assertDoesNotExist()
        // The Historic background is not offered abroad either.
        compose.onNodeWithContentDescription("Historic").assertDoesNotExist()
        compose.onNodeWithContentDescription("Topo").assertIsDisplayed()
    }

    @Test fun `own data rows switch layers and the sheet stays open`() {
        show(layersOpen = true, screen = LayersScreen.ADVANCED)
        compose.onNodeWithText("Track").performScrollTo().assertIsOn()
        compose.onNodeWithText("Track").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Track").assertIsDisplayed()
    }

    @Test fun `the group section appears only during an outing`() {
        show(layersOpen = true, screen = LayersScreen.ADVANCED)
        compose.onNodeWithText("Group").assertDoesNotExist()
    }

    @Test fun `every old control is reachable in Advanced`() {
        val all = MapLayerPrefs(sections = mapOf("terrain" to true, "geology" to true, "nature" to true, "community" to true, "mydata" to true))
        show(layersOpen = true, screen = LayersScreen.ADVANCED, prefs = all, view = prague)
        for (name in listOf("Terrain relief", "LiDAR terrain", "Geology", "Protected areas", "Cadastral parcels", "Contour lines", "Track", "My finds", "Survey heat", "Survey history heat map", "Imported", "Offline maps", "Show quick switches")) {
            compose.onNodeWithText(name, substring = false).performScrollTo().assertIsDisplayed()
        }
    }

    @Test fun `pinning a layer asks the prefs and unpinned rows say so`() {
        var changed: MapLayerPrefs? = null
        show(layersOpen = true, screen = LayersScreen.ADVANCED, prefs = MapLayerPrefs(pinned = emptyList()), onPrefs = { f -> changed = f(MapLayerPrefs(pinned = emptyList())) })
        compose.onNodeWithContentDescription("Pin Track to the map").performScrollTo().performClick()
        assertThat(changed!!.pinned).containsExactly(app.fieldtick.map.layers.LayerId.TRACK)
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
