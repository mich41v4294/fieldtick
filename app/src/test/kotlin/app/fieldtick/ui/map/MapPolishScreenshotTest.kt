package app.fieldtick.ui.map

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import app.fieldtick.R as AppR
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.map.BaseMap
import app.fieldtick.map.DoseColorScale
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapFind
import app.fieldtick.map.MapLayerSelection
import app.fieldtick.map.MapPosition
import app.fieldtick.map.OfflineRegionUi
import app.fieldtick.map.OfflineRegionsUiState
import app.fieldtick.map.RegionState
import app.fieldtick.map.pack.OfflinePack
import app.fieldtick.map.pack.PackItemKind
import app.fieldtick.map.pack.PackPlanner
import app.fieldtick.map.pack.PackRequest
import app.fieldtick.map.pack.PackStep
import app.fieldtick.map.pack.StepState
import app.fieldtick.map.ui.NavigateToFindCard
import app.fieldtick.map.ui.OfflineRegionsScreen
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.ui.offlinepack.PackCard
import app.fieldtick.ui.offlinepack.PlanCard
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Capture-only sheets of the Map cards that are plain composables: find callouts, the Navigate-to card (find, revisit spot, waiting for
 * GPS, arrived, with voice), the offline pack plan and pack cards, and the offline regions screen. Each sheet in light, dark over a
 * satellite-like backdrop, Czech at font scale 1.5, and a tablet window. Output: `app/build/roborazzi-compare/` when run with
 * `-Proborazzi.test.compare=true`; nothing is compared against recorded images.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h1500dp-xxhdpi")
class MapPolishScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private enum class Variant(val dark: Boolean, val qualifiers: String?, val font: Float, val suffix: String) {
        LIGHT(false, null, 1f, "light"),
        DARK(true, null, 1f, "dark"),
        CS_FONT(false, "+cs", 1.5f, "cs_font15"),
        TABLET(false, "w1000dp-h1000dp-xhdpi", 1f, "tablet"),
    }

    private fun sheet(name: String, v: Variant, content: @Composable () -> Unit) {
        v.qualifiers?.let { RuntimeEnvironment.setQualifiers(it) }
        if (v.dark) RuntimeEnvironment.setQualifiers("+night")
        RuntimeEnvironment.setFontScale(v.font)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = v.dark, colorScheme = if (v.dark) FieldTickPalettes.dark else FieldTickPalettes.light) {
                CompositionLocalProvider(LocalInspectionMode provides true) {
                    // Cards float over the map: a satellite-dark backdrop in dark mode, a pale base map in light mode.
                    Box(Modifier.fillMaxSize().background(if (v.dark) Color(0xFF22301E) else Color(0xFFE8EBD9))) {
                        Column(
                            Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) { content() }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/map_polish_${name}_${v.suffix}.png")
    }

    private val scale = DoseColorScale(backgroundMicroSvH = 0.11)
    private val here = MapPosition(50.0897, 12.9090, accuracyM = 4f, headingDeg = 20f)
    private val there = LatLon(50.0905, 12.9101)

    // --- Find callouts + Navigate-to --------------------------------------------------------

    private val findNav: @Composable () -> Unit = {
        val finds = listOf(
            MapFind("1", 50.0, 12.9, "Smolinec #3", 2.4, AlarmLevel.NOTICE, 1_766_000_000_000L),
            MapFind("2", 50.0, 12.9, "Velmi dlouhý název nálezu u staré haldy severně od potoka", 0.12, AlarmLevel.NONE, 1_766_000_000_000L),
            MapFind("3", 50.0, 12.9, "Bod bez měření", null, AlarmLevel.NONE),
        )
        for (f in finds) FindCallout(f, scale, DoseRateUnit.MICRO_SV_H, onOpen = {}, onClose = {}, onNavigate = {}, onShare = {})
        // Kinds, default names and subtitles are the app's own string resources (user-typed find names are the only fixture text).
        NavigateToFindCard("Smolinec #3", there, here, subtitle = stringResource(AppR.string.ft_nav_sub_find), onClose = {}, voiceGuidance = false)
        NavigateToFindCard("Odval u potoka", there, here, subtitle = stringResource(AppR.string.ft_nav_sub_revisit_spot, "14:32"), onClose = {}, voiceGuidance = true)
        NavigateToFindCard(stringResource(AppR.string.ft_detector_last_seen), there, null, onClose = {})
        NavigateToFindCard(stringResource(AppR.string.ft_nav_name_map_point), LatLon(50.08971, 12.90901), here, subtitle = app.fieldtick.geosearch.LocationLinks.decimal(there.lat, there.lon), onClose = {})
    }

    @Test fun findNavLight() = sheet("find_nav", Variant.LIGHT, findNav)
    @Test fun findNavDark() = sheet("find_nav", Variant.DARK, findNav)
    @Test fun findNavCsFont() = sheet("find_nav", Variant.CS_FONT, findNav)
    @Test fun findNavTablet() = sheet("find_nav", Variant.TABLET, findNav)

    // --- Offline packs ------------------------------------------------------------------------

    private val bounds = GeoBounds(50.36, 12.88, 50.42, 12.98)
    private fun pack(steps: List<PackStep>, name: String, completed: Long?, paused: Boolean = false) = OfflinePack(
        id = name, name = name, bounds = bounds, minZoom = 8, maxZoom = 15, baseMapId = BaseMap.TOPO.styleId, layers = MapLayerSelection(),
        includeDem = true, includeCommunity = true, savedAreaId = null, createdMs = 1_765_000_000_000L, updatedMs = 1_765_000_000_000L,
        completedMs = completed, estimatedBytes = 80_000_000, regionId = 1, demKey = "k", paused = paused, steps = steps,
    )

    private val packs: @Composable () -> Unit = {
        val plan = PackPlanner.plan(PackRequest("Jáchymov dumps", bounds, 8, 15, BaseMap.TOPO, MapLayerSelection(lidar = true)))
        PlanCard(plan, onStart = {})
        val big = PackPlanner.plan(PackRequest("Whole region", GeoBounds(49.0, 12.0, 51.0, 15.0), 8, 17, BaseMap.SATELLITE))
        PlanCard(big, onStart = {})
        val now = 1_766_000_000_000L
        val done = listOf(
            PackStep(PackItemKind.MAP_TILES, StepState.DONE, 48_000_000, detail = "1 300 tiles"),
            PackStep(PackItemKind.DEM, StepState.DONE, 3_000_000),
            PackStep(PackItemKind.COMMUNITY, StepState.DONE, 1_000_000, detail = "2"),
        )
        PackCard(pack(done, "Příbram – Bytíz", 1_765_900_000_000L), false, null, now, {}, {}, {}, {}, {})
        PackCard(pack(listOf(PackStep(PackItemKind.MAP_TILES, StepState.RUNNING, 12_000_000), PackStep(PackItemKind.DEM), PackStep(PackItemKind.COMMUNITY)), "Aerial Jáchymov", null), true, 0.42f, now, {}, {}, {}, {}, {})
        PackCard(
            pack(listOf(PackStep(PackItemKind.MAP_TILES, StepState.DONE, 20_000_000), PackStep(PackItemKind.DEM, StepState.FAILED, error = "Connection: timeout"), PackStep(PackItemKind.COMMUNITY)), "Failed pack", null, paused = true),
            false, null, now, {}, {}, {}, {}, {},
        )
        PackCard(pack(done, "Old pack, update due", 1_740_000_000_000L), false, null, now, {}, {}, {}, {}, {})
    }

    @Test fun packsLight() = sheet("packs", Variant.LIGHT, packs)
    @Test fun packsDark() = sheet("packs", Variant.DARK, packs)
    @Test fun packsCsFont() = sheet("packs", Variant.CS_FONT, packs)
    @Test fun packsTablet() = sheet("packs", Variant.TABLET, packs)

    private val regions: @Composable () -> Unit = {
        Box(Modifier.fillMaxWidth().padding(0.dp)) {
            OfflineRegionsScreen(
                state = OfflineRegionsUiState(
                    regions = listOf(
                        OfflineRegionUi(1, "Jáchymov dumps", BaseMap.TOPO, bounds, 9, 16, 1_766_000_000_000, RegionState.DOWNLOADING, 12_400_000, 410, 900, true, 18_000_000),
                        OfflineRegionUi(3, "Aerial Jáchymov", BaseMap.SATELLITE, bounds, 12, 18, 1_764_000_000_000, RegionState.PAUSED, 3_000_000, 120, 2900, false, 60_000_000, "Connection: timeout"),
                    ),
                    databaseBytes = 61_000_000,
                    visibleAreaEstimate = app.fieldtick.map.OfflinePlanner.estimate(app.fieldtick.map.OfflineRequest("", BaseMap.TOPO, bounds, 9, 16)),
                ),
                baseMap = BaseMap.TOPO, onDownload = {}, onPause = {}, onResume = {}, onDelete = {},
                modifier = Modifier.fillMaxWidth().height(1300.dp),
            )
        }
    }

    @Test fun regionsLight() = sheet("regions", Variant.LIGHT, regions)
    @Test fun regionsDark() = sheet("regions", Variant.DARK, regions)
    @Test fun regionsCsFont() = sheet("regions", Variant.CS_FONT, regions)
}

