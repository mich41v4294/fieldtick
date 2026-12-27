package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.sync.withLock
import org.junit.Test

/**
 * Part A of the group-orgs pass: fixes of the round-2 reports (e2e E2E-4, E2E-13, security #9, pairing items), each written as a
 * failing test first.
 */
class GroupOrgsPartATest {
    private fun pair(seed: Long, config: GroupConfig = GroupConfig()): Triple<SimNetwork, SimNode, SimNode> {
        val net = SimNetwork(seed)
        val a = net.node("A", config = config); val b = net.node("B", config = config)
        net.link(a, b)
        Scenario.profile(a, "Alex"); Scenario.profile(b, "Jana")
        return Triple(net, a, b)
    }

    private fun find(uuid: String, tMs: Long) = FindSnapshot(uuid, tMs, 50.0, 14.0, 5f, "Rock", "", 500, 100, 2.0, 2)

    // ---- E2E-13: finds from up to an hour before the outing counted as made during it ----

    @Test fun aFindFromHalfAnHourBeforeTheOutingIsNotSharedByARename() {
        val (net, a, b) = pair(901)
        val g = a.exec { a.repo.createGroup("G") }
        check(Scenario.join(net, a, b, g.id))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        net.advance(60_000)
        val old = "e2e13000-0000-0000-0000-000000000001"; val recent = "e2e13000-0000-0000-0000-000000000002"
        b.feed.onFindEdited(find(old, o.startMs - 30 * 60_000L))
        b.feed.onFindEdited(find(recent, o.startMs - 60_000L))
        net.advance(60_000)
        val shared = a.exec { a.store.finds(o.id) }.map { it.findUuid }
        assertThat(shared).contains(recent)
        assertThat(shared).doesNotContain(old)
        assertThat(net.errors).isEmpty()
    }

    @Test fun theOutingStartIsReadOnTheStartersClock() {
        // B's clock is 10 minutes behind A's (the starter): a find B makes a few minutes into the outing has a time that is before
        // the outing's start on A's clock, and still counts as made during the outing
        val net = SimNetwork(902)
        val a = net.node("A"); val b = net.node("B", skewMs = -10 * 60_000L)
        net.link(a, b)
        Scenario.profile(a, "Alex"); Scenario.profile(b, "Jana")
        val g = a.exec { a.repo.createGroup("G") }
        check(Scenario.join(net, a, b, g.id))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        net.advance(3 * 60_000L)
        val uuid = "e2e13000-0000-0000-0000-000000000003"
        b.feed.onFindEdited(find(uuid, net.wallNow(b.skewMs)))
        net.advance(60_000)
        assertThat(a.exec { a.store.finds(o.id) }.map { it.findUuid }).contains(uuid)
        assertThat(FindSharing.madeDuringOuting(o.startMs - 3 * 60_000L, o.startMs)).isFalse()
        assertThat(FindSharing.madeDuringOuting(o.startMs - 60_000L, o.startMs)).isTrue()
    }

    // ---- E2E-4: the invitation expires while a request waits for the tap ----

    @Test fun theJoinerLearnsAtOnceThatTheInvitationExpiredWhileItWaited() {
        val ttl = 120_000L
        val (net, a, b) = pair(903, GroupConfig(inviteTtlMs = ttl))
        val g = a.exec { a.repo.createGroup("G") }
        val inv = a.exec { a.repo.beginInvite(g.id) }
        net.advance(80_000) // the joiner shows up late
        val js = b.exec { b.repo.joinFromCode(inv.code) }
        assertThat(net.until(30_000) { js.state.value is JoinState.WaitingForApproval }).isTrue()
        // nobody taps: the invitation runs out on the inviter's phone
        assertThat(net.until(60_000) { inv.state.value is InviteState.Expired }).isTrue()
        net.advance(5_000)
        assertThat(js.state.value).isEqualTo(JoinState.Failed(JoinFailure.EXPIRED))
        assertThat(net.errors).isEmpty()
    }

