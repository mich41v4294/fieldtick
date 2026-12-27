package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import org.junit.Test

/**
 * Deterministic (virtual time, fixed seeds) regression and gap-filling scenarios for sync: departures, key
 * generations, backlog starvation, huge group histories, compaction, projections after a crash, and two transports.
 */
class SyncRobustnessTest {
    private fun find(net: SimNetwork, uuid: String, name: String) =
        FindSnapshot(uuid, net.wallNow(), 50.0, 14.0, 5f, name, "", 900, 400, 2.0, 1)

    private fun uuid(i: Int) = "00000000-0000-0000-0000-" + i.toString().padStart(12, '0')

    private fun noErrors(net: SimNetwork) { if (net.errors.isNotEmpty()) throw AssertionError("sim errors: " + net.errors.take(3).joinToString("\n") { it.stackTraceToString().lines().take(14).joinToString("\n") }) }

    private fun controlGens(n: SimNode, g: Group) = n.exec { n.store.keyGens(g.id, g.id.hex) }

    @Test fun aMemberLeavingIsLearnedByTheOthersAndTriggersOneRekey() {
        val net = SimNetwork(101)
        val org = net.node("ORG"); val b = net.node("B"); val c = net.node("C")
        Scenario.linkAll(net, listOf(org, b, c))
        val g = Scenario.formGroup(net, org, listOf(b, c))
        Scenario.outing(net, org, g.id, listOf(b, c))
        net.advance(60_000)
        c.exec { c.repo.leaveGroup(g.id) }
        val ok = net.until(120_000) { org.exec { org.repo.members(g.id).first() }.first { it.id == c.id }.state != MemberState.ACTIVE }
        assertThat(ok).isTrue()
        net.advance(10 * 60_000)
        assertThat(controlGens(org, g).map { it ushr 16 }).containsExactly(0, 1)
        assertThat(controlGens(b, g).map { it ushr 16 }).containsExactly(0, 1)
        noErrors(net)
    }

    @Test fun aLeaverWhoseClockRunsHoursAheadDoesNotMakeTheOrganizerRekeyForever() {
        val net = SimNetwork(102)
        val org = net.node("ORG"); val b = net.node("B"); val c = net.node("C")
        Scenario.linkAll(net, listOf(org, b, c))
        val g = Scenario.formGroup(net, org, listOf(b, c))
        Scenario.outing(net, org, g.id, listOf(b, c))
        net.advance(60_000)
        c.skewMs = 3 * 3_600_000L   // its clock is set hours ahead after joining
        c.exec { c.repo.leaveGroup(g.id) }
        net.advance(2 * 3_600_000L)
        // one rotation for the one departure; before the fix every 2 s tick wrote another KeyUpdate
        assertThat(controlGens(org, g).max() ushr 16).isAtMost(2)
        noErrors(net)
    }

    @Test fun summariesStayValidForAGroupWithHundredsOfOutings() {
        val scopes = List(300) { i -> ScopeSummary("%032x".format(i), 0, listOf(StreamSummary(MemberId.of(ByteArray(16) { 1 }), RangeSet.of(1L..10L), 0L))) }
        // a reader that rejects the whole summary would silently stop all sync once a group has enough outings
        val capped = scopes.take(Limits.MAX_SUMMARY_SCOPES)
        assertThat(Bodies.readSummary(Bodies.summary(capped))).isNotNull()
        assertThat(Bodies.summary(capped).size).isLessThan(20_000)
    }

    @Test fun syncKeepsWorkingAfterManyOutingsHaveBeenStarted() {
        val net = SimNetwork(103)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        a.repo.setControlSyncWanted(true); b.repo.setControlSyncWanted(true)
        var newest: Outing? = null
        repeat(150) { i -> val prev = newest; newest = a.exec { a.repo.startOuting(g.id, "O$i") }; if (prev != null) a.exec { a.repo.leaveOuting(prev.id) } }
        net.advance(120_000)
        val last = newest!!
        b.exec { b.repo.joinOuting(last.id, null) }
        a.feed.onFind(find(net, uuid(1), "late-in-a-long-history"))
        val ok = net.until(180_000) { b.exec { b.store.finds(last.id) }.any { it.name == "late-in-a-long-history" } }
        assertThat(ok).isTrue()
        noErrors(net)
    }

    @Test fun eventsWrittenUnderAnOlderKeyAreNotResentForeverToAMemberWhoCannotReadThem() {
        val net = SimNetwork(104)
        val org = net.node("ORG"); val b = net.node("B"); val d = net.node("D"); val late = net.node("L")
        Scenario.linkAll(net, listOf(org, b, d, late))
        val g = Scenario.formGroup(net, org, listOf(b, d))
        val o = Scenario.outing(net, org, g.id, listOf(b, d))
        org.walk(Scenario.straight(net, 50.0, 14.0, 60), 12_000)
        net.advance(15 * 60_000)
        org.exec { org.repo.removeMember(g.id, d.id) }   // rekey: everything above was written under generation 0
        net.advance(60_000)
        Scenario.profile(late, "Late")
        assertThat(Scenario.join(net, org, late, g.id)).isTrue()
        late.repo.setControlSyncWanted(true)
        net.advance(5 * 60_000)
        assertThat(late.exec { late.store.outings(g.id) }.map { it.id }).contains(o.id)
        // quiet period: only heartbeats and summaries may flow, not the generation-0 backlog again and again
        var bytes = 0L
        net.inspect = { bytes += it.size }
        net.advance(10 * 60_000)
        net.inspect = null
        assertThat(bytes).isLessThan(60_000L)
        noErrors(net)
    }

