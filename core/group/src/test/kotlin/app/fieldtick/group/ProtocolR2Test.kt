package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import org.junit.Test

/**
 * Second protocol verification round (group-r2-protocol): one test per finding, each failing before its fix, plus adversarial scenarios
 * (a member replaying old envelopes, forged summaries, acks and markers, leave/rejoin churn, eight phones at the Nearby link cap).
 */
class ProtocolR2Test {
    private fun rtOf(n: SimNode, g: GroupId) = n.engine.rts.getValue(g)
    private fun stateOf(viewer: SimNode, g: GroupId, who: SimNode): MemberState? = viewer.members(g).firstOrNull { it.id == who.id }?.state
    /** The control key's epoch (group-orgs: generations are `epoch << 16 | tag`, one rotation = one epoch, GROUP_MODE.md 16.3). */
    private fun controlGen(n: SimNode, g: GroupId): Int = n.exec { n.engine.lock.withLock { rtOf(n, g).currentGen(g.hex)?.let { it ushr 16 } ?: -1 } }

    // ------------------------------------------------------------------------------------------------ roster cap

    /**
     * The roster fold capped the group at 8 members *ever*: members who left or were removed stayed in the count, so once eight people
     * had been in a group nobody could join it again, although the inviter (which counts active members) approved and handed over the
     * keys. The joiner's own Welcome seed (departed members included) also crowded out its own endorsement.
     */
    @Test fun aGroupStaysJoinableAfterMembersLeftOnceEightHaveBeenIn() {
        val net = SimNetwork(3_001).apply { linkCaps = false }
        val nodes = List(8) { net.node("P$it") }
        val newcomer = net.node("NEW")
        Scenario.linkAll(net, nodes + newcomer)
        val g = Scenario.formGroup(net, nodes[0], nodes.drop(1))
        for (n in nodes) n.repo.setControlSyncWanted(true)
        net.advance(60_000)
        for (l in listOf(nodes[3], nodes[5])) { l.exec { l.repo.leaveGroup(g.id) }; net.advance(60_000) }
        val stay = nodes - nodes[3] - nodes[5]
        assertThat(net.until(300_000) { stay.all { v -> stateOf(v, g.id, nodes[3]) == MemberState.LEFT && stateOf(v, g.id, nodes[5]) == MemberState.LEFT } }).isTrue()
        Scenario.profile(newcomer, "Nova")
        assertThat(Scenario.join(net, nodes[1], newcomer, g.id)).isTrue()
        newcomer.repo.setControlSyncWanted(true)
        assertThat(net.until(600_000) { (stay + newcomer).all { v -> stateOf(v, g.id, newcomer) == MemberState.ACTIVE } }).isTrue()
        assertThat(net.until(300_000) { controlGen(newcomer, g.id) == controlGen(nodes[0], g.id) }).isTrue()
        assertThat(net.errors).isEmpty()
    }

    /** The cap still holds: the fold admits at most 8 active members, whatever order the endorsements arrive in. */
    @Test fun theFoldCapsActiveMembersNotEveryoneWhoWasEverIn() {
        val crypto = List(12) { JdkGroupCrypto(4_000L + it) }
        val ids = crypto.map { it.identity() }
        val org = ids[0]
        val gScope = "00".repeat(16)
        val seed = listOf(Member(org.memberId, org.signPub, org.agreePub, "O", 0, Role.ORGANIZER, MemberState.ACTIVE))
        val events = ArrayList<GroupEvent>()
        var hlc = 1_000L
        fun endorse(i: Int) { events += GroupEvent.Endorsed(org.memberId, events.size + 1L, hlc++, ids[i].memberId, ids[i].signPub, ids[i].agreePub, "M$i", 0, Role.MEMBER) }
        for (i in 1..7) endorse(i)                                                    // 8 active
        events += GroupEvent.MemberLeft(ids[2].memberId, 1, hlc++)                     // two leave
        events += GroupEvent.MemberLeft(ids[4].memberId, 1, hlc++)
        for (i in 8..11) endorse(i)                                                     // four more are invited, two fit
        val r = java.util.Random(7)
        repeat(30) {
            val st = RosterFold.fold(seed, org.memberId, gScope, events.shuffled(r))
            val active = st.activeMembers().map { it.id }
            assertThat(active).hasSize(8)
            assertThat(active).containsAtLeast(ids[8].memberId, ids[9].memberId)
            assertThat(active).containsNoneOf(ids[10].memberId, ids[11].memberId, ids[2].memberId, ids[4].memberId)
        }
    }

