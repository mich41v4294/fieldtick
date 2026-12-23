package app.fieldtick.ui.map

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.junit4.createComposeRule
import app.fieldtick.map.BaseMap
import app.fieldtick.map.DoseColorScale
import app.fieldtick.map.MapFind
import app.fieldtick.map.MapTrackPoint
import app.fieldtick.map.ui.LocalSchematicTopoBackdrop
import app.fieldtick.model.AlarmLevel
import app.fieldtick.screenshotkit.PhoneTab
import app.fieldtick.screenshotkit.ReadmeShots
import app.fieldtick.screenshotkit.readmePhone
import app.fieldtick.community.data.CommunityImageLoader
import app.fieldtick.community.ui.CommunityActions
import app.fieldtick.community.ui.LocalCommunityImageLoader
import kotlin.math.exp
import kotlin.math.sin
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * README screenshots of the Map tab: own track and finds plus the Žhavá místa community layer.
 * MapLibre cannot render under Robolectric, so the map is the schematic renderer over the
 * decorative topographic backdrop (invented terrain, not real map data).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = ReadmeShots.PHONE)
class MapReadmeShots {
    @get:Rule val compose = createComposeRule()

    private val noPhotos = CommunityImageLoader { _, _ -> null }

    /** A survey walk over a dump with a hotspot in the middle, the user's finds and position. */
    private fun mapState(): MapUiState {
        val scale = DoseColorScale(backgroundMicroSvH = 0.11)
        return MapUiState(
            baseMap = BaseMap.TOPO,
            track = (0 until 160).map { i ->
                val t = i / 159.0
                val v = 0.12 + 1.6 * exp(-((t - 0.55) * 9).let { it * it })
                MapTrackPoint(49.6925 + t * 0.012, 13.940 + sin(t * 7) * 0.004 + t * 0.016, v, if (v >= 1) AlarmLevel.NOTICE else AlarmLevel.NONE, i * 1000L)
            },
            finds = ZhavaSamples.ownFinds.map {
                MapFind(it.id, it.lat, it.lon, it.title, it.microSvH, if ((it.microSvH ?: 0.0) >= 1) AlarmLevel.NOTICE else AlarmLevel.NONE)
            },
            position = ZhavaSamples.position,
            colorScale = scale,
        )
    }

    private fun shoot(name: String, dark: Boolean) = compose.readmePhone(name, PhoneTab.MAP, dark = dark) {
        CompositionLocalProvider(
            LocalInspectionMode provides true,
            LocalSchematicTopoBackdrop provides true,
            LocalCommunityImageLoader provides noPhotos,
        ) {
            MapContent(
                state = mapState(),
                onFindClick = {},
                onLongPress = {},
                onViewport = {},
                onCloseFocus = {},
                onOpenOfflineMaps = {},
                community = ZhavaSamples.overview(),
                nowMs = ZhavaSamples.NOW,
                layersOpen = false,
                communityActions = CommunityActions(onOpenOwnFind = {}),
            )
        }
    }

    @Test fun mapLight() = shoot("phone_map", dark = false)

    @Test fun mapDark() = shoot("phone_map_dark", dark = true)
}
