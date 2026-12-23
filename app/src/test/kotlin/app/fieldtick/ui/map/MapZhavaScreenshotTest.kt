package app.fieldtick.ui.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.layout.fillMaxSize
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
    ) {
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
                            state = mapState(),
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
    @Test fun landscape() = shoot("landscape", ZhavaSamples.pointSelected(), qualifiers = "w891dp-h411dp-land-xxhdpi")
}
