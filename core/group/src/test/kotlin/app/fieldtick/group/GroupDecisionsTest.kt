package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * The owner's decisions on several organizers and history sharing (group-decisions, GROUP_MODE.md 16.2, 16.5 and 2.1):
 * the zero-organizer fallback, history from before the admission only by organizers (enforced by every phone, judged where the
 * endorsement was written), running outings always shared, and outing names and starts sealed under the outing's own key.
 */
class GroupDecisionsTest {
    private val day = 86_400_000L
    private val hour = 3_600_000L

    private class W(val net: SimNetwork, val a: SimNode, val b: SimNode, val g: GroupId, val old: Outing, val recent: Outing)

    /**
     * A (organizer) and B (member) with two ended outings: one three days ago, one that ended two hours before anyone is added (beyond
     * the slack a non-organizer's window may have, [GroupEngine.NON_ORGANIZER_HISTORY_SLACK_MS]).
     */
    private fun world(seed: Long, promoteB: Boolean = false): W {
        val net = SimNetwork(seed)
        val a = net.node("A"); val b = net.node("B")
        net.link(a, b)
        val g = Scenario.formGroup(net, a, listOf(b)).id
        for (n in listOf(a, b)) n.repo.setControlSyncWanted(true)
        if (promoteB) a.exec { a.repo.promote(g, b.id) }
        val old = a.exec { a.repo.startOuting(g, "Hřebeny tajné") }
        check(net.until(300_000) { b.exec { b.store.outings(g) }.any { it.id == old.id } })
        b.exec { b.repo.joinOuting(old.id, null) }
        net.advance(60_000)
        for (n in listOf(a, b)) n.exec { n.repo.leaveOuting(old.id) }
        net.advance(60_000)
        for (n in listOf(a, b)) n.skewMs += 3 * day
        net.advance(60_000)
        val recent = Scenario.outing(net, a, g, listOf(b))
        net.advance(60_000)
        for (n in listOf(a, b)) n.exec { n.repo.leaveOuting(recent.id) }
        for (n in listOf(a, b)) n.repo.setControlSyncWanted(true)
        check(net.settle(g))
        for (n in listOf(a, b)) n.skewMs += 2 * hour
        net.advance(60_000)
        return W(net, a, b, g, old, recent)
    }

    /** [inviter] adds a new phone linked to [links] only, sharing [history]. */
    private fun join(w: W, inviter: SimNode, history: HistoryShare, links: List<SimNode> = listOf(w.a, w.b), settle: List<SimNode>? = null): SimNode {
        val j = w.net.node("J${w.net.nodes.size}", skewMs = inviter.skewMs)
        for (l in links) w.net.link(j, l)
        Scenario.profile(j, "Jo")
        check(Scenario.join(w.net, inviter, j, w.g, history = history)) { "join failed" }
        j.repo.setControlSyncWanted(true)
        check(w.net.settle(w.g, maxMs = 1_200_000, nodesToCheck = settle ?: (links + j)))
        return j
    }

    private fun outings(n: SimNode, g: GroupId) = n.exec { n.store.outings(g) }.map { it.id }.toSet()
    private fun keyGens(n: SimNode, g: GroupId, o: Outing) = n.exec { n.store.keyGens(g, o.id.hex) }
    private fun organizers(n: SimNode, g: GroupId) = n.members(g).filter { it.role == Role.ORGANIZER && it.state == MemberState.ACTIVE }.map { it.id }.toSet()
    private fun endorsementOf(n: SimNode, g: GroupId, subject: SimNode): GroupEvent.Endorsed = n.exec {
        n.engine.rts.getValue(g).controlEvents.filterIsInstance<GroupEvent.Endorsed>().filter { it.subject == subject.id && it.writer != subject.id }.maxBy { it.hlcMs }
    }

    // ---- decision 2: only organizers share older history; decision 3: running outings always ----

