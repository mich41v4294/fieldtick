package app.fieldtick.ui.map

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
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
import app.fieldtick.groupui.model.OutingPhase
import app.fieldtick.groupui.model.OutingUi
import app.fieldtick.map.LatLon
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.coverage.GeoPoint
import app.fieldtick.model.coverage.GeoPolygon
import app.fieldtick.model.coverage.LocalProjection
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.ui.group.proposalsRowCount
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The way back to a sweep proposal answered "Not now" (e2e round 1: a member with no area of their own never saw "Declined
 * proposals", which showed only beside a running sweep or the open saved-areas list). Renders go to `build/group-fix-r1/`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class DeclinedProposalsEntryTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var db: FieldTickDatabase
    private lateinit var repo: CoverageRepository
    private val scope = CoroutineScope(Dispatchers.Default.limitedParallelism(1) + SupervisorJob())
    private val group = MutableStateFlow<GroupCoverage?>(null)
    private val proj = LocalProjection(50.0, 14.0)
    private val me = MemberId("a".repeat(32))
    private val petr = MemberId("b".repeat(32))
    private lateinit var c: CoverageSweepController

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), FieldTickDatabase::class.java).allowMainThreadQueries().build()
        repo = CoverageRepository(db, Dispatchers.IO) { 1_000L }
        c = CoverageSweepController(
            scope = scope, repo = { repo }, prefs = flowOf(UiPrefs()), updatePrefs = {}, activeSessionId = { null }, group = group,
            speak = {}, tickMs = 3_600_000, ownFix = { null }, terrain = NoTerrainSource,
        )
        c.start()
        // Let the collectors started above deliver their first values before a test changes state from the test thread:
        // their read-modify-writes could otherwise overwrite the test's change (seen as a flaky "timed out" on CI).
        runBlocking { delay(300) }
        runBlocking(scope.coroutineContext) { }
    }

    @After fun tearDown() { c.stop(); scope.cancel(); db.close() }

    private fun pt(x: Double, y: Double) = proj.toGeo(LocalProjection.Pt(x, y)).let { LatLon(it.lat, it.lon) }
    private fun rect(w: Double, h: Double) = GeoPolygon(listOf(pt(-w / 2, -h / 2), pt(w / 2, -h / 2), pt(w / 2, h / 2), pt(-w / 2, h / 2)).map { GeoPoint(it.lat, it.lon) })
    private fun waitFor(what: String, cond: () -> Boolean) = runBlocking {
        repeat(500) { if (cond()) return@runBlocking; delay(20) }
        error("timed out: $what")
    }

    private fun joinOuting(): InMemoryGroupCoverage {
        val g = InMemoryGroupCoverage(CoverageMember(me, "Me", 0xFF0000FF.toInt(), isMe = true), listOf(CoverageMember(petr, "Petr", 0xFFFF0000.toInt())))
        group.value = g
        waitFor("roster") { c.ui.groupMembers == 2 }
        return g
    }

    private fun proposal(id: String, name: String) = GroupSweepPlan(id, rect(100.0, 40.0), 4, 90, 10, PlanParams(name, 40, "STRAIGHT").encode(), petr.hex)

    /** Joined an outing, has no area of its own, answered Petr's proposal "Not now". */
    private fun declinedOne(): InMemoryGroupCoverage {
        val g = joinOuting()
        g.plan.value = proposal("p1", "Halda 2")
        waitFor("prompt") { c.ui.proposal != null }
        c.declineProposal()
        waitFor("declined") { c.ui.declined.size == 1 }
        return g
    }

    @Test fun aDeclinedProposalIsOfferedOnTheIdleMapWithoutAreasOrASweep() {
        declinedOne()
        assertThat(c.ui.areasOpen).isFalse()
        assertThat(c.ui.sweep).isNull()
        assertThat(DeclinedProposalsEntry.acceptable(c.ui)).isEqualTo(1)
        assertThat(DeclinedProposalsEntry.showOnMap(c.ui)).isTrue()
    }

    @Test fun theGroupScreenOpensTheListExpanded() {
        declinedOne()
        assertThat(c.ui.declinedOpen).isFalse()
        c.openDeclined()
        assertThat(c.ui.declinedOpen).isTrue()
        // acceptable from the list: the normal accept flow starts the sweep
        c.acceptDeclined("p1")
        waitFor("sweep") { c.ui.sweep != null }
        assertThat(c.ui.sweep!!.areaName).isEqualTo("Halda 2")
    }

    @Test fun hiddenWhileANewProposalAsksAndWhenOnlyReplacedOnesAreLeft() {
        val g = declinedOne()
        g.plan.value = proposal("p2", "Halda 3")
        waitFor("new prompt") { c.ui.proposal?.planId == "p2" }
        assertThat(DeclinedProposalsEntry.showOnMap(c.ui)).isFalse() // the card asks about p2 instead
        assertThat(c.ui.declined.single().replaced).isTrue()
        c.acceptProposal()
        waitFor("sweep") { c.ui.sweep != null && c.ui.proposal == null }
        // p1 was replaced by p2: listed (can't be accepted), not offered as an entry of its own
        assertThat(DeclinedProposalsEntry.acceptable(c.ui)).isEqualTo(0)
        assertThat(DeclinedProposalsEntry.showOnMap(c.ui)).isFalse()
    }

    @Test fun nothingWithoutAnOutingOrInAnotherMode() {
        assertThat(DeclinedProposalsEntry.showOnMap(c.ui)).isFalse()
        declinedOne()
        c.startCircle()
        assertThat(DeclinedProposalsEntry.showOnMap(c.ui)).isFalse()
    }

    @Test fun theGroupRowCountsOnlyForTheOutingIAmIn() {
        val running = OutingUi("o", "Walk", OutingPhase.ACTIVE, 0, "Petr", joined = true)
        assertThat(proposalsRowCount(running, 2)).isEqualTo(2)
        assertThat(proposalsRowCount(running.copy(joined = false), 2)).isEqualTo(0)
        assertThat(proposalsRowCount(running.copy(phase = OutingPhase.ENDED), 2)).isEqualTo(0)
        assertThat(proposalsRowCount(null, 2)).isEqualTo(0)
    }

    private fun render(name: String, dark: Boolean = false) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = dark, colorScheme = if (dark) FieldTickPalettes.dark else FieldTickPalettes.light) {
                CompositionLocalProvider(LocalInspectionMode provides true) {
                    Box(Modifier.fillMaxSize().background(if (dark) Color(0xFF22301E) else Color(0xFFE8EBD9))) {
                        Column(Modifier.align(Alignment.BottomStart).widthIn(max = 560.dp).padding(4.dp)) { CoverageBottomCard(c) }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        val dir = File("build/group-fix-r1").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun renderCollapsedAndExpanded() {
        declinedOne()
        c.dismissUndo()
        render("map_declined_collapsed_light")
        compose.onNodeWithText("Declined proposals (1)").assertExists()
        compose.runOnUiThread { c.openDeclined() }
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("Accept").assertExists()
        compose.onNodeWithText("Preview").assertExists()
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File("build/group-fix-r1/map_declined_expanded_light.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun renderProposalCardDark() {
        val g = joinOuting()
        g.plan.value = proposal("p1", "Halda 2")
        waitFor("prompt") { c.ui.proposal != null }
        render("map_proposal_card_dark", dark = true)
        compose.onNodeWithText("Preview").assertExists()
        compose.onNodeWithText("Not now").assertExists()
    }

    @Test fun renderExpandedCzechLargeFont() {
        RuntimeEnvironment.setQualifiers("+cs")
        RuntimeEnvironment.setFontScale(1.5f)
        declinedOne()
        c.dismissUndo()
        c.openDeclined()
        render("map_declined_expanded_cs_font15")
        compose.onNodeWithText("Odmítnuté návrhy (1)").assertExists()
    }
}