    // ------------------------------------------------------------------------------------------------ stranded on an old key

    /** The hint index held only the two newest control keys: a member away for two departures (two rekeys) could never link again. */
    @Test fun aMemberAwayForTwoRekeysFindsTheGroupAgain() {
        val net = SimNetwork(3_002)
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C"); val d = net.node("D"); val m = net.node("M")
        val all = listOf(a, b, c, d, m)
        Scenario.linkAll(net, all)
        val g = Scenario.formGroup(net, a, listOf(b, c, d, m))
        for (n in all) n.repo.setControlSyncWanted(true)
        net.advance(60_000)
        net.partition(setOf(m), setOf(a, b, c, d))
        a.exec { a.repo.removeMember(g.id, b.id) }; net.advance(60_000)
        a.exec { a.repo.removeMember(g.id, c.id) }; net.advance(60_000)
        assertThat(controlGen(a, g.id)).isEqualTo(2)
        assertThat(controlGen(m, g.id)).isEqualTo(0)
        net.healAll()
        assertThat(net.until(30 * 60_000L) { controlGen(m, g.id) == 2 }).isTrue()
        assertThat(net.until(5 * 60_000L) { stateOf(m, g.id, b) == MemberState.REVOKED && stateOf(m, g.id, c) == MemberState.REVOKED }).isTrue()
        assertThat(net.errors).isEmpty()
    }

    // ------------------------------------------------------------------------------------------------ key grants across restarts

    /** Builds the join/rekey race: J is endorsed by B while the organizer, cut off, rotates the key without a wrap for J. */
    private class Race(val net: SimNetwork, val a: SimNode, val b: SimNode, val x: SimNode, val j: SimNode, val g: GroupId)

    private fun race(seed: Long): Race {
        val net = SimNetwork(seed)
        val a = net.node("A"); val b = net.node("B"); val x = net.node("X"); val j = net.node("J")
        Scenario.linkAll(net, listOf(a, b, x, j))
        val g = Scenario.formGroup(net, a, listOf(b, x)).id
        for (n in listOf(a, b, x)) n.repo.setControlSyncWanted(true)
        net.advance(60_000)
        net.partition(setOf(a, x), setOf(b, j))
        Scenario.profile(j, "Jo")
        check(Scenario.join(net, b, j, g))
        j.repo.setControlSyncWanted(true)
        a.exec { a.repo.removeMember(g, x.id) } // gen 1, wrapped to B only: A has not heard of J
        net.advance(30_000)
        return Race(net, a, b, x, j, g)
    }

    /** Key grants were never re-read at start-up: every restart of the organizer (or the endorser) wrote the same grant again. */
    @Test fun aKeyGrantIsWrittenOnceNotAgainAfterEveryRestart() {
        val r = race(3_003)
        r.net.healAll(); r.net.cut(r.a, r.x); r.net.cut(r.b, r.x); r.net.cut(r.j, r.x)
        assertThat(r.net.until(20 * 60_000L) { controlGen(r.j, r.g) == 1 }).isTrue()
        fun grants() = listOf(r.a, r.b).sumOf { n -> n.store.allLive().count { it.type == EventType.KEY_GRANT && it.writer == n.id } }
        // both the endorser and the organizer may grant once each before they hear of the other's grant (group-orgs: the Welcome's
        // acknowledgement moved the timing); restarts must add nothing
        r.net.advance(120_000)
        val before = grants()
        assertThat(before).isAtLeast(1)
        repeat(3) {
            for (n in listOf(r.a, r.b)) { n.crash(0); n.restart(); n.repo.setControlSyncWanted(true) }
            r.net.advance(120_000)
        }
        assertThat(grants()).isEqualTo(before)
        assertThat(r.net.errors).isEmpty()
    }

