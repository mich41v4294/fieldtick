package app.fieldtick.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.backup.BackupSource
import app.fieldtick.data.coverage.AcceptResult
import app.fieldtick.data.coverage.GroupSweepPlan
import app.fieldtick.data.coverage.LineAction
import app.fieldtick.data.coverage.LineClaims
import app.fieldtick.data.coverage.PlanParams
import app.fieldtick.data.coverage.ProposalEffect
import app.fieldtick.data.coverage.RunningSweep
import app.fieldtick.data.coverage.SweepProposalTracker
import app.fieldtick.data.db.AreaKind
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.settings.SettingsRepository
import app.fieldtick.group.MemberId
import app.fieldtick.model.coverage.AreaEditor
import app.fieldtick.model.coverage.CircleArea
import app.fieldtick.model.coverage.GeoPoint
import app.fieldtick.model.coverage.GeoPolygon
import app.fieldtick.model.coverage.LocalProjection
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.zip.ZipFile

private val proj = LocalProjection(50.0, 14.0)
private fun rect(w: Double, h: Double) = GeoPolygon(
    listOf(Pt(0.0, 0.0), Pt(w, 0.0), Pt(w, h), Pt(0.0, h)).map { proj.toGeo(it) },
)
private fun Pt(x: Double, y: Double) = LocalProjection.Pt(x, y)

@RunWith(RobolectricTestRunner::class)
class AreaRepositoryTest {
    private val g = TestGraph()
    private var now = 1_000L
    private val repo = CoverageRepository(g.db, Dispatchers.IO) { now }

    @After fun tearDown() = g.close()

    @Test fun savedAreasKeepKindCircleAndWalkAltitudes() = runBlocking<Unit> {
        val circle = CircleArea.polygon(GeoPoint(50.0, 14.0), 40.0)!!
        val id = repo.saveAreaOf("Pond", circle, AreaKind.CIRCLE, circle = Triple(50.0, 14.0, 40.0))!!
        val walked = repo.saveAreaOf("Heap", rect(60.0, 40.0), AreaKind.WALKED, elevationSamples = "50.000000,14.000000,301.5")!!
        val a = repo.areas().first { it.id == id }
        assertThat(AreaKind.of(a.kind)).isEqualTo(AreaKind.CIRCLE)
        assertThat(a.circleRadiusM).isEqualTo(40.0)
        assertThat(repo.areas().first { it.id == walked }.elevationSamples).contains("301.5")
        assertThat(repo.saveAreaOf("bad", GeoPolygon(listOf(GeoPoint(1.0, 1.0))), AreaKind.DRAWN)).isNull()
    }

    @Test fun editingTheShapeKeepsNameAndCoverageAndStopsItsSweep() = runBlocking<Unit> {
        val id = repo.saveAreaOf("Dump", rect(100.0, 40.0), AreaKind.DRAWN)!!
        repo.startSweep(id, 4.0)
        assertThat(repo.areas().single().sweepActive).isTrue()
        val edited = AreaEditor.of(rect(100.0, 40.0)).move(2, proj.toGeo(Pt(120.0, 60.0))).polygon!!
        assertThat(repo.updateAreaShape(id, edited)).isTrue()
        val a = repo.areas().single()
        assertThat(a.name).isEqualTo("Dump")
        assertThat(a.sweepActive).isFalse()
        assertThat(a.createdWallMs).isEqualTo(1_000L)
        assertThat(app.fieldtick.model.coverage.PolygonCodec.decode(a.polygon)!!.outer[2].lat).isWithin(1e-6).of(edited.outer[2].lat)
        // Edited circle becomes an ordinary drawn area: its centre and radius no longer describe it.
        val c = repo.saveAreaOf("Pond", CircleArea.polygon(GeoPoint(50.0, 14.0), 30.0)!!, AreaKind.CIRCLE, circle = Triple(50.0, 14.0, 30.0))!!
        repo.updateAreaShape(c, edited)
        assertThat(repo.areas().first { it.id == c }.circleRadiusM).isNull()
        assertThat(AreaKind.of(repo.areas().first { it.id == c }.kind)).isEqualTo(AreaKind.DRAWN)
        assertThat(repo.updateAreaShape(999, edited)).isFalse()
    }