    @Test fun aMemberWhoInvitesSharesOnlyFromNowOnButTheRunningOuting() {
        val w = world(2101)
        val running = Scenario.outing(w.net, w.a, w.g, listOf(w.b))
        // B is no organizer: "Everything" asked through the core counts as "from now on"
        val j = join(w, w.b, HistoryShare.All)
        assertThat(endorsementOf(w.a, w.g, j).historyFrom!!).isAtLeast(w.net.wallNow(w.b.skewMs) - 10 * 60_000)
        w.net.advance(300_000)
        assertThat(outings(j, w.g)).containsExactly(running.id)
        assertThat(keyGens(j, w.g, w.old)).isEmpty(); assertThat(keyGens(j, w.g, w.recent)).isEmpty()
        assertThat(w.net.errors).isEmpty()
    }

    /**
     * Enforced by the protocol, not only the UI: a member whose build writes a window anyway (here a test hook) gets nothing from before
     * the admission onto the new phone. The new phone refuses the member's history bundles (its endorsement's writer was no organizer
     * in its past, judged from its Welcome), and the organizer's automatic grants keep to "from now on" too.
     */
    @Test fun aWindowWrittenByANonOrganizerIsIgnoredByEveryPhone() {
        val w = world(2102)
        w.b.engine.memberSharesHistoryForTest = true
        val j = join(w, w.b, HistoryShare.All)
        assertThat(endorsementOf(w.a, w.g, j).historyFrom).isEqualTo(0L)
        // the member did write its bundle of both ended outings
        assertThat(w.b.store.allLive().count { it.type == EventType.HISTORY_GRANT && it.writer == w.b.id }).isAtLeast(1)
        w.net.advance(600_000)
        assertThat(outings(j, w.g)).isEmpty()
        assertThat(keyGens(j, w.g, w.old)).isEmpty(); assertThat(keyGens(j, w.g, w.recent)).isEmpty()
        // every phone judges that endorsement the same way: its writer was no organizer where it wrote it
        for (n in listOf(w.a, w.b, j)) assertWithMessage(n.name).that(n.exec { n.engine.rts.getValue(w.g).roster.historyAuthority[RosterFold.endorseId(endorsementOf(n, w.g, j))] }).isFalse()
        assertThat(w.net.errors).isEmpty()
    }

    /** Signs [ev] as [n] at a seq far above anything it writes in the test (no equivocation with its real log). */
    private fun forge(n: SimNode, g: GroupId, ahead: Long, ev: (Long, Long) -> GroupEvent): ByteArray {
        val seq = n.exec { n.store.versionVector(g).maxSeq(StreamId(g.hex, n.id)) } + ahead
        val hlc = n.net.wallNow(n.skewMs)
        val (t, p) = EventCodec.encode(ev(seq, hlc))
        return EnvelopeCodec.build(n.crypto, Kdf(n.crypto), g, g.hex, 0, seq, t, hlc, p, null).bytes
    }