    /** A grant applied before its KeyUpdate was kept only in memory: a restart in between left the member on the old key for good. */
    @Test fun aGrantThatArrivedBeforeItsKeyUpdateIsUsedAfterARestart() {
        val r = race(3_004)
        // A learns of J and grants it the new key; J is reached by nobody and gets the two events by hand, grant first
        r.net.cut(r.j, r.b)
        r.net.heal(r.a, r.b)
        assertThat(r.net.until(10 * 60_000L) { r.a.store.allLive().any { it.type == EventType.KEY_GRANT && it.writer == r.a.id } }).isTrue()
        r.net.partition(setOf(r.j), setOf(r.a, r.b), setOf(r.x))
        val grant = r.a.store.allLive().first { it.type == EventType.KEY_GRANT && it.writer == r.a.id }
        val update = r.a.store.allLive().first { it.type == EventType.KEY_UPDATE && it.writer == r.a.id }
        val revoke = r.a.store.allLive().first { it.type == EventType.REVOKE && it.writer == r.a.id }
        // group-orgs: a key update counts once its causal past is here (16.2): J gets the rest of what A held first, by hand too
        val rest = r.a.store.allLive().filter { it.scope == r.g.hex && it.bytes !== grant.bytes && it.bytes !== update.bytes && it.bytes !== revoke.bytes }.sortedBy { it.seq }
        for (env in rest) r.j.exec { r.j.engine.ingestForTest(env.bytes) }
        assertThat(r.j.exec { r.j.engine.ingestForTest(revoke.bytes) }).isEqualTo(GroupEngine.Ing.APPLIED)
        assertThat(r.j.exec { r.j.engine.ingestForTest(grant.bytes) }).isEqualTo(GroupEngine.Ing.APPLIED)
        r.j.crash(0); r.j.restart()
        assertThat(r.j.exec { r.j.engine.ingestForTest(update.bytes) }).isEqualTo(GroupEngine.Ing.APPLIED)
        assertThat(controlGen(r.j, r.g)).isEqualTo(1)
        assertThat(r.net.errors).isEmpty()
    }

    // ------------------------------------------------------------------------------------------------ forged summaries, acks, markers

    /** R7 bounded one forged summary, but each bump raised the reservation the bound is measured from: repeated ones ratcheted to 2^40. */
    @Test fun repeatedForgedSummariesCannotRatchetAMembersCounter() {
        val net = SimNetwork(3_005)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        a.repo.setControlSyncWanted(true); b.repo.setControlSyncWanted(true)
        net.advance(30_000)
        val bStream = StreamId(g.id.hex, b.id)
        repeat(40) {
            val reserved = b.exec { b.store.seqReserved(bStream) }
            val body = Bodies.summary(listOf(ScopeSummary(g.id.hex, 0, listOf(StreamSummary(b.id, RangeSet.of(1L..reserved + 999_999L), 0L)))))
            assertThat(a.exec { a.engine.lock.withLock { a.engine.links!!.sendForTest(g.id, b.id, FrameType.SUMMARY, body) } }).isTrue()
            net.advance(1_000)
        }
        Scenario.profile(b, "Jana B.")
        net.advance(5_000)
        val newest = b.store.allLive().filter { it.stream == bStream }.maxOf { it.seq }
        assertThat(newest).isLessThan(2_000_000L)
        assertThat(net.errors).isEmpty()
    }

