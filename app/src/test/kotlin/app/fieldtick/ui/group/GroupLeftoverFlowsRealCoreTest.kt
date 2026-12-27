package app.fieldtick.ui.group

import app.fieldtick.data.coverage.AcceptResult
import app.fieldtick.data.coverage.DeclinedRecord
import app.fieldtick.data.coverage.GroupSweepPlan
import app.fieldtick.data.coverage.ProposalEffect
import app.fieldtick.data.coverage.ProposalMemory
import app.fieldtick.data.coverage.SweepProposalTracker
import app.fieldtick.data.db.Find
import app.fieldtick.group.FindSnapshot
import app.fieldtick.group.Group
import app.fieldtick.group.Outing
import app.fieldtick.group.Scenario
import app.fieldtick.group.SimNetwork
import app.fieldtick.group.SimNode
import app.fieldtick.group.SweepPlan
import app.fieldtick.groupui.model.OutingPhase
import app.fieldtick.groupui.model.OutingUi
import app.fieldtick.model.coverage.GeoPoint
import app.fieldtick.model.coverage.GeoPolygon
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import org.junit.Before
import org.junit.Test

/**
 * Flows the round-2 app review did not walk end to end, now with the REAL group engine on a simulated network: an edit or a delete
 * made after the outing ended reaches a friend at the next sync; the bulk Records "Only new" answer changes the level of older finds
 * without sending them; a sweep proposal answered "Not now" can still be accepted later, also after the app restarted.
 */
class GroupLeftoverFlowsRealCoreTest {
    private lateinit var net: SimNetwork
    private lateinit var a: SimNode
    private lateinit var b: SimNode
    private lateinit var group: Group
    private lateinit var outing: Outing

    @Before fun setUp() {
        net = SimNetwork(8_401)
        a = net.node("a"); b = net.node("b")
        Scenario.linkAll(net, listOf(a, b))
        group = Scenario.formGroup(net, a, listOf(b))
        outing = Scenario.outing(net, a, group.id, listOf(b))
    }

    /** Records' rows on phone A, as the find repository would hold them; [GroupFindSync] reads them by id. */
    private val rows = LinkedHashMap<Long, Find>()
    private fun sync() = GroupFindSync({ a.feed }, { id -> rows[id] }, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined, outing = {
        // the same window AppGraph.groupOutingWindow builds
        val o = a.repo.activeOuting.value?.takeIf { it.participating }
        o?.let { GroupFindSync.OutingWindow(it.startMs, a.exec { a.repo.outing(it.id).first() }.finds.filter { f -> f.member == a.id && !f.deleted }.map { f -> f.findUuid }.toSet()) }
    })

    private fun friendSees(o: Outing) = b.exec { b.repo.outing(o.id).first() }.finds.filter { it.member == a.id }

    private fun snapshotOf(f: Find) = GroupFeedSink.snapshot(f)

    @Test fun anEditAndADeleteAfterTheOutingEndedReachTheFriendAtTheNextSync() {
        val keep = Find(id = 1, uuid = "aaaaaaaa-0000-4000-8000-000000000001", wallMs = net.wallNow(), lat = 50.0, lon = 14.0, name = "Vein", isPrivate = true, shareWithGroup = true)
        val gone = Find(id = 2, uuid = "aaaaaaaa-0000-4000-8000-000000000002", wallMs = net.wallNow(), lat = 50.001, lon = 14.0, name = "Dump", isPrivate = true, shareWithGroup = true)
        rows[1] = keep; rows[2] = gone
        a.feed.onFind(snapshotOf(keep)); a.feed.onFind(snapshotOf(gone))
        net.advance(30_000)
        assertThat(friendSees(outing).map { it.name }).containsExactly("Vein", "Dump")
        for (n in listOf(a, b)) n.exec { n.repo.leaveOuting(outing.id) }
        net.advance(120_000)
        assertThat(a.repo.groups.value.single().pastOutings.map { it.id }).contains(outing.id)
        // apart: A edits one find and deletes the other in Records
        net.cut(a, b)
        net.advance(60_000)
        rows[1] = keep.copy(name = "Uraninite vein", note = "under the roots")
        sync().changed(1)
        rows.remove(2)
        sync().deleted(gone.uuid)
        net.advance(30_000)
        assertThat(friendSees(outing).single { it.findUuid == keep.uuid }.name).isEqualTo("Vein")
        // together again: the next sync carries both changes into the ended outing
        net.heal(a, b)
        for (n in listOf(a, b)) n.repo.setControlSyncWanted(true)
        assertThat(net.until(600_000) {
            val seen = friendSees(outing)
            seen.any { it.findUuid == keep.uuid && it.name == "Uraninite vein" && it.note == "under the roots" && !it.deleted } &&
                seen.none { it.findUuid == gone.uuid && !it.deleted }
        }).isTrue()
    }