    @Test fun duplicateCopiesTheShapeButNotTheSweep() = runBlocking<Unit> {
        val id = repo.saveAreaOf("Dump", rect(100.0, 40.0), AreaKind.WALKED, elevationSamples = "50.0,14.0,300.0")!!
        repo.startSweep(id, 4.0, groupPlanId = "p1", proposerHex = "a".repeat(32))
        now = 5_000L
        val copy = repo.duplicateArea(id, "Dump (copy)")!!
        val c = repo.areas().first { it.id == copy }
        assertThat(c.name).isEqualTo("Dump (copy)")
        assertThat(c.sweepActive).isFalse()
        assertThat(c.groupPlanId).isNull()
        assertThat(c.lastSweptWallMs).isNull()
        assertThat(c.elevationSamples).isNotNull()
        assertThat(c.polygon).isEqualTo(repo.areas().first { it.id == id }.polygon)
        assertThat(repo.duplicateArea(999, "x")).isNull()
    }

    @Test fun startingASweepRecordsLastSweptAndCanCountEarlierSurveys() = runBlocking<Unit> {
        val id = repo.saveAreaOf("Dump", rect(100.0, 40.0), AreaKind.DRAWN)!!
        now = 7_000L
        repo.startSweep(id, 4.0)
        assertThat(repo.areas().single().lastSweptWallMs).isEqualTo(7_000L)
        assertThat(repo.areas().single().sweepStartedWallMs).isEqualTo(7_000L)
        repo.stopSweep()
        now = 9_000L
        repo.startSweep(id, 4.0, countEarlier = true)
        val a = repo.areas().single()
        assertThat(a.sweepStartedWallMs).isEqualTo(0L) // every earlier survey counts
        assertThat(a.lastSweptWallMs).isEqualTo(9_000L)
        // The lines are the same either way: indices must not move.
        assertThat(CoverageRepository.planOf(a)!!.plan.lines).hasSize(10)
    }

    @Test fun adoptingAProposalRemembersWhoProposedIt() = runBlocking<Unit> {
        val plan = GroupSweepPlan("plan-9", rect(100.0, 40.0), 4, 90, 10, "n=Halda 2", proposerHex = "b".repeat(32))
        repo.adoptGroupPlan(plan, "Halda 2")!!
        assertThat(repo.areas().single().groupProposerHex).isEqualTo("b".repeat(32))
        repo.stopSweep()
        assertThat(repo.areas().single().groupProposerHex).isNull()
        // The area keeps the plan's id, so the same plan can be started again from it.
        assertThat(repo.areas().single().groupPlanId).isEqualTo("plan-9")
    }

    /** "Delete friends' data": an area adopted from a deleted group's plan keeps no friend's member id (data review r2 #14). */
    @Test fun deletingAGroupsDataUnlinksAreasItsMembersProposed() = runBlocking<Unit> {
        repo.adoptGroupPlan(GroupSweepPlan("plan-f", rect(100.0, 40.0), 4, 90, 10, "n=Halda", proposerHex = "b".repeat(32)), "Halda")!!
        val keep = repo.saveArea("Other", rect(50.0, 50.0))!!
        assertThat(repo.unlinkGroupProposers(listOf("c".repeat(32)))).isEqualTo(0)
        assertThat(repo.unlinkGroupProposers(listOf("b".repeat(32), "c".repeat(32)))).isEqualTo(1)
        val a = repo.areas().first { it.name == "Halda" }
        assertThat(a.groupProposerHex).isNull()
        assertThat(a.groupPlanId).isNull()
        assertThat(a.sweepActive).isFalse()
        assertThat(a.polygon).isNotEmpty() // the area itself stays
        assertThat(repo.areas().map { it.id }).contains(keep)
        assertThat(repo.unlinkGroupProposers(emptyList())).isEqualTo(0)
    }
}

class SweepProposalTrackerTest {
    private val me = "a".repeat(32)
    private val petr = "b".repeat(32)
    private fun plan(id: String, proposer: String?) = GroupSweepPlan(id, rect(100.0, 40.0), 4, 90, 10, PlanParams("Halda 2", 40, "STRAIGHT").encode(), proposer)

    @Test fun myOwnProposalStartsAtOnceAndOthersAreAsked() {
        val t = SweepProposalTracker()
        assertThat(t.onPlan(plan("p1", me), me, null)).isInstanceOf(ProposalEffect.Adopt::class.java)
        assertThat(t.pending).isNull()
        val e = t.onPlan(plan("p2", petr), me, null)
        assertThat(e).isInstanceOf(ProposalEffect.Prompt::class.java)
        assertThat(t.pending!!.planId).isEqualTo("p2")
    }