    /** Summaries, acks and compaction markers naming members that do not exist must not grow a peer's memory without bound. */
    @Test fun forgedStreamsOfStrangersInSummariesAcksAndMarkersAreNotKept() {
        val net = SimNetwork(3_006)
        val a = net.node("A"); val x = net.node("X")
        Scenario.linkAll(net, listOf(a, x))
        val g = Scenario.formGroup(net, a, listOf(x))
        val o = Scenario.outing(net, a, g.id, listOf(x))
        net.advance(30_000)
        val rnd = java.util.Random(5)
        fun stranger() = MemberId.of(ByteArray(16).also { rnd.nextBytes(it) })
        repeat(300) {
            val s = Bodies.summary(listOf(ScopeSummary(o.id.hex, 0, List(40) { StreamSummary(stranger(), RangeSet.of(1L..5L), 0L) })))
            val ack = Bodies.ack(1_000_000L + it, List(40) { AckEntry(StreamId(o.id.hex, stranger()), 1, 3, false) })
            val mk = Bodies.compacted(StreamId(o.id.hex, stranger()), 1, 10)
            x.exec { x.engine.lock.withLock { val l = x.engine.links!!; l.sendForTest(g.id, a.id, FrameType.SUMMARY, s); l.sendForTest(g.id, a.id, FrameType.ACK, ack); l.sendForTest(g.id, a.id, FrameType.COMPACTED, mk) } }
            net.advance(200)
        }
        net.advance(5_000)
        val peerStreams = a.exec { a.engine.lock.withLock { a.engine.links!!.peerHaveStreamCount() } }
        assertThat(peerStreams).isLessThan(50)
        assertThat(a.exec { a.engine.lock.withLock { rtOf(a, g.id).knownEmpty.size } }).isLessThan(10)
        assertThat(net.errors).isEmpty()
    }

    // ------------------------------------------------------------------------------------------------ replay

    /**
     * A malicious member re-sends everything it holds (its own, others', compacted and purged envelopes) over and over: nothing changes
     * on the receiver, nothing is flagged as equivocation, and nothing is relayed on.
     */
    @Test fun aMemberReplayingOldEnvelopesChangesNothingAndTriggersNoRelay() {
        val net = SimNetwork(3_007)
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C"); val x = net.node("X"); val y = net.node("Y")
        val all = listOf(a, b, c, x, y)
        Scenario.linkAll(net, all)
        val g = Scenario.formGroup(net, a, listOf(b, c, x, y))
        val o = Scenario.outing(net, a, g.id, listOf(b, c, x, y))
        for ((i, n) in all.withIndex()) n.walk(Scenario.straight(net, 50.0 + i * 0.001, 14.0, 12), 10_000)
        b.feed.onFind(FindSnapshot("r2r2r2r2-0000-0000-0000-000000000001", net.wallNow(), 50.0, 14.0, 5f, "Torbernite", "", 900, 400, 2.0, 2))
        net.advance(200_000)
        // Y is removed (A purges its events beyond the cutoff), and B leaves the outing (summary), so some rows are compacted later
        net.partition(setOf(y), setOf(a, b, c, x))
        y.walk(Scenario.straight(net, 51.0, 15.0, 5), 10_000); net.advance(60_000)
        a.exec { a.repo.removeMember(g.id, y.id) }
        b.exec { b.repo.leaveOuting(o.id) }
        assertThat(net.settle(g.id, nodesToCheck = listOf(a, b, c, x))).isTrue()
        a.exec { a.repo.compact(o.id) }
        // X has every envelope of the group, including Y's purged tail (held before the removal reached it)
        val pool = x.store.allLive() + y.store.allLive()
        val viewBefore = c.view(g.id, o.id); val liveBefore = c.liveEvents()
        var relayed = 0
        net.inspect = { f -> if (f.isNotEmpty() && (f[0].toInt() and 0xFF) == FrameType.BATCH) relayed++ }
        val sentByX = net.framesSent.get()
        repeat(3) { round ->
            for (chunk in pool.chunked(40).withIndex()) {
                x.exec { x.engine.lock.withLock { x.engine.links!!.sendForTest(g.id, c.id, FrameType.BATCH, Bodies.batch(9_000_000L + round * 10_000 + chunk.index, chunk.value)) } }
                net.advance(300)
            }
        }
        net.advance(30_000)
        net.inspect = null
        // only the replayed batches themselves: C relays none of them (nothing was new)
        val replayed = 3 * pool.chunked(40).size
        assertThat(relayed).isAtMost(replayed + 4)
        assertThat(c.view(g.id, o.id)).isEqualTo(viewBefore)
        // nothing new is live (Y's tail, which C never had, is recorded as rejected: beyond the removal cutoff)
        assertThat(c.liveEvents()).isEqualTo(liveBefore)
        assertThat(c.exec { c.store.equivocations(g.id) }).isEmpty()
        assertThat(c.exec { c.engine.equivocators(g.id).first() }).isEmpty()
        // Y's events beyond its cutoff stay out
        val cutoffs = c.exec { c.engine.lock.withLock { rtOf(c, g.id).roster.cutoffs.getValue(y.id) } }
        for (env in c.store.allLive().filter { it.writer == y.id }) assertThat(env.seq).isAtMost(cutoffs[env.scope] ?: 0L)
        assertThat(net.framesSent.get()).isGreaterThan(sentByX)
        assertThat(net.errors).isEmpty()
    }

