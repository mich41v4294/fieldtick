package app.fieldtick.ui.map

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.CoverageRepository
import app.fieldtick.data.coverage.CoverageMember
import app.fieldtick.data.coverage.GroupCoverage
import app.fieldtick.data.coverage.GroupSweepPlan
import app.fieldtick.data.coverage.InMemoryGroupCoverage
import app.fieldtick.data.coverage.PlanParams
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.group.MemberId
import app.fieldtick.groupui.model.GroupStripUi
import app.fieldtick.groupui.model.MemberUi
import app.fieldtick.groupui.model.SyncUi
import app.fieldtick.map.BaseMap
import app.fieldtick.map.DoseColorScale
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.GroupMapMember
import app.fieldtick.map.GroupMapState
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapPosition
import app.fieldtick.map.MapTrackPoint
import app.fieldtick.map.ui.LocalSchematicTopoBackdrop
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.coverage.GeoPoint
import app.fieldtick.model.coverage.GeoPolygon
import app.fieldtick.model.coverage.LocalProjection
import app.fieldtick.prefs.UiPrefs
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * e2e round 2 (E2E-7, E2E-8): the member callout, the declined-proposals card and the group strip were partly covered by the map's
 * control column and the Legend pill, and opening the map for a member or for declined proposals did not move the camera. The map is
 * the schematic placeholder (MapLibre does not run under Robolectric). Images for viewing go to `build/outputs/group-map-r2/`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class GroupMapLayoutR2Test {
    @get:Rule val compose = createComposeRule()
    private val dir = File("build/outputs/group-map-r2").also { it.mkdirs() }
    private val now = 1_800_000_000_000L
    private val lat0 = 50.37
    private val lon0 = 12.91

    private var db: FieldTickDatabase? = null
    private fun db(): FieldTickDatabase = db ?: Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), FieldTickDatabase::class.java)
        .allowMainThreadQueries().build().also { db = it }
    private val scope = CoroutineScope(Dispatchers.Default.limitedParallelism(1) + SupervisorJob())
    private var coverage: CoverageSweepController? = null
    private val flown = mutableListOf<GeoBounds>()

    /**
     * The controller's work (adopting a plan writes saved areas through Room on IO) must be over before the database closes, or
     * it fails with "connection pool has been closed" and spills into the next test class.
     */
    @After fun tearDown() {
        coverage?.stop()
        runBlocking { withTimeout(10_000) { scope.coroutineContext.job.cancelAndJoin() } }
        db?.close()
    }

    private val own = (0 until 40).map { LatLon(lat0 + it * 0.0001, lon0 + it * 0.00015) }
    private fun mapState(focus: MapFocus? = null) = MapUiState(
        baseMap = BaseMap.TOPO,
        track = own.mapIndexed { i, p -> MapTrackPoint(p.lat, p.lon, 0.15, AlarmLevel.NONE, i * 1000L) },
        position = MapPosition(own.last().lat, own.last().lon, 6f, 30f),
        colorScale = DoseColorScale(backgroundMicroSvH = 0.11),
        focus = focus,
    )
    private val petr = GroupMapMember("petr", "Petr Novák-Svoboda", 0xFFE69F00.toInt(), lat0 + 0.002, lon0 + 0.003, lastHeardMs = now - 8_000, doseMicroSvH = 0.41, batteryPct = 81)
    private val jana = GroupMapMember("jana", "Jana", 0xFF009E73.toInt(), lat0 - 0.001, lon0 + 0.001, lastHeardMs = now - 20_000, outingName = "South ridge")
    private val group = GroupMapState(listOf(petr, jana), nowMs = now, hideAfterMin = 0)
    private val strip = GroupStripUi(
        "g", "Ore Ridge", "North ridge", sync = SyncUi(reachableMembers = 2, otherMembers = 2, lastSyncMs = now - 4_000),
        members = group.members.map { MemberUi(it.id, it.name, it.colourArgb, lastHeardMs = it.lastHeardMs, distanceM = 36.0, bearingDeg = 45.0) },
    )

    private fun render(name: String, dark: Boolean = false, focus: MapFocus? = null, withCoverage: Boolean = false) {
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = dark, colorScheme = if (dark) FieldTickPalettes.dark else FieldTickPalettes.light) {
                CompositionLocalProvider(LocalInspectionMode provides true, LocalSchematicTopoBackdrop provides true) {
                    MapContent(
                        state = mapState(focus), onFindClick = {}, onLongPress = {}, onViewport = {}, onCloseFocus = {}, onOpenOfflineMaps = {},
                        nowMs = now, group = group, groupStrip = strip, coverage = if (withCoverage) coverage else null,
                    )
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun rect(tag: String): Rect = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    private fun assertApart(a: String, b: String) {
        val ra = rect(a); val rb = rect(b)
        val i = ra.intersect(rb)
        assertWithMessage("$a $ra overlaps $b $rb").that(i.width > 0.5f && i.height > 0.5f).isFalse()
    }

    private fun memberCallout(name: String, dark: Boolean = false) {
        render(name, dark, focus = MapFocus.Member("petr"))
        // the callout of the member the map was opened for is up, and nothing of the control column runs over it or the strip
        assertThat(compose.onAllNodesWithTag("map_group_callout", useUnmergedTree = true).fetchSemanticsNodes()).isNotEmpty()
        assertApart("map_group_callout", "map_controls")
        assertApart("map_group_strip", "map_controls")
    }

    @Test fun memberCalloutPhone() = memberCallout("callout_phone")
    @Test fun memberCalloutDark() = memberCallout("callout_dark", dark = true)
    @Test fun memberCalloutFont13() { RuntimeEnvironment.setFontScale(1.3f); memberCallout("callout_font13") }
    @Test fun memberCalloutCsFont13() { RuntimeEnvironment.setQualifiers("+cs"); RuntimeEnvironment.setFontScale(1.3f); memberCallout("callout_cs_font13") }
    @Test fun memberCalloutWide() { RuntimeEnvironment.setQualifiers("w1000dp-h800dp-xhdpi"); memberCallout("callout_wide") }

    @Test fun aMemberOnTheOtherOutingSaysWhich() {
        render("callout_other_outing", focus = MapFocus.Member("jana"))
        assertThat(compose.onAllNodesWithText("On the outing “South ridge”").fetchSemanticsNodes()).isNotEmpty()
    }

    // ---- declined proposals (needs the coverage controller) ---------------------------------------------------------------------

    private val proj = LocalProjection(lat0, lon0)
    private fun pt(x: Double, y: Double) = proj.toGeo(LocalProjection.Pt(x, y)).let { GeoPoint(it.lat, it.lon) }
    private fun waitFor(what: String, cond: () -> Boolean) = runBlocking {
        repeat(500) { if (cond()) return@runBlocking; delay(20) }
        error("timed out: $what")
    }

    private fun declined(): CoverageSweepController {
        val repo = CoverageRepository(db(), Dispatchers.IO) { 1_000L }
        val g = MutableStateFlow<GroupCoverage?>(null)
        val c = CoverageSweepController(
            scope = scope, repo = { repo }, prefs = flowOf(UiPrefs()), updatePrefs = {}, activeSessionId = { null }, group = g,
            speak = {}, tickMs = 3_600_000, ownFix = { null }, terrain = NoTerrainSource, flyTo = { flown += it },
        )
        c.start(); coverage = c
        val me = MemberId("a".repeat(32)); val p = MemberId("b".repeat(32))
        val gc = InMemoryGroupCoverage(CoverageMember(me, "Me", 0xFF0000FF.toInt(), isMe = true), listOf(CoverageMember(p, "Petr", 0xFFFF0000.toInt())))
        g.value = gc
        waitFor("roster") { c.ui.groupMembers == 2 }
        gc.plan.value = GroupSweepPlan("p1", GeoPolygon(listOf(pt(0.0, 0.0), pt(200.0, 0.0), pt(200.0, 120.0), pt(0.0, 120.0))), 4, 90, 10, PlanParams("Area 1", 40, "STRAIGHT").encode(), p.hex)
        waitFor("prompt") { c.ui.proposal != null }
        c.declineProposal()
        c.dismissUndo()
        waitFor("declined") { c.ui.declined.size == 1 }
        return c
    }

    @Test fun openingDeclinedProposalsFromTheGroupScreenPutsTheCameraOnTheArea() {
        val c = declined()
        flown.clear()
        c.openDeclined()
        val b = flown.single()
        assertThat(LatLon(lat0, lon0) in b).isTrue()
        assertThat(pt(200.0, 120.0).let { LatLon(it.lat, it.lon) } in b).isTrue()
        assertThat(b.widthMeters).isLessThan(1_000.0)
    }

    @Test fun acceptingADeclinedProposalPutsTheCameraOnTheSweep() {
        val c = declined()
        flown.clear()
        c.acceptDeclined("p1")
        // the adopted sweep is saved and running before the test ends
        waitFor("sweep") { c.ui.sweep != null }
        assertThat(flown).isNotEmpty()
        assertThat(pt(100.0, 60.0).let { LatLon(it.lat, it.lon) } in flown.last()).isTrue()
    }

    private fun declinedCard(name: String) {
        val c = declined()
        c.openDeclined()
        render(name, withCoverage = true)
        assertThat(compose.onAllNodesWithText("Accept").fetchSemanticsNodes()).isNotEmpty()
        // the Legend pill yields to the card (it covered its buttons), and the control column stays off the strip
        assertThat(compose.onAllNodesWithText("Legend", substring = true).fetchSemanticsNodes()).isEmpty()
        assertApart("map_group_strip", "map_controls")
    }

    @Test fun declinedCardPhone() = declinedCard("declined_phone")
    @Test fun declinedCardFont13() { RuntimeEnvironment.setFontScale(1.3f); declinedCard("declined_font13") }
    /** A short phone at a large font: the full control column no longer fits between the strip and the card, so it turns compact. */
    @Test fun declinedCardShortPhoneFont13() {
        RuntimeEnvironment.setQualifiers("w360dp-h640dp-xxhdpi"); RuntimeEnvironment.setFontScale(1.3f)
        declinedCard("declined_short_font13")
        assertThat(compose.onAllNodesWithContentDescription("Zoom in", useUnmergedTree = true).fetchSemanticsNodes().filter { it.layoutInfo.isPlaced }).isEmpty()
    }
    @Test fun declinedCardWide() { RuntimeEnvironment.setQualifiers("w1000dp-h800dp-xhdpi"); declinedCard("declined_wide") }
}
