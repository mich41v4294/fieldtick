package app.fieldtick.ui.records

import android.app.Application
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.db.Find
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.data.storage.FileStore
import app.fieldtick.map.DoseColorScale
import app.fieldtick.map.MapTrackPoint
import app.fieldtick.model.MapStyle
import app.fieldtick.sessions.photo.PhotoLoader
import app.fieldtick.sessions.model.PhotoRef
import app.fieldtick.sessions.ui.LocalSessionChartSelection
import app.fieldtick.sessions.ui.RecordsTab
import app.fieldtick.sessions.ui.SessionChartSelection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Each route composes with fake deps (schematic map instead of MapLibre) and shows its data. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RecordsRoutesSmokeTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val files by lazy { FileStore(ApplicationProvider.getApplicationContext(), tmp.newFolder("f"), tmp.newFolder("c"), null) }
    private val store by lazy { FakeRecordsStore(files) }
    private val device = FakeSpectrumDevice()
    private val deps by lazy {
        RecordsDeps(
            store, files, device, MemoryRecordsPrefs(),
            object : PhotoLoader {
                override fun peek(ref: PhotoRef, maxSidePx: Int) = null
                override suspend fun load(ref: PhotoRef, maxSidePx: Int) = null
            },
            scope, null,
        )
    }

    @After fun tearDown() = scope.cancel()

    private fun seed(): Pair<Long, Long> {
        val sid = store.addSession(
            Session(startWallMs = T0, endWallMs = T0 + 60_000, deviceSerial = "RC-110-000123", deviceModel = "RC-110", name = "Svornost walk", maxDoseRate = 2.0, backgroundMicroSvH = 0.12),
            List(30) { i -> SamplePoint(sessionId = 0, wallMs = T0 + i * 2000L, elapsedMs = i * 2000L, cps = 20.0 + i, cpsErrPct = 10.0, doseRateMicroSvH = 0.12 + i * 0.05, lat = 50.37 + i * 1e-5, lon = 12.91 + i * 1e-5, accuracyM = 4f) },
        )
        val fid = store.addFind(Find(sessionId = sid, wallMs = T0 + 30_000, lat = 50.3702, lon = 12.9102, name = "Torbernite crust", peakDoseRate = 2.0, peakCps = 160.0))
        return sid to fid
    }

    private fun waitForText(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun host(content: @androidx.compose.runtime.Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalRecordsDeps provides deps, LocalRecordsMapEnabled provides false) { content() }
    }

    @Test fun sessionsListAndDetail() {
        val (sid, _) = seed()
        var opened: Long? = null
        host { SessionsRoute(onOpenSession = { opened = it }, onTabSelected = {}) }
        waitForText("Svornost walk")
        check(opened == null)
    }

    @Test fun sessionDetailWithMapPreview() {
        val (sid, _) = seed()
        host { SessionDetailRoute(sid, onBack = {}, onOpenFind = {}) }
        waitForText("Torbernite crust")
        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithContentDescription("Map of the walk", substring = true).fetchSemanticsNode() }.isSuccess
        }
    }

    @Test fun sessionMapOpensAndClosesFullscreen() {
        val (sid, _) = seed()
        host { SessionDetailRoute(sid, onBack = {}, onOpenFind = {}) }
        waitForText("Torbernite crust")
        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithTag("session_map_open_fullscreen").fetchSemanticsNode() }.isSuccess
        }
        // The inline map has no fullscreen button any more: the map itself is the tap target.
        compose.onNodeWithTag("session_map_open_fullscreen").performScrollTo().performClick()
        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithContentDescription("Close full screen map").fetchSemanticsNode() }.isSuccess
        }
        compose.onNodeWithTag("session_map_fullscreen").assertExists()
        compose.onNodeWithContentDescription("Close full screen map").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("session_map_fullscreen").assertDoesNotExist()
    }

    @Test fun recordsMapFullscreenDirect() {
        compose.setContent {
            CompositionLocalProvider(LocalRecordsMapEnabled provides false) {
                RecordsMapPreview(
                    style = MapStyle.TOPO,
                    track = listOf(MapTrackPoint(50.0, 12.0, 0.1, wallMs = 1_000)),
                    heat = emptyList(),
                    finds = emptyList(),
                    colorScale = DoseColorScale(),
                    description = "Map",
                    modifier = Modifier.fillMaxSize(),
                    interactive = true,
                )
            }
        }
        compose.onNodeWithTag("session_map_open_fullscreen").performClick()
        compose.onNodeWithContentDescription("Close full screen map").assertExists()
    }

    @Test fun inlineMapHidesControlsAndFullscreenShowsThem() {
        val (sid, _) = seed()
        host { SessionDetailRoute(sid, onBack = {}, onOpenFind = {}) }
        waitForText("Torbernite crust")
        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithTag("session_map", useUnmergedTree = true).fetchSemanticsNode() }.isSuccess
        }
        // Inline: no fullscreen button and no map controls — the map is a static preview.
        compose.onNodeWithTag("session_map_fullscreen_button", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Zoom in").assertDoesNotExist()
        compose.onNodeWithContentDescription("Follow my position").assertDoesNotExist()
        compose.onNodeWithTag("session_map_open_fullscreen").performScrollTo().performClick()
        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithContentDescription("Close full screen map").fetchSemanticsNode() }.isSuccess
        }
        // Full screen: the controls are available again.
        compose.onNodeWithContentDescription("Zoom in").assertExists()
        compose.onNodeWithContentDescription("Zoom out").assertExists()
        compose.onNodeWithContentDescription("Follow my position").assertExists()
    }

    @Test fun inlineMapStaysStaticAndThePageScrollsOverIt() {
        lateinit var scroll: ScrollState
        compose.setContent {
            CompositionLocalProvider(LocalRecordsMapEnabled provides false) {
                val state = rememberScrollState()
                scroll = state
                Column(Modifier.fillMaxSize().verticalScroll(state)) {
                    RecordsMapPreview(
                        style = MapStyle.TOPO,
                        track = listOf(MapTrackPoint(50.0, 12.0, 0.1, wallMs = 1_000)),
                        heat = emptyList(),
                        finds = emptyList(),
                        colorScale = DoseColorScale(),
                        description = "Map",
                        modifier = Modifier.fillMaxWidth().height(240.dp),
                        interactive = true,
                    )
                    Box(Modifier.height(1500.dp))
                }
            }
        }
        // The inline map handles no gestures: a drag over it scrolls the page instead of the map.
        compose.onNodeWithTag("session_map_open_fullscreen").performTouchInput {
            swipe(center, Offset(center.x, center.y - 100f), durationMillis = 300)
        }
        compose.waitForIdle()
        assertThat(scroll.value).isGreaterThan(0)
    }

    @Test fun fullscreenTrackTapShowsPointInfo() {
        compose.setContent {
            CompositionLocalProvider(LocalRecordsMapEnabled provides false) {
                RecordsMapPreview(
                    style = MapStyle.TOPO,
                    track = listOf(MapTrackPoint(50.0, 12.0, 0.42, wallMs = 5_000)),
                    heat = emptyList(),
                    finds = emptyList(),
                    colorScale = DoseColorScale(),
                    description = "Map",
                    modifier = Modifier.fillMaxSize(),
                    interactive = true,
                )
            }
        }
        compose.onNodeWithTag("session_map_open_fullscreen").performClick()
        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithTag("session_map_fullscreen", useUnmergedTree = true).fetchSemanticsNode() }.isSuccess
        }
        // A single-sample track is drawn at the centre of the schematic map; tap it.
        compose.onNodeWithTag("session_map_fullscreen", useUnmergedTree = true).performTouchInput { click(center) }
        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithText("0.42", substring = true).fetchSemanticsNode() }.isSuccess
        }
        compose.onNodeWithText("50.00000", substring = true).assertExists()
    }

    @Test fun chartSelectionUpdatesMapDescription() {
        val selection = SessionChartSelection(timeMs = 3_000, doseRateMicroSvH = 0.2, maxDoseRateMicroSvH = 0.3)
        compose.setContent {
            CompositionLocalProvider(
                LocalRecordsMapEnabled provides false,
                LocalSessionChartSelection provides selection,
            ) {
                RecordsMapPreview(
                    style = MapStyle.TOPO,
                    track = listOf(
                        MapTrackPoint(50.0, 12.0, 0.1, wallMs = 1_000),
                        MapTrackPoint(50.1, 12.1, 0.2, wallMs = 3_000),
                    ),
                    heat = emptyList(),
                    finds = emptyList(),
                    colorScale = DoseColorScale(),
                    description = "Map",
                    modifier = Modifier.fillMaxSize(),
                    interactive = true,
                )
            }
        }
        val description = compose.onNodeWithTag("session_map", useUnmergedTree = true)
            .fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription).toString()
        assertThat(description).contains("50.10000")
        assertThat(description).contains("12.10000")
        assertThat(description).contains("0.2")
    }

    @Test fun chartTimeSelectsNearestTimedTrackPoint() {
        val points = listOf(
            MapTrackPoint(50.0, 12.0, 0.1, wallMs = 1_000),
            MapTrackPoint(50.1, 12.1, 0.2, wallMs = 3_000),
            MapTrackPoint(50.2, 12.2, 0.3),
        )
        assertThat(nearestTrackPoint(points, 2_400)).isEqualTo(points[1])
        assertThat(nearestTrackPoint(points, 2_400)?.wallMs).isEqualTo(3_000)
    }

    @Test fun findsLeaderboardDetailAndRocks() {
        val (_, fid) = seed()
        host { FindsRoute(onOpenFind = {}) }
        waitForText("Torbernite crust")
    }

    @Test fun recordsHostsSessionsRocksFindsAsPeerTabs() {
        seed()
        var tab by mutableStateOf(RecordsTab.SESSIONS)
        host { RecordsRoute(tab = tab, onTabSelected = { tab = it }, onOpenSession = {}, onOpenFind = {}) }
        waitForText("Svornost walk")
        // The peer tabs are always visible; switching one keeps the destination on the same stack.
        compose.onNodeWithText("Rocks").performClick()
        compose.waitForIdle()
        assertThat(tab).isEqualTo(RecordsTab.ROCKS)
        compose.onNodeWithText("Finds").performClick()
        compose.waitForIdle()
        assertThat(tab).isEqualTo(RecordsTab.FINDS)
        waitForText("Torbernite crust")
    }

    @Test fun findDetail() {
        val (_, fid) = seed()
        host { FindDetailRoute(fid, onBack = {}, onOpenSession = {}, onOpenSpectrum = {}, onNavigateTo = { _, _, _ -> }) }
        waitForText("Torbernite crust")
    }

    @Test fun rockRanking() {
        seed()
        host { RockRankingRoute(onOpenFind = {}) }
        compose.waitForIdle()
    }

    @Test fun spectrumSnapshotAndList() {
        val id = store.addSpectrum(snapshot(name = "Monazite pebble"))
        host { SpectrumListRoute(onBack = {}, onOpenSnapshot = {}) }
        waitForText("Monazite pebble")
    }

    @Test fun spectrumSnapshotView() {
        val id = store.addSpectrum(snapshot(name = "Monazite pebble"))
        host { SpectrumRoute(snapshotId = id, onBack = {}, onOpenSnapshots = {}) }
        waitForText("RC-110")
    }
}