    // ------------------------------------------------------------------------------------------------ leave / rejoin churn

    /**
     * A member leaves (handing the leave to A only) and is invited back at once by C, which has not heard of the leave yet; the
     * leaver's clock runs two minutes ahead, so its leave carries a later hybrid time than C's endorsement. Five rounds of that,
     * alternating the inviter: in the end every phone must agree the member is back, and it must hold the current key.
     */
    @Test fun rapidLeaveAndRejoinChurnEndsWithEveryoneAgreeing() {
        val net = SimNetwork(3_008)
        val a = net.node("A"); val b = net.node("B", skewMs = 120_000); val c = net.node("C")
        Scenario.linkAll(net, listOf(a, b, c))
        val g = Scenario.formGroup(net, a, listOf(b, c))
        for (n in listOf(a, b, c)) n.repo.setControlSyncWanted(true)
        net.advance(60_000)
        repeat(5) { round ->
            val (holder, inviter) = if (round % 2 == 0) a to c else c to a
            net.healAll(); net.partition(setOf(b, holder), setOf(inviter))
            b.exec { b.repo.leaveGroup(g.id) }
            check(net.until(120_000) { b.repo.groups.value.single { it.group.id == g.id }.left }) {
                "leave not handed on in round $round: ${b.repo.groups.value.single().let { "leaving=${it.leaving} left=${it.left}" }} b=${b.engine.linkLog.takeLast(6)} holder=${holder.engine.linkLog.takeLast(6)} links=${b.repo.syncStatus.value.links.map { it.state }}"
            }
            net.healAll(); net.partition(setOf(b, inviter), setOf(holder))
            check(Scenario.join(net, inviter, b, g.id)) { "rejoin $round failed" }
            b.repo.setControlSyncWanted(true)
            net.advance(20_000)
        }
        net.healAll()
        val nodes = listOf(a, b, c)
        assertThat(net.until(20 * 60_000L) { nodes.all { v -> stateOf(v, g.id, b) == MemberState.ACTIVE } && !b.repo.groups.value.single().left }).isTrue()
        assertThat(net.until(10 * 60_000L) { controlGen(b, g.id) == controlGen(a, g.id) }).isTrue()
        // A rejoiner never gets the keys of the time it was away (like a late joiner), so the stores need not hold the same rows: what
        // must hold is that nothing is left to send either way and the network falls quiet (no re-offer loop).
        net.advance(5 * 60_000L)
        for (x in nodes) assertThat(x.exec { x.engine.lock.withLock { x.engine.links?.unsentLive() ?: emptyList() } }).isEmpty()
        var batches = 0
        net.inspect = { f -> if (f.isNotEmpty() && (f[0].toInt() and 0xFF) == FrameType.BATCH) batches++ }
        net.advance(10 * 60_000L)
        net.inspect = null
        assertThat(batches).isEqualTo(0)
        assertThat(net.errors).isEmpty()
    }

