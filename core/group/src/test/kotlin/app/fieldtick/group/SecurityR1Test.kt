package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import org.junit.Test

/**
 * Adversarial tests of the security review (round 1): what a malicious member, a stranger in radio range or an unlucky race can do.
 * Every test here failed before its fix (or documents a verified property); see `reports/group-r1-security.md`.
 */
class SecurityR1Test {
    private fun uuid(i: Int) = "00000000-0000-0000-0000-" + i.toString().padStart(12, '0')

    private fun forge(n: SimNode, g: GroupId, scope: String, gen: Int, seq: Long, ev: GroupEvent, hlc: Long): ByteArray {
        val key = n.exec { n.store.loadKey(g, scope, gen) }
        val (t, p) = EventCodec.encode(ev)
        return EnvelopeCodec.build(n.crypto, Kdf(n.crypto), g, scope, gen, seq, t, hlc, p, key).bytes
    }

    /** Three nodes sorted by member id: the hijacker has the smallest id, so the old "smallest writer owns the uuid" rule chose it. */
    private fun byId(net: SimNetwork): List<SimNode> {
        val ns = listOf(net.node("N1"), net.node("N2"), net.node("N3"))
        return ns.sortedBy { it.id.hex }
    }

    @Test fun aMemberCannotTakeOverAnotherMembersFindByReusingItsUuid() {
        val net = SimNetwork(501)
        val (hijacker, observer, victim) = byId(net)
        Scenario.linkAll(net, listOf(hijacker, observer, victim))
        val g = Scenario.formGroup(net, victim, listOf(observer, hijacker))
        val o = Scenario.outing(net, victim, g.id, listOf(observer, hijacker))
        victim.feed.onFind(FindSnapshot(uuid(1), net.wallNow(), 50.0, 14.0, 5f, "group only", "", 900, 400, 2.0, 1, publishable = false))
        assertThat(net.settle(g.id)).isTrue()
        val before = observer.exec { observer.store.finds(o.id) }.single { it.findUuid == uuid(1) }
        assertThat(before.member).isEqualTo(victim.id)
        assertThat(before.publishable).isFalse()

        // The hijacker (a member: it holds the outing key) writes its own Find under the victim's uuid, marked publishable, elsewhere.
        val fake = GroupEvent.FindMade(hijacker.id, 900_000, 1, uuid(1), net.wallNow(), 1, 2, 3, "mine now", "", 1, 1, null, 0, emptyList(), publishable = true)
        val env = forge(hijacker, g.id, o.id.hex, 0, 900_000, fake, net.wallNow())
        assertThat(observer.exec { observer.engine.ingestForTest(env) }).isEqualTo(GroupEngine.Ing.APPLIED)

        val after = observer.exec { observer.store.finds(o.id) }.filter { it.findUuid == uuid(1) }
        // never shown as the hijacker's, never publishable (a copy kept of the victim's find must not become public)
        assertThat(after.none { !it.deleted && it.member == hijacker.id }).isTrue()
        assertThat(after.none { it.publishable }).isTrue()
        // an edit of the victim's find by someone else is ignored as before
        val edit = GroupEvent.FindEdited(hijacker.id, 900_001, 2, uuid(2), "x", null, null, publishable = true)
        victim.feed.onFind(FindSnapshot(uuid(2), net.wallNow(), 50.0, 14.0, 5f, "second", "", 900, 400, 2.0, 1, publishable = false))
        assertThat(net.settle(g.id)).isTrue()
        observer.exec { observer.engine.ingestForTest(forge(hijacker, g.id, o.id.hex, 0, 900_001, edit, net.wallNow())) }
        val second = observer.exec { observer.store.finds(o.id) }.single { it.findUuid == uuid(2) }
        assertThat(second.name).isEqualTo("second")
        assertThat(second.publishable).isFalse()
        assertThat(net.errors).isEmpty()
    }

    @Test fun approvingAfterTheJoinLinkDroppedWritesNoEndorsementAndSendsNoKeys() {
        // the LinkDown is already queued when the user taps: a half-open link (see SimNetwork.halfOpen) is a different case, in which
        // nothing tells the inviter that the joiner is gone (group-r2-protocol, cross-area: the Welcome is not acknowledged)
        val net = SimNetwork(502).apply { halfOpen = false }
        val a = net.node("A"); val j = net.node("J")
        Scenario.linkAll(net, listOf(a, j))
        Scenario.profile(a, "Alex"); Scenario.profile(j, "Jana")
        val g = a.exec { a.repo.createGroup("G") }
        val inv = a.exec { a.repo.beginInvite(g.id) }
        val js = j.exec { j.repo.joinFromQr(inv.payload) }
        assertThat(net.until(120_000) { inv.state.value is InviteState.Request }).isTrue()
        // the link drops (its LinkDown is queued) and the user taps "Add" in the same moment
        net.cut(a, j)
        inv.approve()
        net.advance(5_000)
        assertThat(a.members(g.id).none { it.id == j.id }).isTrue()
        assertThat(js.state.value).isNotInstanceOf(JoinState.Joined::class.java)
        assertThat(net.errors).isEmpty()
    }