    @Test fun anUnknownProposerKeepsTheOldAutoStart() {
        assertThat(SweepProposalTracker().onPlan(plan("p1", null), me, null)).isInstanceOf(ProposalEffect.Adopt::class.java)
    }

    @Test fun acceptAdoptsWhenNothingRuns() {
        val t = SweepProposalTracker()
        t.onPlan(plan("p2", petr), me, null)
        val r = t.accept(null)
        assertThat((r as AcceptResult.Adopt).plan.planId).isEqualTo("p2")
        assertThat(t.pending).isNull()
        assertThat(t.accept(null)).isEqualTo(AcceptResult.NoProposal)
    }

    @Test fun acceptingWhileASweepRunsNeedsConfirmation() {
        val t = SweepProposalTracker()
        val running = RunningSweep("Dump A", "p1")
        t.onPlan(plan("p2", petr), me, running)
        val r = t.accept(running) as AcceptResult.NeedsConfirmation
        assertThat(r.runningName).isEqualTo("Dump A")
        assertThat(t.pending).isNotNull() // still waiting for the answer
        assertThat(t.confirmAccept()).isInstanceOf(AcceptResult.Adopt::class.java)
        assertThat(t.pending).isNull()
        // A solo sweep (no plan id) counts as running, too.
        t.onPlan(plan("p3", petr), me, RunningSweep("Mine", null))
        assertThat(t.accept(RunningSweep("Mine", null))).isInstanceOf(AcceptResult.NeedsConfirmation::class.java)
    }

    @Test fun undoReopensTheDeclinedProposal() {
        val memory = object : app.fieldtick.data.coverage.ProposalMemory {
            var declined = emptyList<String>()
            override fun load() = declined to emptyList<String>()
            override fun save(declined: List<String>, stopped: List<String>) { this.declined = declined }
        }
        val t = SweepProposalTracker(memory)
        t.onPlan(plan("p2", petr), me, null)
        t.decline()
        assertThat(t.lastDeclined).isEqualTo("p2")
        assertThat(memory.declined).containsExactly("p2")
        assertThat(t.reopen("p2")).isTrue()
        assertThat(t.pending!!.planId).isEqualTo("p2")
        assertThat(memory.declined).isEmpty()
        assertThat(t.reopen("p2")).isFalse() // not declined any more
    }

    @Test fun acceptFromTheDeclinedListFollowsTheNormalFlagAndForgetsTheDecline() {
        val t = SweepProposalTracker()
        val running = RunningSweep("Dump A", "p1")
        t.onPlan(plan("p2", petr), me, running)
        t.decline()
        val listed = t.declinedList().single()
        assertThat(listed.plan.planId).isEqualTo("p2")
        assertThat(listed.replaced).isFalse()
        val r = t.acceptDeclined("p2", running) as AcceptResult.NeedsConfirmation
        assertThat(r.runningName).isEqualTo("Dump A")
        assertThat(t.declinedList()).isEmpty()
        assertThat((t.confirmAccept() as AcceptResult.Adopt).plan.planId).isEqualTo("p2")
        // Without a running sweep it adopts at once.
        t.onPlan(plan("p3", petr), me, null); t.decline()
        assertThat(t.acceptDeclined("p3", null)).isInstanceOf(AcceptResult.Adopt::class.java)
    }

    @Test fun aSupersededDeclinedProposalIsListedAsReplacedAndCannotBeAccepted() {
        val t = SweepProposalTracker()
        t.onPlan(plan("p2", petr), me, null)
        t.decline()
        t.onPlan(plan("p3", petr), me, null) // newer plan from the outing
        val listed = t.declinedList().single()
        assertThat(listed.replaced).isTrue()
        assertThat(t.acceptDeclined("p2", null)).isEqualTo(AcceptResult.NoProposal)
        assertThat(t.declinedList()).hasSize(1) // still listed, as replaced
    }

    @Test fun aDeclinePersistedBeforeARestartIsListedOnceItsPlanIsSeenAgain() {
        val memory = object : app.fieldtick.data.coverage.ProposalMemory {
            override fun load() = listOf("p2") to emptyList<String>()
            override fun save(declined: List<String>, stopped: List<String>) {}
        }
        val t = SweepProposalTracker(memory)
        assertThat(t.declinedList()).isEmpty()
        assertThat(t.onPlan(plan("p2", petr), me, null)).isEqualTo(ProposalEffect.Nothing)
        assertThat(t.declinedList().single().replaced).isFalse()
        assertThat(t.acceptDeclined("p2", null)).isInstanceOf(AcceptResult.Adopt::class.java)
    }