    /** App C1 (round 2): after a restart a group this phone had left was a working group again, and a new invitation was refused locally. */
    @Test fun aMemberWhoLeftIsStillOutAfterARestartAndCanRejoin() {
        val net = SimNetwork(3_014)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        a.repo.setControlSyncWanted(true); b.repo.setControlSyncWanted(true)
        net.advance(60_000)
        assertThat(b.repo.groups.value.single().active).isTrue()
        b.exec { b.repo.leaveGroup(g.id) }
        assertThat(net.until(120_000) { b.repo.groups.value.single().left }).isTrue()
        b.crash(0); b.restart(); b.repo.setControlSyncWanted(true)
        net.advance(5_000)
        val after = b.repo.groups.value.single()
        assertThat(after.left).isTrue()
        assertThat(after.active).isFalse()
        assertThat(Scenario.join(net, a, b, g.id)).isTrue()
        assertThat(net.until(120_000) { b.repo.groups.value.single().active && stateOf(a, g.id, b) == MemberState.ACTIVE }).isTrue()
        assertThat(net.errors).isEmpty()
    }

    /**
     * Two members already linked for one group: one invites the other into a second group. A transport keeps one connection per peer,
     * so the joiner's dial never came up and the join searched until it timed out (found through the app's GroupFlowsR2Test).
     */
    @Test fun aJoinIntoASecondGroupRunsOverTheLinkTheTwoAlreadyHave() {
        val net = SimNetwork(77)
        val a = net.node("a"); val b = net.node("b")
        Scenario.linkAll(net, listOf(a, b))
        for (n in listOf(a, b)) n.repo.setControlSyncWanted(true)
        val g1 = Scenario.formGroup(net, a, listOf(b), name = "First")
        net.advance(60_000)
        assertThat(b.repo.syncStatus.value.links.any { it.state == "LIVE" && it.peer == a.id }).isTrue()
        val g2 = a.exec { a.repo.createGroup("Second") }
        assertThat(Scenario.join(net, a, b, g2.id)).isTrue()
        assertThat(net.until(300_000) { stateOf(a, g2.id, b) == MemberState.ACTIVE && stateOf(a, g1.id, b) == MemberState.ACTIVE }).isTrue()
        // the shared connection is dropped once after the join and relinked, so the new group syncs over it too
        a.exec { a.repo.setProfile("Alex 2", Scenario.COLOURS[3]) }
        assertThat(net.until(300_000) { listOf(g1.id, g2.id).all { gid -> b.members(gid).first { it.id == a.id }.name == "Alex 2" } }).isTrue()
        assertThat(net.errors).isEmpty()
    }

    // ------------------------------------------------------------------------------------------------ link caps