    /**
     * A member's build that forges what the honest one never writes: a history bundle claiming the earlier outings never ended (end -1),
     * and a grant of an earlier outing's first key. The new phone (admitted by that member) registers neither: only an endorsement
     * written by an organizer opens history bundles, and only a writer that is or was an organizer can hand over an outing it was not given.
     */
    @Test fun forgedHistoryFromAMemberOpensNothing() {
        val w = world(2108)
        val j = join(w, w.b, HistoryShare.None)
        val kdf = Kdf(w.b.crypto)
        val jm = w.b.exec { w.b.engine.rts.getValue(w.g).roster.members.getValue(j.id) }
        val bundle = ByteWriter().varint(2)
        for (o in listOf(w.old, w.recent)) {
            val k0 = w.b.exec { w.b.store.loadKey(w.g, o.id.hex, 0) }!!
            bundle.raw(o.id.bytes()).str(o.name).svarint(o.startMs).svarint(-1L).raw(o.startedBy.bytes()).varint(1).u32(0).raw(k0)
        }
        val eph = w.b.crypto.ephemeral()
        val hk = kdf.historyKey(eph.agree(jm.agreePub), eph.pub, jm.agreePub, w.g, j.id)
        val nonce = ByteArray(12) { 6 }
        val sealed = w.b.crypto.seal(hk, nonce, w.g.bytes() + j.id.bytes(), bundle.toByteArray())
        assertThat(j.exec { j.engine.ingestForTest(forge(w.b, w.g, 1_000) { s, h -> GroupEvent.HistoryGranted(w.b.id, s, h, j.id, eph.pub, nonce, sealed) }) })
            .isEqualTo(GroupEngine.Ing.APPLIED)
        val oldKey = w.b.exec { w.b.store.loadKey(w.g, w.old.id.hex, 0) }!!
        val wrap = kdf.wrap(oldKey, w.old.id.hex, 0, jm)
        assertThat(j.exec { j.engine.ingestForTest(forge(w.b, w.g, 1_001) { s, h -> GroupEvent.KeyGranted(w.b.id, s, h, w.old.id.hex, 0, j.id, wrap) }) })
            .isEqualTo(GroupEngine.Ing.APPLIED)
        w.net.advance(120_000)
        assertThat(outings(j, w.g)).isEmpty()
        assertThat(keyGens(j, w.g, w.old)).isEmpty(); assertThat(keyGens(j, w.g, w.recent)).isEmpty()
        assertThat(w.net.errors).isEmpty()
    }

    /**
     * The inviter's role is judged at the endorsement's causal point (16.2): B, an organizer that has not yet heard that A demoted it,
     * shares the last day; that window stands on every phone after the parts meet (validity never flips). Once B knows of its demotion
     * its next invitation shares nothing from before.
     */
    @Test fun anOrganizersWindowCountsWhereItWasWrittenEvenWhenItIsDemotedMeanwhile() {
        val w = world(2103, promoteB = true)
        w.net.partition(setOf(w.a), setOf(w.b))
        w.a.exec { w.a.repo.demote(w.g, w.b.id) }
        val j = join(w, w.b, HistoryShare.Days(1), links = listOf(w.b))
        assertThat(outings(j, w.g)).containsExactly(w.recent.id)
        w.net.healAll(); w.net.link(j, w.a)
        check(w.net.settle(w.g, maxMs = 1_200_000))
        for (n in listOf(w.a, w.b, j)) assertWithMessage(n.name).that(organizers(n, w.g)).containsExactly(w.a.id)
        assertThat(outings(j, w.g)).containsExactly(w.recent.id)
        assertThat(w.a.exec { w.a.engine.rts.getValue(w.g).roster.historyAuthority[RosterFold.endorseId(endorsementOf(w.a, w.g, j))] }).isTrue()
        // now a member: "Everything" counts as from now on
        val k = join(w, w.b, HistoryShare.All, settle = listOf(w.a, w.b))
        w.net.advance(300_000)
        assertThat(outings(k, w.g)).isEmpty()
        assertThat(w.net.errors).isEmpty()
    }

