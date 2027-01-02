package app.fieldtick.ui.map.layers

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.geo.GeoBounds
import app.fieldtick.geo.GeoPoint
import app.fieldtick.map.MapFind
import app.fieldtick.map.MapViewport
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AppSettings
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.MapConfig
import app.fieldtick.model.MapStyle
import app.fieldtick.ui.map.LocalMapSurface
import app.fieldtick.ui.map.MapContent
import app.fieldtick.ui.map.MapUiState
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The map's layers window (styles and Advanced) in light, dark, Czech, Czech and Slovak at font scale 1.5, and at font scale 2.0, in Czechia and abroad, plus the Map tab with the quick
 * chips and the Legend pill. Capture only: nothing here is compared against recorded images (record with
 * `-Proborazzi.test.record=true --tests '*MapLayersSheetScreenshotTest*'` when the design is final).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class MapLayersSheetScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun viewport(lat: Double, lon: Double) = MapViewport(GeoBounds(lat - 0.05, lon - 0.08, lat + 0.05, lon + 0.08), 13.0, GeoPoint(lat, lon), 0.0)
    private val prague = viewport(50.08, 14.42)
    private val vienna = viewport(48.21, 16.37)

    private fun state(style: MapStyle = MapStyle.TOPO) = MapUiState(
        finds = listOf(MapFind("7", 49.0, 17.0, "Dump north", 2.4, AlarmLevel.NOTICE, wallMs = 1_766_000_000_000L)),
        settings = AppSettings(map = MapConfig(style = style), display = DisplayConfig(dynamicColor = false)),
    )

    private fun shoot(name: String, open: Boolean, screen: LayersScreen, dark: Boolean = false, qualifiers: String? = null, style: MapStyle = MapStyle.TOPO, fontScale: Float = 1f, prefs: app.fieldtick.ui.map.layers.MapLayerPrefs = app.fieldtick.ui.map.layers.MapLayerPrefs(), view: MapViewport? = null) {
        qualifiers?.let { RuntimeEnvironment.setQualifiers(it) }
        RuntimeEnvironment.setFontScale(fontScale)
        if (dark) RuntimeEnvironment.setQualifiers("+night")
        compose.mainClock.autoAdvance = false
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = dark, colorScheme = if (dark) FieldTickPalettes.dark else FieldTickPalettes.light) {
                CompositionLocalProvider(LocalInspectionMode provides true, LocalMapSurface provides { p, m ->
                    Box(m.fillMaxSize())
                    LaunchedEffect(Unit) { view?.let(p.onViewportChange) }
                }) {
                    Surface(Modifier.fillMaxSize()) {
                        MapContent(
                            state = state(style), onFindClick = {}, onLongPress = {}, onViewport = {}, onCloseFocus = {}, onOpenOfflineMaps = {},
                            layersOpen = open, layersScreen = screen, layerPrefs = prefs,
                        )
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/map_layers_$name.png")
    }

    private fun shootFooter(name: String, failing: Boolean) {
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = false, colorScheme = FieldTickPalettes.light) {
                Surface(Modifier.fillMaxWidth()) {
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
        }
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/map_layers_footer_$name.png")
    }

    @Test fun footerOk() = shootFooter("ok", false)
    @Test fun footerFailing() = shootFooter("failing", true)

    private val terrainOn = app.fieldtick.ui.map.layers.MapLayerPrefs(
        lidar = true, terrain = true, geology = true, protectedAreas = true, cadastre = true, activeStyle = "prospecting",
        sections = mapOf("terrain" to true, "geology" to true, "nature" to true, "community" to true),
    )

    @Test fun styles() = shoot("styles", true, LayersScreen.STYLES)
    @Test fun stylesDark() = shoot("styles_dark", true, LayersScreen.STYLES, dark = true)
    @Test fun stylesCs() = shoot("styles_cs", true, LayersScreen.STYLES, qualifiers = "+cs")
    @Test fun stylesCsFont15() = shoot("styles_cs_font15", true, LayersScreen.STYLES, qualifiers = "+cs", fontScale = 1.5f, prefs = terrainOn, view = prague)
    @Test fun stylesSkFont15() = shoot("styles_sk_font15", true, LayersScreen.STYLES, qualifiers = "+sk", fontScale = 1.5f, prefs = terrainOn, view = prague)
    @Test fun stylesFont20() = shoot("styles_font20", true, LayersScreen.STYLES, fontScale = 2f)
    @Test fun stylesWithChanges() = shoot("styles_changes", true, LayersScreen.STYLES, prefs = terrainOn, view = prague)
    @Test fun stylesAbroad() = shoot("styles_abroad", true, LayersScreen.STYLES, prefs = terrainOn, view = vienna)
    @Test fun advanced() = shoot("advanced", true, LayersScreen.ADVANCED, view = prague)
    @Test fun advancedCz() = shoot("advanced_cz", true, LayersScreen.ADVANCED, prefs = terrainOn, view = prague)
    @Test fun advancedAbroad() = shoot("advanced_abroad", true, LayersScreen.ADVANCED, prefs = terrainOn, view = vienna)
    @Test fun advancedDark() = shoot("advanced_dark", true, LayersScreen.ADVANCED, dark = true, prefs = terrainOn, view = prague)
    @Test fun advancedCs() = shoot("advanced_cs", true, LayersScreen.ADVANCED, qualifiers = "+cs", prefs = terrainOn, view = prague)
    @Test fun advancedFont20() = shoot("advanced_font20", true, LayersScreen.ADVANCED, fontScale = 2f, view = prague)
    @Test fun advancedSatellite() = shoot("advanced_satellite", true, LayersScreen.ADVANCED, style = MapStyle.SATELLITE)
    @Test fun advancedHistoric() = shoot("advanced_historic", true, LayersScreen.ADVANCED, prefs = app.fieldtick.ui.map.layers.MapLayerPrefs(historic = true, lidar = true, lidarOpacity = 1f, geology = true), view = prague)
    @Test fun advancedTablet() = shoot("advanced_tablet", true, LayersScreen.ADVANCED, dark = true, qualifiers = "w1000dp-h700dp-xhdpi", view = prague)
    @Test fun chipsLegendTablet() = shoot("chips_legend_tablet", false, LayersScreen.STYLES, qualifiers = "w1000dp-h700dp-xhdpi")
    @Test fun mapWithChipsAndLegend() = shoot("chips_legend", false, LayersScreen.STYLES)
    @Test fun mapWithChipsAndLegendCs() = shoot("chips_legend_cs", false, LayersScreen.STYLES, qualifiers = "+cs")

    private val legend = app.fieldtick.ui.map.layers.MapLayerPrefs(legendOpen = true)
    @Test fun legendOpenLight() = shoot("legend_open", false, LayersScreen.STYLES, prefs = legend)
    @Test fun legendOpenDark() = shoot("legend_open_dark", false, LayersScreen.STYLES, dark = true, prefs = legend)
    @Test fun legendOpenCsFont() = shoot("legend_open_cs_font15", false, LayersScreen.STYLES, qualifiers = "+cs", fontScale = 1.5f, prefs = legend)
    @Test fun legendOpenTablet() = shoot("legend_open_tablet", false, LayersScreen.STYLES, qualifiers = "w1000dp-h700dp-xhdpi", prefs = legend)
}