    @Test fun onlyNewChangesTheLevelOfOlderFindsWithoutSendingThem() {
        val start = outing.startMs
        val old = Find(id = 1, uuid = "bbbbbbbb-0000-4000-8000-000000000001", wallMs = start - 2 * 3_600_000L, lat = 50.0, lon = 14.0, name = "Old heap", isPrivate = true)
        val new = Find(id = 2, uuid = "bbbbbbbb-0000-4000-8000-000000000002", wallMs = net.wallNow(), lat = 50.001, lon = 14.0, name = "New vein", isPrivate = true)
        rows[1] = old; rows[2] = new
        val s = sync()
        // the bulk change to Group asks about the older find only
        val older = kotlinx.coroutines.runBlocking { s.findsFromBeforeOuting(listOf(1L, 2L)) }
        assertThat(older).containsExactly(1L)
        // "Only new": RecordsStore.setFindVisibility(ids, GROUP, shareIds = ids - older)
        rows[1] = old.copy(isPrivate = true, shareWithGroup = true); rows[2] = new.copy(isPrivate = true, shareWithGroup = true)
        s.changed(listOf(2L), visibilityChosen = true)
        s.changed(listOf(1L), visibilityChosen = false)
        net.advance(60_000)
        assertThat(friendSees(outing).map { it.name }).containsExactly("New vein")
        // a later rename of the older find still does not send it (it was made long before the outing)
        rows[1] = rows.getValue(1).copy(name = "Old heap, renamed")
        s.changed(1)
        net.advance(60_000)
        assertThat(friendSees(outing).map { it.name }).containsExactly("New vein")
        // choosing Group for that one find on its own is explicit and shares it
        s.changed(1, visibilityChosen = true)
        assertThat(net.until(60_000) { friendSees(outing).map { it.name }.toSet() == setOf("New vein", "Old heap, renamed") }).isTrue()
    }

    /** [ProposalMemory] that outlives the tracker, as PrefsProposalMemory outlives the process. */
    private class KeptMemory : ProposalMemory {
        var ids: Pair<List<String>, List<String>> = emptyList<String>() to emptyList()
        var details: List<DeclinedRecord> = emptyList()
        override fun load() = ids
        override fun save(declined: List<String>, stopped: List<String>) { ids = declined to stopped }
        override fun loadDeclinedDetails() = details
        override fun saveDeclinedDetails(details: List<DeclinedRecord>) { this.details = details }
    }

    /** The plan as the map sees it (GroupCoverageAdapter.plan). */
    private fun planOn(n: SimNode): GroupSweepPlan? = n.repo.sweep.value?.let {
        GroupSweepPlan(it.plan.planId, GeoPolygon(it.plan.polygon.map { (la, lo) -> GeoPoint(la, lo) }), it.plan.spacingM, it.plan.bearingDeg, it.plan.lineCount, it.plan.params, it.planWriter.hex)
    }

    @Test fun aProposalAnsweredNotNowIsAcceptedLaterAcrossARestart() {
        val poly = listOf(50.0 to 14.0, 50.0 to 14.004, 50.003 to 14.004, 50.003 to 14.0)
        a.exec { a.repo.publishSweepPlan(SweepPlan("plan-halda", poly, 10, 90, 12)) }
        assertThat(net.until(120_000) { planOn(b)?.planId == "plan-halda" }).isTrue()
        val memory = KeptMemory()
        val before = SweepProposalTracker(memory, nowMs = { net.wallNow() })
        assertThat(before.onPlan(planOn(b), b.id.hex, running = null)).isInstanceOf(ProposalEffect.Prompt::class.java)
        before.decline()
        // B's phone restarts (process death): the engine and the tracker come back from storage
        b.crash(); b.restart(); b.repo.setControlSyncWanted(true)
        net.advance(5_000)
        assertThat(net.until(120_000) { planOn(b)?.planId == "plan-halda" && b.repo.activeOuting.value?.id == outing.id }).isTrue()
        val after = SweepProposalTracker(memory, nowMs = { net.wallNow() })
        // not asked again...
        assertThat(after.onPlan(planOn(b), b.id.hex, running = null)).isEqualTo(ProposalEffect.Nothing)
        // ...but listed, and the Group screen's row counts it for the outing B takes part in
        val declined = after.declinedList()
        assertThat(declined.map { it.plan.planId to it.replaced }).containsExactly("plan-halda" to false)
        val o = b.repo.activeOuting.value!!
        val ui = OutingUi(o.id.hex, o.name, OutingPhase.ACTIVE, o.startMs, "Alex", joined = o.participating)
        assertThat(proposalsRowCount(ui, declined.count { !it.replaced })).isEqualTo(1)
        // accepted from the list (the map's "Accept"): adopted, and the group splits the lines with B
        val r = after.acceptDeclined("plan-halda", running = null)
        assertThat(r).isInstanceOf(AcceptResult.Adopt::class.java)
        b.exec { b.repo.acceptSweepPlan("plan-halda", true) }
        assertThat(net.until(120_000) { a.repo.sweep.value?.participants == setOf(a.id, b.id) }).isTrue()
        assertThat(after.declinedList()).isEmpty()
    }
}
