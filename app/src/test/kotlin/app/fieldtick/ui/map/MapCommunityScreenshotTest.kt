package app.fieldtick.ui.map

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import app.fieldtick.community.ui.CommunityActions
import app.fieldtick.community.ui.CommunityUiState
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.map.BaseMap
import app.fieldtick.map.DoseColorScale
import app.fieldtick.map.MapFind
import app.fieldtick.map.MapTrackPoint
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DisplayConfig
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Map tab with both community sources on: Žhavá místa (diamonds, squares) and Safecast
 * (hexagons). MapLibre cannot render in Robolectric, so the schematic stand-in draws the markers on a
 * grid: the background is not what the device shows. Record with
 * `./gradlew :app:testDebugUnitTest -Proborazzi.test.record=true --tests '*MapCommunityScreenshotTest*'`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class MapCommunityScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun mapState() = MapUiState(
        baseMap = BaseMap.TOPO,
        // The same survey as the Žhavá shots (the schematic stand-in frames the user's own track).
        track = (0 until 120).map { i ->
            val t = i / 119.0
            val v = 0.12 + 1.6 * kotlin.math.exp(-((t - 0.55) * 9).let { it * it })
            MapTrackPoint(49.6955 + t * 0.006, 13.946 + kotlin.math.sin(t * 5) * 0.002 + t * 0.008, v, if (v >= 1) AlarmLevel.NOTICE else AlarmLevel.NONE, i * 1000L)
        },
        finds = ZhavaSamples.ownFinds.map { MapFind(it.id, it.lat, it.lon, it.title, it.microSvH, if ((it.microSvH ?: 0.0) >= 1) AlarmLevel.NOTICE else AlarmLevel.NONE) },
        position = ZhavaSamples.position,
        colorScale = DoseColorScale(backgroundMicroSvH = 0.11),
    )

    private fun shoot(name: String, community: CommunityUiState, dark: Boolean = false, qualifiers: String? = null, layersOpen: Boolean = false) {
        qualifiers?.let { RuntimeEnvironment.setQualifiers(it) }
        if (dark) RuntimeEnvironment.setQualifiers("+night")
        compose.mainClock.autoAdvance = false
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = dark, colorScheme = if (dark) FieldTickPalettes.dark else FieldTickPalettes.light) {
                CompositionLocalProvider(LocalInspectionMode provides true) {
                    Surface(Modifier.fillMaxSize()) {
                        MapContent(
                            state = mapState(),
                            onFindClick = {}, onLongPress = {}, onViewport = {}, onCloseFocus = {}, onOpenOfflineMaps = {},
                            community = community,
                            communityActions = CommunityActions(onOpenOwnFind = {}),
                            nowMs = ZhavaSamples.NOW,
                            layersOpen = layersOpen,
                        )
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/map_community_$name.png")
    }

    @Test fun both() = shoot("both", ZhavaSamples.both())
    @Test fun bothDark() = shoot("both_dark", ZhavaSamples.both(), dark = true)
    @Test fun bothRoutes() = shoot("both_routes", ZhavaSamples.bothRoutes())
    @Test fun bothRoutesDark() = shoot("both_routes_dark", ZhavaSamples.bothRoutes(), dark = true)
    @Test fun bothRoutesLandscape() = shoot("both_routes_landscape", ZhavaSamples.bothRoutes(), qualifiers = "w891dp-h411dp-land-xxhdpi")
    @Test fun bothCs() = shoot("both_cs", ZhavaSamples.both(), qualifiers = "+cs")
    @Test fun layersSheet() = shoot("layers_sheet", ZhavaSamples.bothLayersSheet(), layersOpen = true)
    @Test fun layersSheetSk() = shoot("layers_sheet_sk", ZhavaSamples.bothLayersSheet(), layersOpen = true, qualifiers = "+sk")
    @Test fun safecastPoint() = shoot("safecast_point", ZhavaSamples.safecastPointSelected())
    @Test fun safecastPointCs() = shoot("safecast_point_cs", ZhavaSamples.safecastPointSelected(), qualifiers = "+cs")
    @Test fun bfsPoint() = shoot("bfs_point", ZhavaSamples.bfsPointSelected())
    @Test fun bfsPointCs() = shoot("bfs_point_cs", ZhavaSamples.bfsPointSelected(), qualifiers = "+cs")
    @Test fun safecastDrive() = shoot("safecast_drive", ZhavaSamples.safecastDriveSelected())
    @Test fun nearMe() = shoot("near_me", ZhavaSamples.nearMeBoth())
    @Test fun legend() = shoot("legend", ZhavaSamples.legendBoth())
    @Test fun legendDark() = shoot("legend_dark", ZhavaSamples.legendBoth(), dark = true)
    @Test fun legendCs() = shoot("legend_cs", ZhavaSamples.legendBoth(), qualifiers = "+cs")
    @Test fun legendSk() = shoot("legend_sk", ZhavaSamples.legendBoth(), qualifiers = "+sk")
    @Test fun layersSheetFull() = shoot("layers_sheet_full", ZhavaSamples.bothLayersSheet(), layersOpen = true, qualifiers = "w411dp-h2400dp-xhdpi")
    @Test fun safecastIntro() = shoot("safecast_intro", ZhavaSamples.safecastIntro())
    @Test fun needZoom() = shoot("need_zoom", ZhavaSamples.safecastNeedZoom())
}