    /**
     * Eight members (the group maximum, D9: twelve cannot exist) with Nearby's 4-link cap, in a full mesh, a star around one phone and
     * a chain: everybody's finds and tracks reach everybody, link rotation stays rare, and a ninth phone is refused.
     */
    @Test fun eightPhonesAtTheNearbyLinkCapConvergeInMeshStarAndChain() {
        for (topology in listOf("mesh", "star", "chain")) {
            val net = SimNetwork(3_009L + topology.hashCode()).apply { linkCaps = false }
            val nodes = List(8) { net.node("P$it") }
            Scenario.linkAll(net, nodes)
            val g = Scenario.formGroup(net, nodes[0], nodes.drop(1))
            val o = Scenario.outing(net, nodes[0], g.id, nodes.drop(1))
            net.linkCaps = true
            for (i in nodes.indices) for (j in i + 1 until nodes.size) {
                val keep = when (topology) { "mesh" -> true; "star" -> i == 0; else -> j == i + 1 }
                if (!keep) net.cut(nodes[i], nodes[j])
            }
            for ((i, n) in nodes.withIndex()) {
                n.walk(Scenario.straight(net, 50.0 + i * 0.001, 14.0, 40), 15_000)
                n.feed.onFind(FindSnapshot("cap0000$i-0000-0000-0000-00000000000$i", net.wallNow(), 50.0, 14.0, 5f, "F$i", "", 100, 20, null, 1))
            }
            net.advance(40 * 15_000L)
            val settled = net.settle(g.id, maxMs = 3_600_000)
            if (!settled) throw AssertionError("$topology did not settle\n" + nodes.joinToString("\n") { x ->
                "${x.name} id=${x.id.hex.take(4)} live=${x.store.allLive().size} links=${x.repo.syncStatus.value.links.map { it.state + ":" + it.peer?.hex?.take(4) }} mode=${x.transport.mode} log=${x.engine.linkLog.takeLast(5)}" })
            val views = nodes.map { it.view(g.id, o.id) }
            for (v in views) { assertThat(v.finds.map { it.name }.sorted()).isEqualTo((0..7).map { "F$it" }); assertThat(v.tracks).isEqualTo(views[0].tracks) }
            val rotations = nodes.sumOf { n -> n.engine.linkLog.count { it.contains("rotate") } }
            assertWithMessage("$topology rotations").that(rotations).isAtMost(12)
            assertThat(net.errors).isEmpty()
        }
    }

    @Test fun aNinthPhoneIsRefused() {
        val net = SimNetwork(3_010).apply { linkCaps = false }
        val nodes = List(8) { net.node("P$it") }
        val ninth = net.node("N9")
        Scenario.linkAll(net, nodes + ninth)
        val g = Scenario.formGroup(net, nodes[0], nodes.drop(1))
        for (n in nodes) n.repo.setControlSyncWanted(true)
        assertThat(net.until(600_000) { nodes.all { n -> n.members(g.id).count { it.state == MemberState.ACTIVE } == 8 } }).isTrue()
        Scenario.profile(ninth, "Nine")
        assertThat(Scenario.join(net, nodes[2], ninth, g.id)).isFalse()
        assertThat(nodes[0].members(g.id).count { it.state == MemberState.ACTIVE }).isEqualTo(8)
        assertThat(net.errors).isEmpty()
    }

    // ------------------------------------------------------------------------------------------------ compaction: crash safety, retention

    /** Two members walk an outing, leave it, and a day later every fix of it is compacted on both phones. */
    private fun compactedOuting(seed: Long): Triple<SimNetwork, List<SimNode>, Pair<GroupId, OutingId>> {
        val net = SimNetwork(seed)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        a.walk(Scenario.straight(net, 50.0, 14.0, 30), 15_000); b.walk(Scenario.straight(net, 50.01, 14.0, 30), 15_000)
        b.feed.onFind(FindSnapshot("cpcpcpcp-0000-0000-0000-000000000001", net.wallNow(), 50.0, 14.0, 5f, "Autunite", "", 900, 400, 2.0, 2))
        net.advance(600_000)
        for (n in listOf(a, b)) n.exec { n.repo.leaveOuting(o.id) }
        net.advance(60_000)
        for (n in listOf(a, b)) n.skewMs += 25 * 3_600_000L
        net.advance(65 * 60_000L)
        for (n in listOf(a, b)) check(n.store.allLive().none { it.scope == o.id.hex && it.type == EventType.FIX }) { "not compacted" }
        return Triple(net, listOf(a, b), g.id to o.id)
    }

