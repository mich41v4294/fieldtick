package app.fieldtick.ui.map

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.junit4.createComposeRule
import app.fieldtick.groupui.model.GroupStripUi
import app.fieldtick.groupui.model.MemberUi
import app.fieldtick.groupui.model.SyncUi
import app.fieldtick.map.BaseMap
import app.fieldtick.map.DoseColorScale
import app.fieldtick.map.GroupMapFind
import app.fieldtick.map.GroupMapMember
import app.fieldtick.map.GroupMapState
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapFind
import app.fieldtick.map.MapPosition
import app.fieldtick.map.MapTrackPoint
import app.fieldtick.map.ui.LocalSchematicTopoBackdrop
import app.fieldtick.model.AlarmLevel
import app.fieldtick.screenshotkit.PhoneTab
import app.fieldtick.screenshotkit.ReadmeShots
import app.fieldtick.screenshotkit.readmePhone
import kotlin.math.sin
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Store/README shots of group mode: the Map tab with three friends (one with no recent news), their tracks, two shared
 * finds and the members strip with the calm sync line. Everything is invented: names, route and coordinates (a made-up
 * walk in the Ore Mountains area). Scenes `phone_group` (light) and `phone_group_dark`; the store pipeline picks them up.
 * MapLibre cannot render under Robolectric, so the map is the schematic renderer over the decorative backdrop.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = ReadmeShots.PHONE)
class GroupReadmeShots {
    @get:Rule val compose = createComposeRule()

    private val now = ReadmeShots.NOW
    private val lat0 = 50.3700
    private val lon0 = 12.9100

    private fun walk(n: Int, dLat: Double, dLon: Double, wiggle: Double, phase: Double) = (0 until n).map { i ->
        val t = i / (n - 1.0)
        LatLon(lat0 + dLat + t * 0.006, lon0 + dLon + sin(t * 6 + phase) * wiggle + t * 0.009)
    }

    private val petr = walk(60, 0.0008, 0.0030, 0.0012, 0.0)
    private val jana = walk(45, -0.0012, -0.0020, 0.0015, 1.7)
    private val tomas = walk(30, 0.0016, -0.0045, 0.0010, 3.1)

    private fun groupState() = GroupMapState(
        members = listOf(
            GroupMapMember("petr", "Petr", 0xFFE69F00.toInt(), petr.last().lat, petr.last().lon, headingDeg = 40f, lastHeardMs = now - 8_000, doseMicroSvH = 0.34, batteryPct = 71, track = petr),
            GroupMapMember("jana", "Jana", 0xFF009E73.toInt(), jana.last().lat, jana.last().lon, headingDeg = 95f, lastHeardMs = now - 25_000, doseMicroSvH = 0.12, batteryPct = 58, track = jana),
            GroupMapMember("tomas", "Tomáš", 0xFFCC79A7.toInt(), tomas.last().lat, tomas.last().lon, headingDeg = 10f, lastHeardMs = now - 6 * 60_000L, doseMicroSvH = 0.10, batteryPct = 23, track = tomas),
        ),
        finds = listOf(
            GroupMapFind("f1", "petr", "Petr", 0xFFE69F00.toInt(), petr[38].lat, petr[38].lon, "Torbernite on quartz", 0xFFE0502A.toInt(), 3.6),
            GroupMapFind("f2", "jana", "Jana", 0xFF009E73.toInt(), jana[22].lat, jana[22].lon, "Dark crust", 0xFF9BC53D.toInt(), 0.9),
        ),
        nowMs = now,
    )

    private fun mapState(): MapUiState {
        val own = walk(100, 0.0, 0.0, 0.0018, 0.6)
        return MapUiState(
            baseMap = BaseMap.TOPO,
            track = own.mapIndexed { i, p -> MapTrackPoint(p.lat, p.lon, 0.12 + 0.5 * kotlin.math.exp(-((i / 99.0 - 0.6) * 8).let { it * it }), AlarmLevel.NONE, i * 1000L) },
            finds = listOf(MapFind("1", own[70].lat, own[70].lon, "Find 1", 0.8, AlarmLevel.NONE)),
            position = MapPosition(own.last().lat, own.last().lon, 6f, 30f),
            colorScale = DoseColorScale(backgroundMicroSvH = 0.11),
        )
    }

    private fun strip(g: GroupMapState) = GroupStripUi(
        groupId = "g", groupName = "Sunday walkers", outingName = "Jáchymov", sync = SyncUi(reachableMembers = 3, otherMembers = 3, lastSyncMs = now - 4_000),
        members = g.members.map {
            MemberUi(it.id, it.name, it.colourArgb, lastHeardMs = it.lastHeardMs, distanceM = app.fieldtick.map.GeoMath.distanceMeters(mapState().position!!.lat, mapState().position!!.lon, it.lat, it.lon), bearingDeg = app.fieldtick.map.GeoMath.bearingDeg(mapState().position!!.lat, mapState().position!!.lon, it.lat, it.lon), detectorModel = "RadiaCode-110")
        },
    )

    private fun shoot(name: String, dark: Boolean) = compose.readmePhone(name, PhoneTab.MAP, dark = dark) {
        val g = groupState()
        CompositionLocalProvider(LocalInspectionMode provides true, LocalSchematicTopoBackdrop provides true) {
            MapContent(
                state = mapState(), onFindClick = {}, onLongPress = {}, onViewport = {}, onCloseFocus = {}, onOpenOfflineMaps = {},
                nowMs = now, group = g, groupStrip = strip(g),
            )
        }
    }

    @Test fun groupLight() = shoot("phone_group", dark = false)

    @Test fun groupDark() = shoot("phone_group_dark", dark = true)
}