    @Test fun aLongBacklogOfPositionsNeverDelaysFindsOfLaterStreams() {
        val cfg = GroupConfig(queueBudget = 40)
        val net = SimNetwork(105)
        val nodes = List(4) { net.node("N$it", config = cfg) }
        Scenario.linkAll(net, nodes)
        val g = Scenario.formGroup(net, nodes[0], nodes.drop(1))
        val o = Scenario.outing(net, nodes[0], g.id, nodes.drop(1))
        val off = nodes[3]
        off.crash()
        for ((i, n) in nodes.take(3).withIndex()) n.walk(Scenario.straight(net, 50.0 + i * 0.01, 14.0, 150), 12_000)
        net.advance(35 * 60_000)
        for ((i, n) in nodes.take(3).withIndex()) n.feed.onFind(find(net, uuid(10 + i), "find$i"))
        net.advance(60_000)
        off.restart(); off.repo.setControlSyncWanted(true); off.exec { off.repo.joinOuting(o.id, null) }
        val t0 = net.sched.currentTime
        val ok = net.until(120_000) { off.exec { off.store.finds(o.id) }.map { it.name }.containsAll(listOf("find0", "find1", "find2")) }
        assertThat(ok).isTrue()
        assertThat(net.sched.currentTime - t0).isAtMost(90_000L)
        assertThat(net.settle(g.id, maxMs = 3_600_000)).isTrue()
        assertThat(off.view(g.id, o.id)).isEqualTo(nodes[0].view(g.id, o.id))
        noErrors(net)
    }

    @Test fun compactedTracksSurviveAProjectionRebuildAndLongPartitionsStillSettle() {
        val net = SimNetwork(106)
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C")
        Scenario.linkAll(net, listOf(a, b, c))
        val g = Scenario.formGroup(net, a, listOf(b, c))
        val o = Scenario.outing(net, a, g.id, listOf(b, c))
        net.partition(setOf(a, b), setOf(c))
        a.walk(Scenario.straight(net, 50.0, 14.0, 120), 60_000)
        b.walk(Scenario.straight(net, 50.01, 14.0, 120), 60_000)
        c.walk(Scenario.straight(net, 50.02, 14.0, 120), 60_000)
        a.feed.onFind(find(net, uuid(1), "fa")); c.feed.onFind(find(net, uuid(2), "fc"))
        net.advance(2 * 3_600_000L + 600_000L)
        for (n in listOf(a, b, c)) n.exec { n.repo.leaveOuting(o.id) }
        net.advance(60_000)
        for (n in listOf(a, b)) n.exec { n.repo.compact(o.id) }
        val before = a.exec { a.store.trackPoints(o.id, a.id) }
        assertThat(before).isNotEmpty()
        // the wipe-and-recompute that follows a revocation purge must keep what compaction left only as a projection
        a.exec { a.engine.lock.withLock { a.engine.rebuildOutingProjections(a.engine.rts.values.first(), o.id) } }
        assertThat(a.exec { a.store.trackPoints(o.id, a.id) }).isEqualTo(before)
        net.healAll()
        assertThat(net.settle(g.id, maxMs = 3_600_000)).isTrue()
        assertThat(c.exec { c.store.finds(o.id) }.map { it.name }).containsExactly("fa", "fc")
        // no endless resending of compacted ranges once everything is settled
        var bytes = 0L
        net.inspect = { bytes += it.size }
        net.advance(10 * 60_000)
        net.inspect = null
        assertThat(bytes).isLessThan(60_000L)
        noErrors(net)
    }

    @Test fun aCrashBetweenStoringEventsAndWritingProjectionsIsHealedOnRestart() {
        val net = SimNetwork(107)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        a.walk(Scenario.straight(net, 50.0, 14.0, 20), 11_000)
        b.walk(Scenario.straight(net, 50.01, 14.0, 20), 11_000)
        b.feed.onFind(find(net, uuid(1), "kept"))
        b.feed.onCoverage("wm-z21", longArrayOf(CellCodec.encode(21, 5, 5)))
        net.advance(400_000)
        val expect = a.view(g.id, o.id)
        assertThat(expect.finds).hasSize(1)
        a.crash(0)
        a.store.dropProjections()   // the events survived, the projection transaction did not
        a.restart(); a.repo.setControlSyncWanted(true)
        net.advance(30_000)
        assertThat(a.view(g.id, o.id)).isEqualTo(expect)
        noErrors(net)
    }