    @Test fun decliningKeepsTheRunningPlanAndNeverAsksAgain() {
        val t = SweepProposalTracker()
        val running = RunningSweep("Dump A", "p1")
        t.onPlan(plan("p2", petr), me, running)
        t.decline()
        assertThat(t.pending).isNull()
        // The same plan comes round again (reconnect, replay): no prompt.
        assertThat(t.onPlan(plan("p2", petr), me, running)).isEqualTo(ProposalEffect.Nothing)
        // A newer plan is a new question.
        assertThat(t.onPlan(plan("p3", petr), me, running)).isInstanceOf(ProposalEffect.Prompt::class.java)
    }

    private class MemoryStore(var declined: List<String> = emptyList(), var stopped: List<String> = emptyList()) : app.fieldtick.data.coverage.ProposalMemory {
        override fun load() = declined to stopped
        override fun save(declined: List<String>, stopped: List<String>) { this.declined = declined; this.stopped = stopped }
    }

    @Test fun aDeclinedProposalIsNotAskedAgainAfterARestart() {
        val store = MemoryStore()
        val before = SweepProposalTracker(store)
        before.onPlan(plan("p2", petr), me, null)
        before.decline()
        assertThat(store.declined).containsExactly("p2")
        // New process, same stored answers.
        val after = SweepProposalTracker(store)
        assertThat(after.onPlan(plan("p2", petr), me, null)).isEqualTo(ProposalEffect.Nothing)
        assertThat(after.pending).isNull()
        assertThat(after.onPlan(plan("p3", petr), me, null)).isInstanceOf(ProposalEffect.Prompt::class.java)
    }

    @Test fun aStoppedPlanIsNotAdoptedAgainAfterARestartAndAnOutingEndDoesNotForgetAnswers() {
        val store = MemoryStore()
        val t = SweepProposalTracker(store)
        t.stopped("p1")
        t.onPlan(plan("p2", petr), me, null)
        t.decline()
        t.reset() // the outing ended
        val again = SweepProposalTracker(store)
        assertThat(again.onPlan(plan("p1", me), me, null)).isEqualTo(ProposalEffect.Nothing)
        assertThat(again.onPlan(plan("p2", petr), me, null)).isEqualTo(ProposalEffect.Nothing)
    }

    @Test fun aNewerProposalReplacesAnUnansweredOne() {
        val t = SweepProposalTracker()
        t.onPlan(plan("p2", petr), me, null)
        t.onPlan(plan("p3", petr), me, null)
        assertThat(t.pending!!.planId).isEqualTo("p3")
    }

    @Test fun aPlanAlreadyRunningHereOrStoppedHereIsLeftAlone() {
        val t = SweepProposalTracker()
        assertThat(t.onPlan(plan("p2", petr), me, RunningSweep("Halda", "p2"))).isEqualTo(ProposalEffect.Nothing)
        t.stopped("p1")
        assertThat(t.onPlan(plan("p1", me), me, null)).isEqualTo(ProposalEffect.Nothing)
        assertThat(t.onPlan(plan("p4", me), me, null)).isInstanceOf(ProposalEffect.Adopt::class.java)
    }

    @Test fun noPlanClearsThePrompt() {
        val t = SweepProposalTracker()
        t.onPlan(plan("p2", petr), me, null)
        t.onPlan(null, me, null)
        assertThat(t.pending).isNull()
    }

    @Test fun paramsRoundTripAndKeepForeignKeys() {
        val p = PlanParams("Halda č. 2", 40, "FOLLOW_CONTOURS", true, mapOf("p" to "abc;def|=="))
        val back = PlanParams.decode(p.encode())
        assertThat(back).isEqualTo(p)
        assertThat(PlanParams.decode("")).isEqualTo(PlanParams())
        assertThat(PlanParams.decode("nonsense\neta=x\n=5").etaMinutes).isEqualTo(0)
        assertThat(PlanParams("a\nb").encode()).isEqualTo("n=a b")
        assertThat(PlanParams("x".repeat(100)).name.length).isEqualTo(100)
        assertThat(PlanParams.decode(PlanParams("x".repeat(100)).encode()).name.length).isEqualTo(PlanParams.MAX_NAME)
    }
}