    /**
     * Decision 3 in a split group: an outing runs apart from the member who adds somebody "from now on", and ends before the parts
     * meet. It ran at the admission, so the new phone still gets its first key (a grant from the organizer or the endorser, which
     * says when the outing ended) and reads it.
     */
    @Test fun anOutingRunningApartFromANonOrganizerInviterIsStillSharedWithTheNewMember() {
        val net = SimNetwork(2104)
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C")
        Scenario.linkAll(net, listOf(a, b, c))
        val g = Scenario.formGroup(net, a, listOf(b, c)).id
        for (n in listOf(a, b, c)) n.repo.setControlSyncWanted(true)
        check(net.settle(g))
        net.partition(setOf(a, b), setOf(c))
        val o = c.exec { c.repo.startOuting(g, "Apart") }
        c.feed.onFind(FindSnapshot("a9a90000-0000-0000-0000-000000000001", net.wallNow(), 50.0, 14.0, 5f, "Rock", "", 500, 100, 2.0, 2))
        net.advance(120_000)
        val j = net.node("J"); net.link(j, b)
        Scenario.profile(j, "Jo")
        check(Scenario.join(net, b, j, g, history = HistoryShare.None))
        j.repo.setControlSyncWanted(true)
        net.advance(120_000)
        c.exec { c.repo.leaveOuting(o.id) }
        net.advance(120_000)
        net.healAll(); net.link(j, a); net.link(j, c)
        check(net.settle(g, maxMs = 1_800_000))
        assertThat(outings(j, g)).contains(o.id)
        assertThat(j.exec { j.store.finds(o.id) }.map { it.findUuid }).containsExactly("a9a90000-0000-0000-0000-000000000001")
        assertThat(j.exec { j.store.outings(g) }.single { it.id == o.id }.name).isEqualTo("Apart")
        assertThat(net.errors).isEmpty()
    }

    /**
     * 2.4 rule 3 still works without an organizer in reach: C starts an outing before it hears that B (a member) added J, so its start
     * wraps nothing to J; B, J's endorser, grants J the first key. The outing started after J's window opened, so J takes the grant from a
     * member (only outings from before the window need an organizer's grant).
     */
    @Test fun anOutingStartedRightAfterTheJoinReachesTheNewMemberThroughItsEndorser() {
        val net = SimNetwork(2109)
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C")
        Scenario.linkAll(net, listOf(a, b, c))
        val g = Scenario.formGroup(net, a, listOf(b, c)).id
        for (n in listOf(a, b, c)) n.repo.setControlSyncWanted(true)
        check(net.settle(g))
        net.partition(setOf(a), setOf(b), setOf(c))
        val j = net.node("J"); net.link(j, b)
        Scenario.profile(j, "Jo")
        check(Scenario.join(net, b, j, g, history = HistoryShare.None))
        j.repo.setControlSyncWanted(true)
        net.advance(30_000)
        val o = c.exec { c.repo.startOuting(g, "Right after") }
        c.feed.onFind(FindSnapshot("a9a90000-0000-0000-0000-000000000002", net.wallNow(), 50.0, 14.0, 5f, "Rock", "", 500, 100, 2.0, 2))
        net.advance(30_000)
        net.heal(b, c); net.link(j, c)
        check(net.settle(g, maxMs = 1_200_000, nodesToCheck = listOf(b, c, j)))
        assertThat(outings(j, g)).contains(o.id)
        assertThat(j.exec { j.store.outings(g) }.single { it.id == o.id }.name).isEqualTo("Right after")
        assertThat(j.exec { j.store.finds(o.id) }.map { it.findUuid }).containsExactly("a9a90000-0000-0000-0000-000000000002")
        assertThat(net.errors).isEmpty()
    }

    // ---- decision 1: no organizer left ----

    /**
     * The last two organizers leave at the same moment while the group is split: once the parts meet, nobody is organizer by the role
     * events, and the member with the smallest id becomes the organizer on every phone (16.2). It rotates the control key away from both.
     */
    @Test fun whenTheLastOrganizersLeaveApartTheMemberWithTheSmallestIdBecomesOrganizer() {
        val net = SimNetwork(2105)
        val nodes = List(4) { net.node("N$it") }
        val (a, b, c, d) = nodes
        Scenario.linkAll(net, nodes)
        val g = Scenario.formGroup(net, a, listOf(b, c, d)).id
        for (n in nodes) n.repo.setControlSyncWanted(true)
        a.exec { a.repo.promote(g, b.id) }
        check(net.settle(g))
        val gen0 = c.exec { c.store.keyGens(g, g.hex).max() }
        net.partition(setOf(a, c), setOf(b, d))
        a.exec { a.repo.leaveGroup(g) }
        b.exec { b.repo.leaveGroup(g) }
        net.advance(15 * 60_000)
        net.healAll()
        check(net.settle(g, maxMs = 1_800_000, nodesToCheck = listOf(c, d)))
        val expected = listOf(c.id, d.id).minBy { it.hex }
        for (n in listOf(c, d)) {
            assertWithMessage(n.name).that(organizers(n, g)).containsExactly(expected)
            assertWithMessage(n.name).that(n.members(g).filter { it.id == a.id || it.id == b.id }.map { it.state }).containsExactly(MemberState.LEFT, MemberState.LEFT)
        }
        val gen = c.exec { c.store.keyGens(g, g.hex).max() }
        assertThat(gen).isGreaterThan(gen0)
        assertThat(d.exec { d.store.keyGens(g, g.hex).max() }).isEqualTo(gen)
        for (x in listOf(a, b)) assertWithMessage(x.name).that(x.exec { x.store.keyGens(g, g.hex) }).doesNotContain(gen)
        assertThat(net.errors).isEmpty()
    }