    @Test fun aJoinerWhoseLinkWentHalfOpenStillLearnsThatTheInvitationExpired() {
        val ttl = 120_000L
        val (net, a, b) = pair(904, GroupConfig(inviteTtlMs = ttl))
        val g = a.exec { a.repo.createGroup("G") }
        val inv = a.exec { a.repo.beginInvite(g.id) }
        net.advance(60_000)
        val js = b.exec { b.repo.joinFromQr(inv.payload) }
        assertThat(net.until(30_000) { js.state.value is JoinState.WaitingForApproval }).isTrue()
        // the radio goes: whatever the inviter sends from now on is lost
        net.cut(a, b)
        net.advance(ttl)
        assertThat(js.state.value).isEqualTo(JoinState.Failed(JoinFailure.EXPIRED))
        assertThat(net.errors).isEmpty()
    }

    // ---- pairing timers on engine time ----

    @Test fun anInvitationExpiresOnEngineTimeWhenTheClockIsSetBack() {
        val ttl = 120_000L
        val (net, a, _) = pair(905, GroupConfig(inviteTtlMs = ttl))
        val g = a.exec { a.repo.createGroup("G") }
        val inv = a.exec { a.repo.beginInvite(g.id) }
        net.advance(10_000)
        a.skewMs -= 3_600_000L // the phone's clock is set an hour back
        net.advance(ttl + 10_000)
        assertThat(inv.state.value).isEqualTo(InviteState.Expired)
    }

    @Test fun aJoinDoesNotGiveUpWhenTheClockIsSetForward() {
        val (net, a, b) = pair(906)
        net.cut(a, b)
        val js = b.exec { b.repo.joinFromCode("ABCD-EFGH") }
        net.advance(5_000)
        b.skewMs += 3_600_000L // an hour forward
        net.advance(10_000)
        assertThat(js.state.value).isNotInstanceOf(JoinState.Failed::class.java)
    }

    // ---- pairing: the joiner's clock in the request ----

    @Test fun aMemberWhoseClockRunsFarAheadCanBeInvitedBackByAMemberWhoMissedItsLeave() {
        val net = SimNetwork(907)
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C")
        Scenario.linkAll(net, listOf(a, b, c))
        val g = Scenario.formGroup(net, a, listOf(b, c)).id
        for (n in listOf(a, b, c)) n.repo.setControlSyncWanted(true)
        check(net.settle(g))
        // B's clock runs 30 minutes ahead; it leaves while only C hears of it
        net.cut(a, b); net.cut(a, c)
        b.skewMs += 30 * 60_000L
        b.exec { b.repo.leaveGroup(g) }
        net.advance(120_000)
        b.exec { b.engine.deleteGroupData(g) }
        // A, who never heard of the leave, invites B back
        net.healAll(); net.cut(a, c); net.cut(b, c)
        // typed code: a QR's wall-clock expiry is judged on the joiner's clock, 30 minutes ahead here
        check(Scenario.join(net, a, b, g, viaCode = true))
        b.repo.setControlSyncWanted(true)
        net.healAll()
        check(net.settle(g, maxMs = 1_200_000))
        for (n in listOf(a, b, c)) assertThat(n.members(g).first { it.id == b.id }.state).isEqualTo(MemberState.ACTIVE)
        assertThat(net.errors).isEmpty()
    }

    // ---- pairing: the Welcome is acknowledged ----

    @Test fun aWelcomeLostOnAHalfOpenLinkLeavesNoGhostMember() {
        val net = SimNetwork(908)
        val a = net.node("A"); val j = net.node("J")
        Scenario.linkAll(net, listOf(a, j))
        Scenario.profile(a, "Alex"); Scenario.profile(j, "Jana")
        val g = a.exec { a.repo.createGroup("G") }
        val inv = a.exec { a.repo.beginInvite(g.id) }
        val js = j.exec { j.repo.joinFromQr(inv.payload) }
        assertThat(net.until(120_000) { inv.state.value is InviteState.Request }).isTrue()
        net.halfOpenMaxMs = 120_000 // the inviter does not notice for a while
        net.cut(a, j)
        inv.approve()
        net.advance(90_000)
        assertThat(a.members(g.id).none { it.id == j.id }).isTrue()
        assertThat(js.state.value).isNotInstanceOf(JoinState.Joined::class.java)
        // the seq the endorsement would have used is declared empty, never reused
        val mine = a.exec { a.store.allLive().filter { it.writer == a.id && it.scope == g.id.hex }.map { it.seq } }
        assertThat(mine).containsNoDuplicates()
        assertThat(net.errors).isEmpty()
    }