class LineClaimsTest {
    private val me = MemberId("a".repeat(32))
    private val petr = MemberId("b".repeat(32))
    private val assignment = mapOf(me to listOf(0, 1, 2), petr to listOf(3, 4, 5))

    @Test fun takingAnotherMembersLine() {
        assertThat(LineClaims.actionFor(4, false, assignment, emptyMap(), me)).isEqualTo(LineAction.CLAIM)
    }

    @Test fun myOwnLinesNeedNoClaimUnlessIClaimedThem() {
        assertThat(LineClaims.actionFor(1, false, assignment, emptyMap(), me)).isEqualTo(LineAction.NONE)
        assertThat(LineClaims.actionFor(1, false, assignment, mapOf(1 to me), me)).isEqualTo(LineAction.RELEASE)
    }

    @Test fun aLineSomebodyClaimedOnPurposeIsNotStolen() {
        assertThat(LineClaims.actionFor(4, false, assignment, mapOf(4 to petr), me)).isEqualTo(LineAction.NONE)
    }

    @Test fun doneLinesHaveNoAction() {
        assertThat(LineClaims.actionFor(4, true, assignment, emptyMap(), me)).isEqualTo(LineAction.NONE)
    }

    @Test fun ownerComesFromTheSplit() {
        assertThat(LineClaims.ownerOf(4, assignment)).isEqualTo(petr)
        assertThat(LineClaims.ownerOf(9, assignment)).isNull()
    }

    @Test fun claimThroughTheGroupContractWinsInTheSplit() = runBlocking<Unit> {
        val group = app.fieldtick.data.coverage.InMemoryGroupCoverage(app.fieldtick.data.coverage.CoverageMember(me, "Me", 0, isMe = true), listOf(app.fieldtick.data.coverage.CoverageMember(petr, "Petr", 0)))
        group.claimLine("p1", 4, true)
        val split = app.fieldtick.group.SweepSplit.assign(6, listOf(me, petr), group.claims.value)
        assertThat(split.getValue(me)).contains(4)
        group.claimLine("p1", 4, false)
        assertThat(group.claims.value).isEmpty()
    }
}

@RunWith(RobolectricTestRunner::class)
class AreaBackupTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After fun tearDown() = scope.cancel()

    @Test fun backupCarriesSavedAreasAndDropsOnlyTheGroupPlanLink() = runBlocking<Unit> {
        val g = TestGraph(db = FieldTickDatabase.build(ctx, name = "area-backup.db"))
        val repo = CoverageRepository(g.db, Dispatchers.IO) { T0 }
        val plain = repo.saveAreaOf("Halda 1", rect(80.0, 50.0), AreaKind.WALKED, "layer", elevationSamples = "50.0,14.0,310.0")!!
        val shared = repo.adoptGroupPlan(GroupSweepPlan("plan-1", rect(100.0, 40.0), 4, 90, 10, "", "b".repeat(32)), "Halda 2")!!.area.id
        val settings = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(ctx.filesDir, "area-backup.preferences_pb") })
        val archive = BackupSource(ctx, g.db, settings, g.files, Dispatchers.IO) { T0 }.createBackup()
        val copy = File(ctx.cacheDir, "area-copy.db")
        ZipFile(archive.file).use { z -> z.getInputStream(z.getEntry("database/fieldtick.db")).use { i -> copy.outputStream().use { i.copyTo(it) } } }
        val d = SQLiteDatabase.openDatabase(copy.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            d.rawQuery("SELECT id, name, kind, elevationSamples, sweepActive, groupPlanId, groupProposerHex, sourceLabel FROM survey_areas ORDER BY id", null).use { c ->
                assertThat(c.count).isEqualTo(2)
                c.moveToFirst()
                assertThat(c.getLong(0)).isEqualTo(plain)
                assertThat(c.getString(1)).isEqualTo("Halda 1")
                assertThat(c.getString(2)).isEqualTo("WALKED")
                assertThat(c.getString(3)).contains("310.0")
                assertThat(c.getString(7)).isEqualTo("layer")
                c.moveToNext()
                assertThat(c.getLong(0)).isEqualTo(shared)
                assertThat(c.getString(1)).isEqualTo("Halda 2") // the area stays, only the shared sweep is gone
                assertThat(c.getInt(4)).isEqualTo(0)
                assertThat(c.isNull(5)).isTrue()
                assertThat(c.isNull(6)).isTrue()
            }
        } finally { d.close(); copy.delete(); g.close() }
    }
}

