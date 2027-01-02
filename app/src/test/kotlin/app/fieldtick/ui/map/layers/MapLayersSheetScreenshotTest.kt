package app.fieldtick.ui.map.layers

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.map.MapFind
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
 * The two pages of the map's layers window (Base map and Prospecting layers) in light, dark and Czech, plus the Map tab with the quick
 * chips and the Legend pill. Capture only: nothing here is compared against recorded images (record with
 * `-Proborazzi.test.record=true --tests '*MapLayersSheetScreenshotTest*'` when the design is final).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class MapLayersSheetScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun state(style: MapStyle = MapStyle.TOPO) = MapUiState(
        finds = listOf(MapFind("7", 49.0, 17.0, "Dump north", 2.4, AlarmLevel.NOTICE, wallMs = 1_766_000_000_000L)),
        settings = AppSettings(map = MapConfig(style = style), display = DisplayConfig(dynamicColor = false)),
    )

    private fun shoot(name: String, open: Boolean, page: LayersPage, dark: Boolean = false, qualifiers: String? = null, style: MapStyle = MapStyle.TOPO, fontScale: Float = 1f, prefs: app.fieldtick.ui.map.layers.MapLayerPrefs = app.fieldtick.ui.map.layers.MapLayerPrefs()) {
        qualifiers?.let { RuntimeEnvironment.setQualifiers(it) }
        RuntimeEnvironment.setFontScale(fontScale)
        if (dark) RuntimeEnvironment.setQualifiers("+night")
        compose.mainClock.autoAdvance = false
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = dark, colorScheme = if (dark) FieldTickPalettes.dark else FieldTickPalettes.light) {
                CompositionLocalProvider(LocalInspectionMode provides true, LocalMapSurface provides { _, m -> Box(m.fillMaxSize()) }) {
                    Surface(Modifier.fillMaxSize()) {
                        MapContent(
                            state = state(style), onFindClick = {}, onLongPress = {}, onViewport = {}, onCloseFocus = {}, onOpenOfflineMaps = {},
                            layersOpen = open, layersPage = page, layerPrefs = prefs,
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

    @Test fun baseMap() = shoot("base", true, LayersPage.BASE_MAP)
    @Test fun baseMapSatellite() = shoot("base_satellite", true, LayersPage.BASE_MAP, style = MapStyle.SATELLITE)
    @Test fun baseMapDark() = shoot("base_dark", true, LayersPage.BASE_MAP, dark = true)
    @Test fun baseMapCs() = shoot("base_cs", true, LayersPage.BASE_MAP, qualifiers = "+cs")
    @Test fun baseMapCsFont15() = shoot("base_cs_font15", true, LayersPage.BASE_MAP, qualifiers = "+cs", fontScale = 1.5f)
    @Test fun prospectingDarkTablet() = shoot("prospecting_dark_tablet", true, LayersPage.PROSPECTING, dark = true, qualifiers = "w1000dp-h700dp-xhdpi")
    @Test fun chipsLegendTablet() = shoot("chips_legend_tablet", false, LayersPage.PROSPECTING, qualifiers = "w1000dp-h700dp-xhdpi")
    @Test fun prospecting() = shoot("prospecting", true, LayersPage.PROSPECTING)
    @Test fun prospectingDark() = shoot("prospecting_dark", true, LayersPage.PROSPECTING, dark = true)
    @Test fun prospectingCs() = shoot("prospecting_cs", true, LayersPage.PROSPECTING, qualifiers = "+cs")
    @Test fun mapWithChipsAndLegend() = shoot("chips_legend", false, LayersPage.PROSPECTING)
    @Test fun mapWithChipsAndLegendCs() = shoot("chips_legend_cs", false, LayersPage.PROSPECTING, qualifiers = "+cs")

    private val legend = app.fieldtick.ui.map.layers.MapLayerPrefs(legendOpen = true)
    @Test fun legendOpenLight() = shoot("legend_open", false, LayersPage.PROSPECTING, prefs = legend)
    @Test fun legendOpenDark() = shoot("legend_open_dark", false, LayersPage.PROSPECTING, dark = true, prefs = legend)
    @Test fun legendOpenCsFont() = shoot("legend_open_cs_font15", false, LayersPage.PROSPECTING, qualifiers = "+cs", fontScale = 1.5f, prefs = legend)
    @Test fun legendOpenTablet() = shoot("legend_open_tablet", false, LayersPage.PROSPECTING, qualifiers = "w1000dp-h700dp-xhdpi", prefs = legend)
    @Test fun baseMapDarkTablet() = shoot("base_dark_tablet", true, LayersPage.BASE_MAP, dark = true, qualifiers = "w1000dp-h700dp-xhdpi")
}
