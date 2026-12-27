package app.fieldtick.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.map.BaseMap
import app.fieldtick.map.DoseColorScale
import app.fieldtick.map.MapFind
import app.fieldtick.map.MapTrackPoint
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DisplayConfig
import app.fieldtick.community.data.CommunityImageLoader
import app.fieldtick.community.ui.CommunityActions
import app.fieldtick.community.ui.CommunityUiState
import app.fieldtick.community.ui.LocalCommunityImageLoader
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.sin

/**
 * The Map tab with the Žhavá místa community layer (same map, same controls; MapLibre replaced by
 * the schematic renderer, which also draws the layer's diamonds/squares). Record with
 * `./gradlew :app:testDebugUnitTest -Proborazzi.test.record=true --tests '*MapZhavaScreenshotTest*'`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class MapZhavaScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private val fakePhotos = CommunityImageLoader { url, _ ->
        val bmp = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val h = url.hashCode()
        val a = 0xFF000000.toInt() or (0x6B4F2A + (h and 0x1F1F1F))
        val b = 0xFF000000.toInt() or (0xC9B27A - (h and 0x0F0F0F))
        c.drawRect(0f, 0f, 320f, 240f, Paint().apply { shader = LinearGradient(0f, 0f, 320f, 240f, a, b, Shader.TileMode.CLAMP) })
        c.drawCircle(160f, 130f, 56f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3D3A35.toInt() })
        c.drawCircle(148f, 120f, 16f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF8FA33B.toInt() })
        bmp
    }

    private val scale = DoseColorScale(backgroundMicroSvH = 0.11)

    /** The user's own survey around the same dump: track, finds, position. */
    private fun mapState() = MapUiState(
        baseMap = BaseMap.TOPO,
        track = (0 until 120).map { i ->
            val t = i / 119.0
            val v = 0.12 + 1.6 * kotlin.math.exp(-((t - 0.55) * 9).let { it * it })
            MapTrackPoint(49.6955 + t * 0.006, 13.946 + sin(t * 5) * 0.002 + t * 0.008, v, if (v >= 1) AlarmLevel.NOTICE else AlarmLevel.NONE, i * 1000L)
        },
        finds = ZhavaSamples.ownFinds.map { MapFind(it.id, it.lat, it.lon, it.title, it.microSvH, if ((it.microSvH ?: 0.0) >= 1) AlarmLevel.NOTICE else AlarmLevel.NONE) },
        position = ZhavaSamples.position,
        colorScale = scale,
    )

    private fun shoot(
        name: String,
        zhava: CommunityUiState,
        dark: Boolean = false,
        qualifiers: String? = null,
        display: DisplayConfig = DisplayConfig(dynamicColor = false),
        layersOpen: Boolean = false,
        state: MapUiState = mapState(),
        fontScale: Float = 1f,
    ) {
        RuntimeEnvironment.setFontScale(fontScale)
        qualifiers?.let { RuntimeEnvironment.setQualifiers(it) }
        if (dark) RuntimeEnvironment.setQualifiers("+night")
        compose.mainClock.autoAdvance = false
        compose.setContent {
            FieldTickTheme(
                display = display,
                darkTheme = dark,
                colorScheme = if (display.sunlightMode) null else if (dark) FieldTickPalettes.dark else FieldTickPalettes.light,
            ) {
                CompositionLocalProvider(LocalInspectionMode provides true, LocalCommunityImageLoader provides fakePhotos) {
                    Surface(Modifier.fillMaxSize()) {
                        MapContent(
                            state = state,
                            onFindClick = {},
                            onLongPress = {},
                            onViewport = {},
                            onCloseFocus = {},
                            onOpenOfflineMaps = {},
                            community = zhava,
                            nowMs = ZhavaSamples.NOW,
                            layersOpen = layersOpen,
                            communityActions = CommunityActions(onOpenOwnFind = {}),
                        )
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/map_zhava_$name.png")
    }

    @Test fun layerOn() = shoot("layer_on", ZhavaSamples.overview())
    @Test fun layerOnDark() = shoot("layer_on_dark", ZhavaSamples.overview(), dark = true)
    @Test fun layerOff() = shoot("layer_off", ZhavaSamples.off())
    @Test fun layersSheet() = shoot("layers_sheet", ZhavaSamples.overview(), layersOpen = true)
    @Test fun layersSheetCs() = shoot("layers_sheet_cs", ZhavaSamples.overview(), layersOpen = true, qualifiers = "+cs")
    @Test fun intro() = shoot("intro", ZhavaSamples.intro())
    @Test fun pointDetail() = shoot("point_detail", ZhavaSamples.pointSelected())
    @Test fun pointDetailDark() = shoot("point_detail_dark", ZhavaSamples.pointSelected(), dark = true)
    @Test fun pointDetailCs() = shoot("point_detail_cs", ZhavaSamples.pointSelected(), qualifiers = "+cs")
    @Test fun pointDetailSunlight() = shoot("point_detail_sunlight", ZhavaSamples.pointSelected(), display = DisplayConfig(sunlightMode = true, dynamicColor = false))
    @Test fun pointDetailFull() = shoot("point_detail_full", ZhavaSamples.pointSelected(), qualifiers = "w411dp-h1900dp-xhdpi")
    @Test fun routeDetail() = shoot("route_detail", ZhavaSamples.routeSelected())
    @Test fun stationDetail() = shoot("station_detail", ZhavaSamples.stationSelected())
    @Test fun spectrumDetail() = shoot("spectrum_detail", ZhavaSamples.spectrumSelected())
    @Test fun nearMe() = shoot("near_me", ZhavaSamples.nearMe())
    @Test fun nearMeSk() = shoot("near_me_sk", ZhavaSamples.nearMe(), qualifiers = "+sk")
    @Test fun legend() = shoot("legend", ZhavaSamples.legend())
    @Test fun routesPanel() = shoot("routes_panel", ZhavaSamples.routesPanel())
    @Test fun search() = shoot("search", ZhavaSamples.search())
    @Test fun offlineCached() = shoot("offline_cached", ZhavaSamples.offlineCached())
    @Test fun empty() = shoot("empty_offline", ZhavaSamples.empty())
    @Test fun heatmap() = shoot("heatmap", ZhavaSamples.heatmap())
    @Test fun glove() = shoot("glove", ZhavaSamples.overview(), display = DisplayConfig(gloveMode = true, dynamicColor = false))
    @Test fun layerOnSunlight() = shoot("layer_on_sunlight", ZhavaSamples.overview(), display = DisplayConfig(sunlightMode = true, dynamicColor = false))
    @Test fun layerOnCs() = shoot("layer_on_cs", ZhavaSamples.overview(), qualifiers = "+cs")
    @Test fun layerOffDark() = shoot("layer_off_dark", ZhavaSamples.off(), dark = true)
    @Test fun landscapeOverview() = shoot("landscape_overview", ZhavaSamples.overview(), qualifiers = "w891dp-h411dp-land-xxhdpi")
    @Test fun gloveLandscape() = shoot(
        "glove_landscape",
        ZhavaSamples.overview(),
        qualifiers = "w891dp-h411dp-land-xxhdpi",
        display = DisplayConfig(gloveMode = true, dynamicColor = false),
    )
    /** The floating controls on their own in heading-up mode: compass shown, locate FAB in its third state. */
    @Test fun controlsHeadingUp() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = false, colorScheme = FieldTickPalettes.light) {
                Surface(color = androidx.compose.ui.graphics.Color(0xFFE2E5DC)) {
                    androidx.compose.foundation.layout.Row(
                        Modifier.padding(24.dp),
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(16.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.Bottom,
                    ) {
                        for (glove in listOf(false, true)) {
                            for (follow in listOf(false, true)) {
                                app.fieldtick.map.ui.MapControls(
                                    controller = app.fieldtick.map.ui.rememberSurveyMapController(),
                                    followPosition = follow,
                                    hasPosition = true,
                                    onFollowPositionChange = {},
                                    orientation = if (follow) app.fieldtick.map.MapOrientation.HEADING_UP else app.fieldtick.map.MapOrientation.NORTH_UP,
                                    onOrientationChange = {},
                                    gloveMode = glove,
                                )
                            }
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/map_zhava_controls.png")
    }
    private fun live() = mapState().copy(liveDoseRateMicroSvH = 0.24, recording = true, surveying = true)
    private fun navigating() = mapState().copy(
        focus = MapFocus.Target(ZhavaSamples.position.lat + 0.0012, ZhavaSamples.position.lon + 0.0018, "Odval u potoka 10"),
    )
    @Test fun layerOnLive() = shoot("layer_on_live", ZhavaSamples.overview(), state = live())
    @Test fun layerOffLive() = shoot("layer_off_live", ZhavaSamples.off(), state = live())
    @Test fun navigateTo() = shoot("navigate_to", ZhavaSamples.overview(), state = navigating())
    @Test fun navigateToLandscape() = shoot("navigate_to_landscape", ZhavaSamples.overview(), state = navigating(), qualifiers = "w891dp-h411dp-land-xxhdpi")
    /** A landscape phone minus its navigation rail: narrower than the wide layout's 700 dp. */
    @Test fun shortLandscape() = shoot("short_landscape", ZhavaSamples.overview(), state = live(), qualifiers = "w680dp-h360dp-land-xxhdpi")
    @Test fun landscape() = shoot("landscape", ZhavaSamples.pointSelected(), qualifiers = "w891dp-h411dp-land-xxhdpi")

    // --- Polish matrix: the Zhava zones, info sheets and states at font 1.5 (cs / sk) and on a tablet, plus dark -------------------------
    private val tablet = "w1000dp-h700dp-xhdpi"
    @Test fun polishOverviewCsFont() = shoot("p_overview_cs_font15", ZhavaSamples.overview(), qualifiers = "+cs", fontScale = 1.5f)
    @Test fun polishOverviewTablet() = shoot("p_overview_tablet", ZhavaSamples.overview(), qualifiers = tablet)
    @Test fun polishPointCsFont() = shoot("p_point_cs_font15", ZhavaSamples.pointSelected(), qualifiers = "+cs", fontScale = 1.5f)
    @Test fun polishPointTablet() = shoot("p_point_tablet", ZhavaSamples.pointSelected(), qualifiers = tablet)
    @Test fun polishNearMeCsFont() = shoot("p_nearme_cs_font15", ZhavaSamples.nearMe(), qualifiers = "+cs", fontScale = 1.5f)
    @Test fun polishNearMeDark() = shoot("p_nearme_dark", ZhavaSamples.nearMe(), dark = true)
    @Test fun polishSearchCsFont() = shoot("p_search_cs_font15", ZhavaSamples.search(), qualifiers = "+cs", fontScale = 1.5f)
    @Test fun polishSearchDark() = shoot("p_search_dark", ZhavaSamples.search(), dark = true)
    @Test fun polishSearchTablet() = shoot("p_search_tablet", ZhavaSamples.search(), qualifiers = tablet)
    @Test fun polishEmptyCsFont() = shoot("p_empty_cs_font15", ZhavaSamples.empty(), qualifiers = "+cs", fontScale = 1.5f)
    @Test fun polishEmptyDark() = shoot("p_empty_dark", ZhavaSamples.empty(), dark = true)
    @Test fun polishOfflineCachedDark() = shoot("p_offline_cached_dark", ZhavaSamples.offlineCached(), dark = true)
    @Test fun polishOfflineCachedCsFont() = shoot("p_offline_cached_cs_font15", ZhavaSamples.offlineCached(), qualifiers = "+cs", fontScale = 1.5f)
    @Test fun polishIntroCsFont() = shoot("p_intro_cs_font15", ZhavaSamples.intro(), qualifiers = "+cs", fontScale = 1.5f)
    @Test fun polishIntroDark() = shoot("p_intro_dark", ZhavaSamples.intro(), dark = true)
    @Test fun polishNavigateCsFont() = shoot("p_navigate_cs_font15", ZhavaSamples.overview(), state = navigating(), qualifiers = "+cs", fontScale = 1.5f)
    @Test fun polishNavigateDark() = shoot("p_navigate_dark", ZhavaSamples.overview(), state = navigating(), dark = true)
    @Test fun polishNavigateTablet() = shoot("p_navigate_tablet", ZhavaSamples.overview(), state = navigating(), qualifiers = tablet)
    @Test fun polishLegendCsFont() = shoot("p_legend_cs_font15", ZhavaSamples.legend(), qualifiers = "+cs", fontScale = 1.5f)
    @Test fun polishLegendDark() = shoot("p_legend_dark", ZhavaSamples.legend(), dark = true)
}