    @Test fun aRemovedMemberWrappedIntoANewOutingByAnUnawareMemberIsRekeyedOut() {
        val net = SimNetwork(503)
        val a = net.node("A"); val c = net.node("C"); val x = net.node("X")
        Scenario.linkAll(net, listOf(a, c, x))
        val g = Scenario.formGroup(net, a, listOf(c, x))
        for (n in listOf(a, c, x)) n.repo.setControlSyncWanted(true)
        assertThat(net.settle(g.id)).isTrue()
        // the organizer is away from the other two and removes X; C has not heard of it
        net.cut(a, c); net.cut(a, x)
        a.exec { a.repo.removeMember(g.id, x.id) }
        val o = c.exec { c.repo.startOuting(g.id, "Walk") }
        assertThat(net.until(120_000) { x.exec { x.store.loadKey(g.id, o.id.hex, 0) } != null }).isTrue() // X got the key from C
        // the organizer meets C again (never X)
        net.heal(a, c)
        assertThat(net.until(300_000) { (c.exec { c.store.keyGens(g.id, o.id.hex) }.maxOrNull() ?: 0) >= 1 }).isTrue()
        val gen = c.exec { c.store.keyGens(g.id, o.id.hex) }.max()
        assertThat(a.exec { a.store.keyGens(g.id, o.id.hex) }).contains(gen)
        assertThat(x.exec { x.store.loadKey(g.id, o.id.hex, gen) }).isNull()
        assertThat(net.errors).isEmpty()
    }

    @Test fun alarmFloodOfOneMemberIsCapped() {
        val net = SimNetwork(504)
        val a = net.node("A"); val x = net.node("X")
        Scenario.linkAll(net, listOf(a, x))
        val g = Scenario.formGroup(net, a, listOf(x))
        val o = Scenario.outing(net, a, g.id, listOf(x))
        net.cut(a, x)
        val results = HashMap<GroupEngine.Ing, Int>()
        for (i in 0 until Limits.MAX_ALARMS_PER_MEMBER + 20) {
            val seq = 900_000L + i
            val ev = GroupEvent.AlarmRaised(x.id, seq, 1, 3, net.wallNow(), null, null, 1_000_000, AlarmKind.DOSE)
            val r = a.exec { a.engine.ingestForTest(forge(x, g.id, o.id.hex, 0, seq, ev, net.wallNow())) }
            results.merge(r, 1, Int::plus)
        }
        assertThat(results[GroupEngine.Ing.APPLIED]).isEqualTo(Limits.MAX_ALARMS_PER_MEMBER)
        assertThat(results[GroupEngine.Ing.REJECTED]).isEqualTo(20)
        assertThat(net.errors).isEmpty()
    }

    /** Verified property: "delete group" keeps the seq reservations, so rejoining with the same identity reuses no AES-GCM nonce. */
    @Test fun deletingTheGroupAndRejoiningWithTheSameIdentityReusesNoNonce() {
        val net = SimNetwork(505)
        val a = net.node("A"); val b = net.node("B") // both audited: a repeated (key, nonce) anywhere fails the test
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        Scenario.outing(net, a, g.id, listOf(b))
        b.exec { b.repo.setProfile("Jana2", Scenario.COLOURS[1]) }
        assertThat(net.settle(g.id)).isTrue()
        b.exec { b.engine.deleteGroupData(g.id) }
        assertThat(Scenario.join(net, a, b, g.id)).isTrue()
        b.exec { b.repo.setProfile("Jana3", Scenario.COLOURS[2]) }
        assertThat(net.settle(g.id)).isTrue()
        assertThat(a.exec { a.engine.equivocators(g.id).first() }).isEmpty()
        assertThat(net.errors).isEmpty()
    }

    /** Fuzz-style: arbitrary join frames from a stranger never reach the approval prompt and never escape as an exception. */
    @Test fun randomJoinFramesNeverReachTheApprovalPrompt() {
        val inviterCrypto = JdkGroupCrypto(11)
        val secret = ByteArray(16) { (it * 7).toByte() }
        val code = InviteCode.fromSecret(Kdf(inviterCrypto), inviterCrypto, secret)
        val rnd = java.util.Random(12)
        var now = 0L
        val inv = JoinInviter(inviterCrypto, GroupId("0123456789abcdef0123456789abcdef"), secret, code, { now }, Long.MAX_VALUE) { n -> ByteArray(n).also(rnd::nextBytes) }
        val stranger = JdkGroupCrypto(13)
        repeat(1_500) { i ->
            val type = 20 + rnd.nextInt(10)
            val body = when (rnd.nextInt(4)) {
                0 -> ByteArray(rnd.nextInt(200)).also(rnd::nextBytes)
                // well-formed hellos with a wrong MAC or a random PAKE message
                1 -> ByteWriter().u8(0).raw(stranger.ephemeral().pub).raw(ByteArray(16).also(rnd::nextBytes)).raw(ByteArray(32).also(rnd::nextBytes)).toByteArray()
                2 -> ByteWriter().u8(1).raw(stranger.ephemeral().pub).raw(ByteArray(16).also(rnd::nextBytes)).raw(ByteArray(32).also(rnd::nextBytes)).toByteArray()
                else -> ByteArray(rnd.nextInt(400)).also(rnd::nextBytes)
            }
            val step = inv.onFrame(type, body)
            assertThat(step.request).isNull()
            if (i % 50 == 0) inv.reset()
            now++
        }
        assertThat(inv.consumed).isFalse()

        // and the joiner side: random answers never produce a welcome
        val joiner = JoinJoiner(JdkGroupCrypto(14), code, "Me", 1)
        joiner.start()
        repeat(1_500) {
            val st = joiner.onFrame(20 + rnd.nextInt(10), ByteArray(rnd.nextInt(300)).also(rnd::nextBytes))
            assertThat(st).isNotInstanceOf(JoinerStep.Welcomed::class.java)
        }
    }
}