    @Test fun aLostAcknowledgementStillEndsWithTheJoinerAMemberEverywhere() {
        val net = SimNetwork(909)
        val a = net.node("A"); val b = net.node("B"); val j = net.node("J")
        Scenario.linkAll(net, listOf(a, b, j))
        val g = Scenario.formGroup(net, a, listOf(b)).id
        for (n in listOf(a, b)) n.repo.setControlSyncWanted(true)
        Scenario.profile(j, "Lou")
        val inv = a.exec { a.repo.beginInvite(g) }
        val js = j.exec { j.repo.joinFromQr(inv.payload) }
        assertThat(net.until(120_000) { inv.state.value is InviteState.Request }).isTrue()
        // the joiner's acknowledgement never reaches the inviter
        a.engine.dropJoinAcksForTest = true
        inv.approve()
        assertThat(net.until(60_000) { js.state.value is JoinState.Joined }).isTrue()
        j.repo.setControlSyncWanted(true)
        net.advance(120_000)
        a.engine.dropJoinAcksForTest = false
        check(net.settle(g, maxMs = 1_200_000))
        for (n in listOf(a, b, j)) assertThat(n.members(g).first { it.id == j.id }.state).isEqualTo(MemberState.ACTIVE)
        assertThat(net.errors).isEmpty()
    }

    // ---- security #9: a removed member sees who is in range ----

    @Test fun aRemovedMembersOldHintIsNotDialled() {
        val net = SimNetwork(910)
        val a = net.node("A"); val b = net.node("B"); val r = net.node("R")
        Scenario.linkAll(net, listOf(a, b, r))
        val g = Scenario.formGroup(net, a, listOf(b, r)).id
        for (n in listOf(a, b, r)) n.repo.setControlSyncWanted(true)
        check(net.settle(g))
        val oldKey = b.exec { b.store.loadKey(g, g.hex, b.store.keyGens(g, g.hex).max())!! }
        a.exec { a.repo.removeMember(g, r.id) }
        net.cut(a, r); net.cut(b, r)
        check(net.settle(g, nodesToCheck = listOf(a, b)))
        assertThat(b.exec { b.store.keyGens(g, g.hex) }.size).isAtLeast(2)
        // R (keeping the old key) advertises its old hint and member hint: B must not dial it and send it a sealed hello
        b.transport.dialled.clear()
        repeat(6) {
            val bucket = b.engine.kdf.bucket(net.wallNow(b.skewMs))
            b.transport.injectForTest(TransportEvent.PeerFound(PeerRef(TransportId.SIM, "R"), b.engine.kdf.hint(oldKey, bucket), b.engine.kdf.memberHint(oldKey, r.id, bucket)))
            net.advance(10_000)
        }
        assertThat(b.transport.dialled).doesNotContain("R")
        assertThat(net.errors).isEmpty()
    }

    @Test fun theRuleChecksOnlyHintsOfOlderGenerations() {
        // sanity: a stranded active member advertising an old hint is still dialled (round-2 protocol, members away for rekeys)
        val net = SimNetwork(911)
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C")
        Scenario.linkAll(net, listOf(a, b, c))
        val g = Scenario.formGroup(net, a, listOf(b, c)).id
        for (n in listOf(a, b, c)) n.repo.setControlSyncWanted(true)
        check(net.settle(g))
        net.cut(a, c); net.cut(b, c)
        val oldKey = b.exec { b.store.loadKey(g, g.hex, b.store.keyGens(g, g.hex).max())!! }
        a.exec { a.repo.rekey(g) }
        check(net.settle(g, nodesToCheck = listOf(a, b)))
        assertThat(b.exec { b.engine.lock.withLock { b.engine.rts.getValue(g).memberGen[c.id] ?: -1 } }).isLessThan(b.exec { b.store.keyGens(g, g.hex).max() })
        b.transport.dialled.clear()
        repeat(6) {
            val bucket = b.engine.kdf.bucket(net.wallNow(b.skewMs))
            b.transport.injectForTest(TransportEvent.PeerFound(PeerRef(TransportId.SIM, "C"), b.engine.kdf.hint(oldKey, bucket), b.engine.kdf.memberHint(oldKey, c.id, bucket)))
            net.advance(10_000)
        }
        assertThat(b.transport.dialled).contains("C")
    }
}