    /**
     * Data review (round 2): a projection rebuild wiped the whole track and wrote the compacted points back only at the end, so a kill in
     * between lost the compacted part of every track for good (their payloads are gone). The rebuild is killed here mid-way.
     */
    @Test fun aCrashDuringAProjectionRebuildKeepsTheCompactedTrack() {
        val (net, nodes, ids) = compactedOuting(3_012)
        val (g, o) = ids
        val a = nodes[0]
        val before = a.view(g, o)
        assertThat(before.tracks.values.sumOf { it.size }).isAtLeast(50)
        a.store.failOn = { throw IllegalStateException("killed") }
        val r = runCatching { a.exec { a.engine.lock.withLock { a.engine.rebuildOutingProjections(rtOf(a, g), o) } } }
        assertThat(r.isFailure).isTrue()
        a.store.failOn = null
        a.crash(0); a.restart()
        assertThat(a.view(g, o)).isEqualTo(before)
        assertThat(net.errors).isEmpty()
    }

    /**
     * Retention (round 2, coordinator decision): a month after an ended outing was compacted its payload-less rows are deleted. The seqs
     * stay counted (across a restart too), the tracks, finds and summaries stay, and nothing is asked for or sent again.
     */
    @Test fun compactedRowsAreDeletedAMonthLaterWithoutAnythingBeingAskedForAgain() {
        val (net, nodes, ids) = compactedOuting(3_013)
        val (g, o) = ids
        val views = nodes.map { it.view(g, o) }
        val vvBefore = nodes.map { n -> n.exec { n.engine.lock.withLock { rtOf(n, g).vv.copy() } } }
        val rowsBefore = nodes.map { n -> n.exec { n.store.versionVector(g) }.streams.filter { it.scope == o.hex }.sumOf { n.exec { n.store.versionVector(g) }.ranges(it).count } }
        for (n in nodes) n.skewMs += 31 * 24 * 3_600_000L
        net.advance(65 * 60_000L)
        for ((i, n) in nodes.withIndex()) {
            val rows = n.exec { n.store.versionVector(g) }.let { vv -> vv.streams.filter { it.scope == o.hex }.sumOf { vv.ranges(it).count } }
            assertThat(rows).isLessThan(rowsBefore[i] - 50)
            assertThat(n.exec { n.engine.lock.withLock { rtOf(n, g).vv.copy() } }).isEqualTo(vvBefore[i])
            n.crash(0); n.restart(); n.repo.setControlSyncWanted(true)
            assertThat(n.exec { n.engine.lock.withLock { rtOf(n, g).vv.copy() } }).isEqualTo(vvBefore[i])
            assertThat(n.view(g, o)).isEqualTo(views[i])
        }
        // linked again: no envelope goes either way
        net.advance(5 * 60_000L)
        var batches = 0
        net.inspect = { f -> if (f.isNotEmpty() && (f[0].toInt() and 0xFF) == FrameType.BATCH) batches++ }
        net.advance(10 * 60_000L)
        net.inspect = null
        assertThat(batches).isEqualTo(0)
        assertThat(nodes[0].repo.syncStatus.value.members.all { it.complete }).isTrue()
        assertThat(net.errors).isEmpty()
    }

    // ------------------------------------------------------------------------------------------------ engine time

    /** A connection that never says hello timed out on the wall clock: with the clock set back it held a link slot for hours. */
    @Test fun aSilentConnectionTimesOutEvenWhenTheClockIsSetBack() {
        val net = SimNetwork(3_011)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        a.repo.setControlSyncWanted(true)
        net.advance(10_000)
        val silent = net.injectLinkUp(a, "silent")
        net.advance(1_000)
        assertThat(net.isUp(silent)).isTrue()
        a.skewMs -= 3_600_000L
        net.advance(60_000)
        assertThat(net.isUp(silent)).isFalse()
        assertThat(g.id).isNotNull()
        assertThat(net.errors).isEmpty()
    }
}