    /**
     * Only a generation in a scope the removal lists can be dead (GroupEngine.deadGen). A, the creator, promotes B and is then cut off;
     * B starts an outing with C and rotates its keys, C writes a find under the new generation, the outing ends. A, who never knew of
     * the outing, removes B: its removal lists no cutoff for the outing (an unlisted scope reads as cutoff 0). C keeps the outing's
     * generation and its own find; only B's own events there go, as the removal rules always had it.
     */
    @Test fun removingAnOrganizerKeepsTheGenerationsItCreatedInOutingsTheRemoverNeverHeld() {
        val net = SimNetwork(2110)
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C")
        Scenario.linkAll(net, listOf(a, b, c))
        val g = Scenario.formGroup(net, a, listOf(b, c)).id
        for (n in listOf(a, b, c)) n.repo.setControlSyncWanted(true)
        a.exec { a.repo.promote(g, b.id) }
        check(net.settle(g))
        net.partition(setOf(a), setOf(b, c))
        val o = b.exec { b.repo.startOuting(g, "Apart") }
        check(net.until(300_000) { c.exec { c.store.outings(g) }.any { it.id == o.id } })
        c.exec { c.repo.joinOuting(o.id, null) }
        b.exec { b.repo.rekey(g) }
        check(net.until(300_000) { c.exec { c.store.keyGens(g, o.id.hex) }.size >= 2 })
        val uuid = "a9a90000-0000-0000-0000-000000000003"
        c.feed.onFind(FindSnapshot(uuid, net.wallNow(), 50.0, 14.0, 5f, "Rock", "", 500, 100, 2.0, 2))
        net.advance(60_000)
        for (n in listOf(b, c)) n.exec { n.repo.leaveOuting(o.id) }
        net.advance(120_000)
        val gensBefore = c.exec { c.store.keyGens(g, o.id.hex) }
        assertThat(c.store.allLive().single { it.scope == o.id.hex && it.type == EventType.FIND }.gen).isGreaterThan(0)
        assertThat(a.exec { a.store.outings(g) }).isEmpty()
        a.exec { a.repo.removeMember(g, b.id) }
        net.healAll()
        check(net.until(600_000) { listOf(a, c).all { x -> x.members(g).single { it.id == b.id }.state == MemberState.REVOKED } })
        net.advance(300_000)
        assertThat(c.exec { c.store.keyGens(g, o.id.hex) }).isEqualTo(gensBefore)
        assertThat(c.exec { c.engine.rts.getValue(g).keys[o.id.hex]?.keys?.toList() }).containsAtLeastElementsIn(gensBefore)
        assertThat(c.store.allLive().count { it.scope == o.id.hex && it.type == EventType.FIND && it.writer == c.id }).isEqualTo(1)
        assertThat(c.exec { c.store.finds(o.id) }.single { it.findUuid == uuid }.deleted).isFalse()
        // and after a restart
        c.crash(); c.restart(); net.advance(30_000)
        assertThat(c.exec { c.engine.rts.getValue(g).keys[o.id.hex]?.keys?.toList() }).containsAtLeastElementsIn(gensBefore)
        assertThat(net.errors).isEmpty()
    }