@RunWith(RobolectricTestRunner::class)
class HugeAreaTest {
    private val g = TestGraph()
    private val repo = CoverageRepository(g.db, Dispatchers.IO) { 1_000L }

    @After fun tearDown() = g.close()

    private fun hugeRing(n: Int) = List(n) {
        val a = 2 * Math.PI * it / n
        proj.toGeo(LocalProjection.Pt(4_000.0 * kotlin.math.cos(a) + 0.2 * kotlin.math.sin(a * 300.0), 4_000.0 * kotlin.math.sin(a)))
    }

    @Test fun hundredThousandVertexAreaIsSimplifiedOnSaveAndReadsBack() = runBlocking<Unit> {
        val id = repo.saveAreaOf("Big", GeoPolygon(hugeRing(100_000)), AreaKind.IMPORTED, "layer")!!
        val saved = repo.areas().single { it.id == id }
        val decoded = app.fieldtick.model.coverage.PolygonCodec.decode(saved.polygon)!!
        assertThat(decoded.outer.size).isAtMost(app.fieldtick.model.coverage.PolygonSimplifier.MAX_VERTICES)
        assertThat(decoded.outer.size).isAtLeast(100)
    }

    @Test fun simplificationIsReportedWithBothCountsForAHugePolygon() = runBlocking<Unit> {
        val seen = mutableListOf<AreaSimplification>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch { repo.simplifications.collect { seen += it } }
        val id = repo.saveAreaOf("Big", GeoPolygon(hugeRing(100_000)), AreaKind.IMPORTED, "layer")!!
        val stored = app.fieldtick.model.coverage.PolygonCodec.decode(repo.areas().single { it.id == id }.polygon)!!
        job.cancel()
        assertThat(seen).hasSize(1)
        assertThat(seen.single().before).isEqualTo(100_000)
        assertThat(seen.single().after).isEqualTo(stored.outer.size)
        assertThat(seen.single().after).isAtMost(app.fieldtick.model.coverage.PolygonSimplifier.MAX_VERTICES)
    }

    @Test fun nothingIsReportedForSmallPolygons() = runBlocking<Unit> {
        val seen = mutableListOf<AreaSimplification>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch { repo.simplifications.collect { seen += it } }
        repo.saveArea("Small", rect(60.0, 40.0))
        repo.saveAreaOf("Small 2", rect(30.0, 40.0), AreaKind.DRAWN)
        repo.importSharedAreas(listOf("Shared" to rect(20.0, 20.0)), "trip")
        job.cancel()
        assertThat(seen).isEmpty()
    }

    @Test fun smallAreaIsStoredUnchanged() = runBlocking<Unit> {
        val poly = rect(60.0, 40.0)
        val id = repo.saveArea("Small", poly)!!
        assertThat(app.fieldtick.model.coverage.PolygonCodec.decode(repo.areas().single { it.id == id }.polygon)!!.outer).hasSize(4)
    }

    @Test fun oversizedLegacyRowIsRepairedAndOtherAreasStillLoad() = runBlocking<Unit> {
        val ok = repo.saveArea("Fine", rect(60.0, 40.0))!!
        // An older version stored every vertex: write the big text straight into the row, bypassing the repository.
        val bigText = app.fieldtick.model.coverage.PolygonCodec.encode(GeoPolygon(hugeRing(100_000)))
        assertThat(bigText.length).isGreaterThan(2_000_000)
        val bigId = repo.saveArea("Legacy", rect(10.0, 10.0))!!
        g.db.openHelper.writableDatabase.execSQL("UPDATE survey_areas SET polygon = ? WHERE id = ?", arrayOf<Any>(bigText, bigId))
        // Reading must not throw, and the repair brings the area back small.
        val areas = repo.areas()
        assertThat(areas.map { it.id }).contains(ok)
        val back = areas.single { it.id == bigId }
        assertThat(app.fieldtick.model.coverage.PolygonCodec.decode(back.polygon)!!.outer.size)
            .isAtMost(app.fieldtick.model.coverage.PolygonSimplifier.MAX_VERTICES)
        assertThat(repo.observeAreas().first().map { it.id }).containsAtLeast(ok, bigId)
    }
}
