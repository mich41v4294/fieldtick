package app.fieldtick.ui.map

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.CoverageRepository
import app.fieldtick.data.coverage.CoverageMember
import app.fieldtick.data.coverage.GroupCoverage
import app.fieldtick.data.coverage.GroupSweepPlan
import app.fieldtick.data.coverage.InMemoryGroupCoverage
import app.fieldtick.data.coverage.LineAction
import app.fieldtick.data.coverage.PlanParams
import app.fieldtick.data.db.AreaKind
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.group.MemberId
import app.fieldtick.map.LatLon
import app.fieldtick.model.GeoFix
import app.fieldtick.model.coverage.GeoPolygon
import app.fieldtick.model.coverage.LocalProjection
import app.fieldtick.prefs.UiPrefs
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AreaToolsControllerTest {
    private lateinit var db: FieldTickDatabase
    private lateinit var repo: CoverageRepository
    // The controller's state is written from its scope only (the view model's scope is the main thread): one thread, like production.
    private val scope = CoroutineScope(Dispatchers.Default.limitedParallelism(1) + SupervisorJob())
    private val group = MutableStateFlow<GroupCoverage?>(null)
    private val proj = LocalProjection(50.0, 14.0)
    private var fix: GeoFix? = null
    private val me = MemberId("a".repeat(32))
    private val petr = MemberId("b".repeat(32))
    private lateinit var c: CoverageSweepController

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), FieldTickDatabase::class.java).allowMainThreadQueries().build()
        repo = CoverageRepository(db, Dispatchers.IO) { 1_000L }
        c = CoverageSweepController(
            scope = scope, repo = { repo }, prefs = flowOf(UiPrefs()), updatePrefs = {}, activeSessionId = { null }, group = group,
            speak = {}, tickMs = 3_600_000, ownFix = { fix }, terrain = NoTerrainSource,
        )
        c.start()
        // Let the collectors started above deliver their first values (prefs, areas, the refresh they kick) before a test
        // writes state from the test thread: their read-modify-writes could otherwise overwrite a test's change (Idle).
        runBlocking { delay(300) }
        runBlocking(scope.coroutineContext) { }
    }

    @After fun tearDown() { c.stop(); scope.cancel(); db.close() }

    private fun pt(x: Double, y: Double) = proj.toGeo(LocalProjection.Pt(x, y)).let { LatLon(it.lat, it.lon) }

    private fun waitFor(what: String, cond: () -> Boolean) = runBlocking {
        repeat(500) { if (cond()) return@runBlocking; delay(20) }
        error("timed out: $what")
    }

    private fun rect(w: Double, h: Double) = GeoPolygon(listOf(pt(-w / 2, -h / 2), pt(w / 2, -h / 2), pt(w / 2, h / 2), pt(-w / 2, h / 2)).map { app.fieldtick.model.coverage.GeoPoint(it.lat, it.lon) })

    @Test fun drawEditAndSaveAnArea() {
        c.startDrawing()
        listOf(pt(0.0, 0.0), pt(60.0, 0.0), pt(60.0, 40.0), pt(0.0, 40.0)).forEach(c::editorAdd)
        var m = c.ui.mode as CoverageMode.Editing
        assertThat(m.editor.size).isEqualTo(4)
        c.editorInsert(0)
        c.editorUndo()
        c.editorBeginDrag(2); c.editorDrag(2, pt(70.0, 50.0)); c.editorDrag(2, pt(75.0, 55.0))
        m = c.ui.mode as CoverageMode.Editing
        assertThat(m.editor.size).isEqualTo(4)
        c.editorUndo() // the whole drag is one step
        assertThat(c.corner(2)!!.lat).isWithin(1e-6).of(pt(60.0, 40.0).lat)
        c.saveEditing("Dump")
        waitFor("saved") { c.ui.areas.any { it.name == "Dump" } }
        assertThat(c.ui.areas.single().kind).isEqualTo(AreaKind.DRAWN)
        waitFor("panel") { c.ui.mode is CoverageMode.AreaPanel }
    }

    @Test fun theSimplifiedNoteIsEmittedOnlyForAnAreaThatWasThinned() {
        val notes = java.util.concurrent.CopyOnWriteArrayList<app.fieldtick.data.AreaSimplification>()
        val job = scope.launch { c.simplified.collect { notes += it } }
        runBlocking { delay(100) }
        c.startDrawing()
        listOf(pt(0.0, 0.0), pt(60.0, 0.0), pt(60.0, 40.0), pt(0.0, 40.0)).forEach(c::editorAdd)
        c.saveEditing("Small")
        waitFor("small saved") { c.ui.areas.any { it.name == "Small" } }
        runBlocking { delay(200) }
        assertThat(notes).isEmpty()
        // A wavy ring far above the vertex limit, saved through the external-area path: thinning really removes corners.
        val n = 20_000
        val ring = List(n) {
            val a = 2 * Math.PI * it / n
            val p = pt(2_000.0 * kotlin.math.cos(a) + 0.2 * kotlin.math.sin(a * 300.0), 2_000.0 * kotlin.math.sin(a))
            app.fieldtick.model.coverage.GeoPoint(p.lat, p.lon)
        }
        c.useExternalArea("Huge", GeoPolygon(ring), "layer")
        waitFor("note") { notes.isNotEmpty() }
        assertThat(notes.single().before).isEqualTo(n)
        assertThat(notes.single().after).isAtMost(app.fieldtick.model.coverage.PolygonSimplifier.MAX_VERTICES)
        job.cancel()
    }

    @Test fun anAreaBelowThreeCornersCannotBeSaved() {
        c.startDrawing()
        c.editorAdd(pt(0.0, 0.0)); c.editorAdd(pt(10.0, 0.0))
        c.saveEditing("x")
        Thread.sleep(150)
        assertThat(c.ui.areas).isEmpty()
    }

    @Test fun walkTheBoundaryBecomesAnEditablePolygonWithAltitudes() {
        val ring = buildList {
            for (i in 0 until 40) add(pt(i.toDouble(), 0.0)); for (i in 0 until 30) add(pt(40.0, i.toDouble()))
            for (i in 0 until 40) add(pt(40.0 - i, 30.0)); for (i in 0 until 30) add(pt(0.0, 30.0 - i))
        }
        // The controller's state is written from its scope only: the collectors started in setUp do read-modify-writes of
        // the same state, so the walk runs on that scope too (a test thread write could be lost to a stale copy -> Idle).
        val m = runBlocking(scope.coroutineContext) {
            c.startWalking()
            c.beginWalk()
            ring.forEachIndexed { i, p -> fix = GeoFix(System.currentTimeMillis(), 0, p.lat, p.lon, 4f, 300.0 + i * 0.1); c.walkTick() }
            c.stopWalk()
            c.ui.mode as CoverageMode.Editing
        }
        assertThat(m.kind).isEqualTo(AreaKind.WALKED)
        assertThat(m.editor.size).isAtMost(12)
        assertThat(m.elevation).isNotNull()
        c.saveEditing("Heap")
        waitFor("saved") { c.ui.areas.any { it.name == "Heap" } }
        waitFor("elevation kept") { runBlocking { repo.areas().single().elevationSamples } != null }
    }

    @Test fun aWalkThatGoesNowhereFailsClearly() {
        val m = runBlocking(scope.coroutineContext) {
            c.startWalking(); c.beginWalk()
            fix = GeoFix(System.currentTimeMillis(), 0, 50.0, 14.0, 4f)
            c.walkTick()
            c.stopWalk()
            c.ui.mode as CoverageMode.Walking
        }
        assertThat(m.failed).isNotNull()
    }

    @Test fun circleIsSavedWithItsRadiusAndReopensAsACircle() {
        c.startCircle()
        c.setCircleCentre(app.fieldtick.model.coverage.GeoPoint(50.0, 14.0))
        c.setCircleRadius(60.0)
        c.saveCircle("Pond")
        waitFor("saved") { c.ui.areas.any { it.name == "Pond" } }
        // The save coroutine opens the panel after the list updates; editing before that would be overwritten by it.
        waitFor("panel") { c.ui.mode is CoverageMode.AreaPanel }
        val id = c.ui.areas.single().id
        assertThat(c.ui.areas.single().kind).isEqualTo(AreaKind.CIRCLE)
        c.startEditing(id)
        val m = c.ui.mode as CoverageMode.CircleTool
        assertThat(m.radiusM).isEqualTo(60.0)
        assertThat(m.areaId).isEqualTo(id)
        c.setCircleRadius(80.0)
        c.saveCircle("")
        waitFor("updated") { runBlocking { repo.areas().single().circleRadiusM } == 80.0 }
        assertThat(runBlocking { repo.areas().single().name }).isEqualTo("Pond")
    }

    @Test fun duplicateRenameDeleteManageTheList() {
        val id = runBlocking { repo.saveAreaOf("A", rect(60.0, 40.0), AreaKind.DRAWN)!! }
        waitFor("listed") { c.ui.areas.size == 1 }
        c.duplicateArea(id, "A (copy)")
        waitFor("copy") { c.ui.areas.size == 2 }
        c.renameArea(id, "B")
        waitFor("renamed") { c.ui.areas.any { it.name == "B" } }
        c.deleteArea(id)
        waitFor("deleted") { c.ui.areas.map { it.name } == listOf("A (copy)") }
    }

    /** A wiggly ring of [n] vertices around a [km] x [km] extent (made-up coordinates). */
    private fun bigRing(n: Int, km: Double): GeoPolygon {
        val r = km * 500.0
        return GeoPolygon((0 until n).map { i ->
            val a = 2 * Math.PI * i / n
            val rr = r * (1.0 + 0.15 * Math.sin(a * 13) + 0.05 * Math.sin(a * 97))
            proj.toGeo(LocalProjection.Pt(rr * Math.cos(a), rr * Math.sin(a))).let { app.fieldtick.model.coverage.GeoPoint(it.lat, it.lon) }
        })
    }

    @Test fun planFromAnOpenLargeImportedAreaWhileItIsStillMeasuring() {
        val id = runBlocking { repo.saveAreaOf("Big", bigRing(10_000, 6.0), AreaKind.IMPORTED)!! }
        waitFor("listed") { c.ui.areas.size == 1 }
        c.openArea(id) // its coverage is still being measured when Plan is tapped
        runBlocking(scope.coroutineContext) { c.openPlan(id) }
        assertThat(c.ui.mode).isInstanceOf(CoverageMode.Planning::class.java)
        waitFor("computed") { c.ui.plan?.computation != null }
        Thread.sleep(500) // the measurement of the panel finishes meanwhile and must not undo the plan
        assertThat(c.ui.mode).isInstanceOf(CoverageMode.Planning::class.java)
        assertThat(c.ui.plan).isNotNull()
    }

    @Test fun planPreviewStartsASweepAndRecordsLastSwept() {
        val id = runBlocking { repo.saveAreaOf("A", rect(100.0, 40.0), AreaKind.DRAWN)!! }
        waitFor("listed") { c.ui.areas.size == 1 }
        c.openPlan(id)
        waitFor("preview") { c.ui.plan?.computation?.preview != null }
        assertThat(c.ui.plan!!.computation!!.preview!!.plan.lines).isNotEmpty()
        c.startPlanned()
        waitFor("running") { c.ui.areas.single().sweeping }
        assertThat(c.ui.areas.single().lastSweptMs).isEqualTo(1_000L)
        waitFor("back to idle") { c.ui.mode == CoverageMode.Idle && c.ui.plan == null }
    }

    @Test fun planFromTheOpenAreaPanelWorksOnTheFirstTap() {
        val id = runBlocking { repo.saveAreaOf("A", rect(100.0, 40.0), AreaKind.DRAWN)!! }
        waitFor("listed") { c.ui.areas.size == 1 }
        c.openArea(id)
        c.openPlan(id) // one tap, straight after the panel opened (its measuring is still running)
        assertThat(c.ui.mode).isEqualTo(CoverageMode.Planning(id))
        assertThat(c.ui.plan?.areaId).isEqualTo(id)
        waitFor("preview") { c.ui.plan?.computation?.preview != null }
        assertThat(c.ui.mode).isEqualTo(CoverageMode.Planning(id))
        assertThat(c.ui.plan).isNotNull()
    }

    // ---- group: proposals and claims

    private fun joinOuting(): InMemoryGroupCoverage {
        val g = InMemoryGroupCoverage(CoverageMember(me, "Me", 0xFF0000FF.toInt(), isMe = true), listOf(CoverageMember(petr, "Petr", 0xFFFF0000.toInt())))
        group.value = g
        waitFor("roster") { c.ui.groupMembers == 2 }
        return g
    }

    private fun proposalFrom(id: String, proposer: MemberId) =
        GroupSweepPlan(id, rect(100.0, 40.0), 4, 90, 10, PlanParams("Halda 2", 40, "STRAIGHT").encode(), proposer.hex)

    @Test fun anotherMembersProposalIsOfferedAndDecliningKeepsEverythingAsItWas() {
        val g = joinOuting()
        g.plan.value = proposalFrom("p1", petr)
        waitFor("prompt") { c.ui.proposal != null }
        val p = c.ui.proposal!!
        assertThat(p.proposerName).isEqualTo("Petr")
        assertThat(p.areaName).isEqualTo("Halda 2")
        assertThat(p.lines).isEqualTo(10)
        assertThat(p.minutes).isEqualTo(40)
        assertThat(runBlocking { repo.areas() }).isEmpty() // nothing started on its own
        c.declineProposal()
        assertThat(c.ui.proposal).isNull()
        assertThat(runBlocking { repo.areas() }).isEmpty()
    }

    @Test fun acceptingStartsThePlanAndShowsWhoProposedIt() {
        val g = joinOuting()
        g.plan.value = proposalFrom("p1", petr)
        waitFor("prompt") { c.ui.proposal != null }
        c.acceptProposal()
        waitFor("sweep") { c.ui.sweep != null }
        assertThat(c.ui.sweep!!.areaName).isEqualTo("Halda 2")
        assertThat(c.ui.sweep!!.proposerName).isEqualTo("Petr")
        assertThat(c.ui.sweep!!.proposedByMe).isFalse()
        assertThat(c.ui.proposal).isNull()
    }

    @Test fun acceptingWhileASweepRunsAsksFirstAndKeepingMineChangesNothing() {
        val g = joinOuting()
        val mine = runBlocking { repo.saveAreaOf("Mine", rect(80.0, 40.0), AreaKind.DRAWN)!! }
        runBlocking { repo.startSweep(mine, 4.0) }
        waitFor("mine running") { c.ui.sweep != null }
        g.plan.value = proposalFrom("p2", petr)
        waitFor("prompt") { c.ui.proposal != null }
        c.acceptProposal()
        assertThat(c.ui.proposal!!.replacing).isEqualTo("Mine")
        c.cancelReplace()
        assertThat(c.ui.proposal!!.replacing).isNull()
        assertThat(c.ui.sweep!!.areaName).isEqualTo("Mine")
        c.acceptProposal(); c.confirmReplace()
        waitFor("replaced") { c.ui.sweep?.areaName == "Halda 2" }
    }

    @Test fun myOwnProposalStartsAtOnceAndNobodyPromptsMe() {
        val g = joinOuting()
        val id = runBlocking { repo.saveAreaOf("Mine", rect(100.0, 40.0), AreaKind.DRAWN)!! }
        waitFor("listed") { c.ui.areas.size == 1 }
        c.openPlan(id)
        waitFor("preview") { c.ui.plan?.computation?.preview != null }
        c.startPlanned()
        waitFor("published") { g.publishedPlans.isNotEmpty() }
        assertThat(g.publishedPlans.single().proposerHex).isEqualTo(me.hex)
        assertThat(g.publishedPlans.single().meta.name).isEqualTo("Mine")
        waitFor("running") { c.ui.sweep != null }
        assertThat(c.ui.sweep!!.proposedByMe).isTrue()
        assertThat(c.ui.proposal).isNull()
    }

    @Test fun tappingALineOffersToTakeItAndThenToReleaseIt() {
        val g = joinOuting()
        g.plan.value = proposalFrom("p3", me)
        waitFor("sweep") { c.ui.sweep != null }
        // Ids sort a < b: I have lines 0-4, Petr 5-9. Line 7 is Petr's.
        assertThat(c.onLineTapped(7)).isTrue()
        assertThat(c.ui.line!!.ownerName).isEqualTo("Petr")
        assertThat(c.ui.line!!.action).isEqualTo(LineAction.CLAIM)
        c.claimSelectedLine(true)
        waitFor("claimed") { g.claims.value[7] == me && c.ui.line?.action == LineAction.RELEASE }
        assertThat(c.ui.line!!.ownerIsMe).isTrue()
        c.claimSelectedLine(false)
        waitFor("released") { g.claims.value.isEmpty() && c.ui.line?.action == LineAction.CLAIM }
        c.closeLine()
        assertThat(c.ui.line).isNull()
    }

    @Test fun tappingALineWithoutAGroupSweepDoesNothing() {
        assertThat(c.onLineTapped(1)).isFalse()
    }

    @Test fun endingASweepAsksFirstThenShowsASummaryAndCanBeContinued() {
        val id = runBlocking { repo.saveAreaOf("Halda", rect(80.0, 40.0), AreaKind.DRAWN)!! }
        runBlocking { repo.startSweep(id, 4.0) }
        waitFor("running") { c.ui.sweep != null }
        // Ask: nothing ends yet; the dialog shows what has been done so far.
        c.askStopSweep()
        waitFor("confirm") { c.ui.endSweep != null }
        assertThat(c.ui.endSweep!!.ended).isFalse()
        assertThat(c.ui.endSweep!!.linesTotal).isEqualTo(c.ui.sweep!!.totalLines)
        assertThat(c.ui.endSweep!!.areaName).isEqualTo("Halda")
        // "Resume later": the dialog closes, the sweep keeps running and stays saved.
        c.dismissEnd()
        assertThat(c.ui.endSweep).isNull()
        assertThat(runBlocking { repo.areas() }.single().sweepActive).isTrue()
        // End: the sweep stops and the summary of the ended sweep is shown.
        c.askStopSweep()
        waitFor("confirm again") { c.ui.endSweep != null }
        c.stopSweep()
        waitFor("summary") { c.ui.endSweep?.ended == true && c.ui.sweep == null }
        assertThat(runBlocking { repo.areas() }.single().sweepActive).isFalse()
        assertThat(c.ui.endSweep!!.canContinue).isTrue()
        assertThat(c.ui.endSweep!!.percent).isAtLeast(0)
        // Continue: the same sweep is running again, counting what was walked.
        c.continueSweep()
        waitFor("running again") { c.ui.sweep != null && c.ui.endSweep == null || c.ui.sweepFailed }
        assertThat(c.ui.sweepFailed).isFalse()
        assertThat(runBlocking { repo.areas() }.single().sweepActive).isTrue()
    }

    @Test fun aCircleShowsTheExactAreaOfItsRadius() {
        c.startCircle()
        c.setCircleCentre(app.fieldtick.model.coverage.GeoPoint(50.0, 14.0))
        c.setCircleRadius(30.0)
        c.saveCircle("Kruh")
        waitFor("row") { c.ui.areas.isNotEmpty() }
        c.openAreas()
        waitFor("rows") { c.ui.areas.firstOrNull()?.areaM2?.let { it > 0 } == true }
        assertThat(c.ui.areas.single().areaM2).isWithin(0.5).of(Math.PI * 30.0 * 30.0)
    }
}