    @Test fun aPhoneClockJumpingBackNeverMakesItsOwnEventsOrderBeforeEarlierOnes() {
        val net = SimNetwork(108)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        a.feed.onFind(find(net, uuid(1), "first"))
        net.advance(10_000)
        a.skewMs = -2 * 3_600_000L           // the user fixes the clock two hours backwards
        a.feed.onFindEdited(find(net, uuid(1), "edited"))
        net.advance(120_000)
        assertThat(net.settle(g.id)).isTrue()
        // folded by seq, not by wall time: the edit wins on both phones
        assertThat(a.exec { a.store.finds(o.id) }.single().name).isEqualTo("edited")
        assertThat(b.exec { b.store.finds(o.id) }.single().name).isEqualTo("edited")
        val hlcs = a.store.allLive().filter { it.writer == a.id && it.scope == o.id.hex }.sortedBy { it.seq }.map { it.hlcMs }
        assertThat(hlcs).isInOrder()
        noErrors(net)
    }

    @Test fun twoTransportsToTheSamePeerKeepOneLinkAndSurviveLosingEither() {
        val net = SimNetwork(109)
        val a = net.node("A", planes = 2); val b = net.node("B", planes = 2); val c = net.node("C", planes = 2)
        Scenario.linkAll(net, listOf(a, b, c))
        val g = Scenario.formGroup(net, a, listOf(b, c))
        val o = Scenario.outing(net, a, g.id, listOf(b, c))
        for ((i, n) in listOf(a, b, c).withIndex()) n.walk(Scenario.straight(net, 50.0 + i * 0.01, 14.0, 30), 20_000)
        a.feed.onFind(find(net, uuid(1), "one"))
        net.advance(60_000)
        // never two live sessions to one member
        for (n in listOf(a, b, c)) {
            val live = n.repo.syncStatus.value.links.filter { it.state == "LIVE" }
            assertThat(live.mapNotNull { it.peer }.toSet().size).isEqualTo(live.size)
        }
        for (n in listOf(a, b)) net.cutPlane(n, c, 0)     // the first transport to C dies; the second must carry on
        b.feed.onFind(find(net, uuid(2), "two"))
        net.advance(240_000)
        net.cutPlane(a, c, 1); net.healPlane(a, c, 0); net.healPlane(b, c, 0)
        c.feed.onFind(find(net, uuid(3), "three"))
        net.advance(240_000)
        assertThat(net.settle(g.id)).isTrue()
        val v = listOf(a, b, c).map { it.view(g.id, o.id) }
        assertThat(v.all { it == v[0] }).isTrue()
        assertThat(v[0].finds.map { it.name }).containsExactly("one", "two", "three")
        noErrors(net)
    }

    @Test fun onlyEventsBelowTheOldestHeldKeyAreUnreadableNotAHoleBetweenHeldKeys() {
        val net = SimNetwork(110)
        val org = net.node("ORG"); val b = net.node("B")
        Scenario.linkAll(net, listOf(org, b))
        val g = Scenario.formGroup(net, org, listOf(b))
        Scenario.outing(net, org, g.id, listOf(b))
        net.cut(org, b)
        org.exec { org.repo.setProfile("Alex0", 1) }          // control event under generation 0
        org.exec { org.repo.rekey(g.id) }                      // generation 1
        org.exec { org.repo.setProfile("Alex1", 2) }          // control event under generation 1
        org.exec { org.repo.rekey(g.id) }                      // generation 2
        val all = org.store.allLive().filter { it.scope == g.id.hex && it.writer == org.id }
        val ku2 = all.first { it.type == EventType.KEY_UPDATE && it.gen ushr 16 == 2 }
        val gen1 = all.first { it.type == EventType.PROFILE && it.gen ushr 16 == 1 }
        val gen0 = all.filter { it.type == EventType.PROFILE && it.gen == 0 }.maxBy { it.seq }
        // group-orgs: a key update counts only once its causal past (here generation 1's update) is held (16.2), so the key it hands
        // out is put in place directly: what is tested is ingestion with generations 0 and 2 held and 1 missing
        val k2 = org.exec { org.store.loadKey(g.id, g.id.hex, ku2.gen) }!!
        b.exec { b.engine.lock.withLock { b.engine.rts.values.first().keys.getValue(g.id.hex)[ku2.gen] = k2 } }
        val keys = b.engine.rts.values.first().keys.getValue(g.id.hex)
        assertThat(keys.keys.toList()).containsExactly(0, ku2.gen)
        // a member that missed generation 1 may still receive that key: its events are not "unreadable for good"
        assertThat(b.exec { b.engine.ingestForTest(gen1.bytes) }).isEqualTo(GroupEngine.Ing.DROPPED)
        // a joiner that never held generation 0 can never read it
        keys.remove(0)
        assertThat(b.exec { b.engine.ingestForTest(gen0.bytes) }).isEqualTo(GroupEngine.Ing.UNREADABLE)
        noErrors(net)
    }
}