    // ---- decision 4: outing metadata sealed under the outing's own key ----

    /**
     * A member added "from now on" holds the control key and receives every control event, the `OutingStart` of earlier outings
     * included, but reads neither their name nor their start: only that an outing exists, who started it and when (the signed
     * envelope header), and who was given its key.
     */
    @Test fun aNewMemberCannotReadTheNameOrStartOfEarlierOutings() {
        val w = world(2106)
        val j = join(w, w.a, HistoryShare.None)
        // both earlier outings' starts reached the new phone; the outing ids are readable, nothing else of them
        val starts = j.store.allLive().filter { it.type == EventType.OUTING_START && it.scope == w.g.hex }.map { EnvelopeCodec.parse(it.bytes)!! }
        assertThat(starts).hasSize(2)
        val h = starts.single { openWithControlKey(j, w.g, it)?.let { p -> (EventCodec.decode(it.type, p, it.writer, it.seq, it.hlcMs, it.version) as GroupEvent.OutingStarted).outingId } == w.old.id }
        assertThat(h.version).isEqualTo(EnvelopeCodec.VERSION)
        val payload = openWithControlKey(j, w.g, h)!!
        assertThat(String(payload, Charsets.UTF_8)).doesNotContain("tajné")
        val ev = EventCodec.decode(h.type, payload, h.writer, h.seq, h.hlcMs, h.version) as GroupEvent.OutingStarted
        assertThat(ev.name).isEmpty(); assertThat(ev.startMs).isEqualTo(0L); assertThat(ev.sealedMeta).isNotNull()
        assertThat(outings(j, w.g)).isEmpty()
        // members who hold the outing's key read it as before
        assertThat(w.b.exec { w.b.store.outings(w.g) }.single { it.id == w.old.id }.name).isEqualTo("Hřebeny tajné")
        assertThat(w.b.exec { w.b.store.outings(w.g) }.single { it.id == w.old.id }.startMs).isEqualTo(w.a.exec { w.a.store.outings(w.g) }.single { it.id == w.old.id }.startMs)
        assertThat(w.net.errors).isEmpty()
    }

    private fun openWithControlKey(n: SimNode, g: GroupId, h: EnvelopeHeader): ByteArray? {
        val key = n.exec { n.store.loadKey(g, g.hex, h.gen) } ?: return null
        return EnvelopeCodec.open(n.crypto, Kdf(n.crypto), h, key)
    }

    /** Stored logs of the previous version (an `OutingStart` with its name in the clear, the old id) still load and register. */
    @Test fun anOutingStartedInAnOlderV4LogStillLoads() {
        val net = SimNetwork(2107)
        val a = net.node("A", config = GroupConfig(writeVersion = 4)); val b = net.node("B")
        net.link(a, b)
        val g = Scenario.formGroup(net, a, listOf(b)).id
        for (n in listOf(a, b)) n.repo.setControlSyncWanted(true)
        val o = a.exec { a.repo.startOuting(g, "Stará") }
        check(net.until(300_000) { b.exec { b.store.outings(g) }.any { it.id == o.id } })
        assertThat(EnvelopeCodec.peekVersion(a.store.allLive().single { it.type == EventType.OUTING_START }.bytes)).isEqualTo(4)
        for (n in listOf(a, b)) { n.crash(); n.restart(); n.repo.setControlSyncWanted(true) }
        net.advance(60_000)
        for (n in listOf(a, b)) {
            assertWithMessage(n.name).that(n.exec { n.store.outings(g) }.single { it.id == o.id }.name).isEqualTo("Stará")
            assertWithMessage(n.name).that(n.exec { n.engine.rts.getValue(g).outings.keys }).contains(o.id)
        }
        assertThat(net.errors).isEmpty()
    }
}
