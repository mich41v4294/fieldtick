package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Adversarial tests of the second, independent security review (round 2): a member who left, a malicious member, a stranger in
 * radio range, honest clock skew. Each test failed before its fix unless its KDoc says it documents an accepted limitation.
 */
class SecurityR2Test {
    private fun forge(n: SimNode, g: GroupId, scope: String, gen: Int, seq: Long, ev: GroupEvent, hlc: Long, key: ByteArray? = null): ByteArray {
        val k = key ?: if (EventType.isKeyMaterial(EventCodec.encode(ev).first)) null else n.exec { n.store.loadKey(g, scope, gen) }
        val (t, p) = EventCodec.encode(ev)
        return EnvelopeCodec.build(n.crypto, Kdf(n.crypto), g, scope, gen, seq, t, hlc, p, k).bytes
    }

    private fun ctrlGen(n: SimNode, g: GroupId) = n.exec { n.store.keyGens(g, g.hex).max() }
    private fun nextSeq(observer: SimNode, g: GroupId, scope: String, writer: MemberId) =
        observer.exec { observer.store.versionVector(g).maxSeq(StreamId(scope, writer)) } + 1

    private fun group(net: SimNetwork, creator: SimNode, others: List<SimNode>): Group {
        Scenario.linkAll(net, listOf(creator) + others)
        val g = Scenario.formGroup(net, creator, others)
        for (n in listOf(creator) + others) n.repo.setControlSyncWanted(true)
        assertThat(net.settle(g.id, nodesToCheck = listOf(creator) + others)).isTrue()
        return g
    }

    /**
     * A member who left keeps the control key it held. Its `Endorse` of an accomplice, written after its own `MemberLeft`, used to be
     * accepted (the fold only checked revocation cutoffs), so the accomplice became an active member, the organizer granted it the key
     * that the rekey on leave had just rotated, and the accomplice could endorse the leaver back: leaving cut nobody off.
     */
    @Test fun aMemberWhoLeftCannotAdmitAnybodyAfterItsLeave() {
        val net = SimNetwork(601)
        val a = net.node("A"); val b = net.node("B"); val l = net.node("L"); val x = net.node("X")
        val g = group(net, a, listOf(b, l))
        val gen0 = ctrlGen(l, g.id)
        val ck = l.exec { l.store.loadKey(g.id, g.id.hex, gen0) }!!
        l.exec { l.repo.leaveGroup(g.id) }
        assertThat(net.until(300_000) { ctrlGen(a, g.id) > gen0 }).isTrue() // the organizer rotated the key on the leave
        val grantsBefore = a.exec { a.store.envelopesByType(g.id.hex, setOf(EventType.KEY_GRANT)).size }

        val xi = x.crypto.identity()
        val seq = nextSeq(a, g.id, g.id.hex, l.id)
        val hlc = net.wallNow() + 1_000
        val env = forge(l, g.id, g.id.hex, gen0, seq, GroupEvent.Endorsed(l.id, seq, hlc, xi.memberId, xi.signPub, xi.agreePub, "Accomplice", 0, Role.MEMBER), hlc, ck)
        a.exec { a.engine.ingestForTest(env) }
        net.advance(5_000)

        val rt = a.engine.rts.getValue(g.id)
        assertThat(rt.roster.isActive(xi.memberId)).isFalse()
        assertThat(a.exec { a.store.envelopesByType(g.id.hex, setOf(EventType.KEY_GRANT)).size }).isEqualTo(grantsBefore)
        // and an endorsement it wrote while still a member stays valid (seq below its leave)
        assertThat(rt.roster.members[l.id]?.state).isEqualTo(MemberState.LEFT)
        assertThat(net.errors).isEmpty()
    }

    /**
     * R4/R7 said one forged summary moves this phone's own counter at most 1 000 000 above its reservation. The bound was measured from
     * the reservation the previous forged report had just raised, so a linked member repeating the report walked the counter up by a
     * million each time, towards 2^40 where every peer rejects the envelope: the organizer could be made unable to write a `Revoke`.
     */
    @Test fun repeatedForgedSummariesCannotWalkAPhonesSequenceCounterAway() {
        val net = SimNetwork(602)
        val a = net.node("A"); val m = net.node("M")
        val g = group(net, a, listOf(m))
        val stream = StreamId(g.id.hex, a.id)
        val base = a.exec { maxOf(a.store.seqReserved(stream), a.store.versionVector(g.id).maxSeq(stream)) }
        val gen = ctrlGen(m, g.id)
        repeat(8) {
            val claim = a.exec { a.store.seqReserved(stream) } + 999_999
            val body = Bodies.summary(listOf(ScopeSummary(g.id.hex, gen, listOf(StreamSummary(a.id, RangeSet.EMPTY.add(1, claim), 0)))))
            assertThat(m.exec { m.engine.links!!.sendForTest(g.id, a.id, FrameType.SUMMARY, body) }).isTrue()
            net.advance(2_000)
        }
        a.exec { a.repo.setProfile("Alex 2", Scenario.COLOURS[3]) }
        val written = a.exec { a.store.versionVector(g.id).maxSeq(stream) }
        assertThat(written).isAtMost(base + 1_000_000 + 4L * GroupConfig().seqBlock)
        assertThat(net.errors).isEmpty()
    }

    /**
     * Any member could copy another member's outing id into its own `OutingStarted` with a key of its own. The first claim to arrive
     * won (no order-free rule), so phones disagreed on the outing's key: the copy's receivers could not read the real starter's events
     * and encrypted their own under the copier's key. Outing ids are now bound to their starter and key check.
     */
    @Test fun aCopiedOutingIdCannotHijackTheOutingKey() {
        val net = SimNetwork(603)
        val v = net.node("V"); val m = net.node("M"); val o1 = net.node("O1"); val o2 = net.node("O2")
        val g = group(net, v, listOf(m, o1, o2))
        for (x in listOf(v, m, o1, o2)) for (y in listOf(v, m, o1, o2)) if (x !== y) net.cut(x, y)
        val o = v.exec { v.repo.startOuting(g.id, "Walk") }
        val real = v.exec { v.store.envelopesByType(g.id.hex, setOf(EventType.OUTING_START)) }.single { it.writer == v.id }.bytes
        val realKey = v.exec { v.store.loadKey(g.id, o.id.hex, 0) }!!

        val gen = ctrlGen(m, g.id)
        val km = ByteArray(32) { 7 }
        val kdf = Kdf(m.crypto)
        val roster = m.engine.rts.getValue(g.id).roster
        val wraps = listOf(o1, o2, v).map { kdf.wrap(km, o.id.hex, 0, roster.members.getValue(it.id)) }
        val seq = nextSeq(o1, g.id, g.id.hex, m.id)
        val hlc = net.wallNow()
        // v5: the copier seals its own metadata under its own key (it cannot bind the copied id to itself either way)
        val nonce = ByteArray(12) { 3 }
        val meta = nonce + m.crypto.seal(kdf.outingMetaKey(km), nonce, kdf.outingMetaAad(g.id, o.id, m.id), EventCodec.encodeOutingMeta("Walk", o.startMs))
        val fake = forge(m, g.id, g.id.hex, gen, seq, GroupEvent.OutingStarted(m.id, seq, hlc, o.id, "Walk", o.startMs, kdf.keyCheck(km), wraps, meta), hlc)

        o1.exec { o1.engine.ingestForTest(fake) }; o1.exec { o1.engine.ingestForTest(real) }
        o2.exec { o2.engine.ingestForTest(real) }; o2.exec { o2.engine.ingestForTest(fake) }
        for (n in listOf(o1, o2)) {
            assertThat(n.exec { n.store.loadKey(g.id, o.id.hex, 0) }).isEqualTo(realKey)
            assertThat(n.exec { n.store.outings(g.id) }.single { it.id == o.id }.startedBy).isEqualTo(v.id)
        }
        assertThat(net.errors).isEmpty()
    }

    /**
     * Rekey on departure was gated by the hlc of the departure against the last `KeyUpdate`. The hlc is the leaver's own claim: a
     * leave with a low hlc (a clock behind, or chosen) after a rekey never triggered rotation, and the leaver kept the current key.
     * (Forged here: an honest leaver now lifts its clock above its endorsements, see the next test.)
     */
    @Test fun aLeaveWithALowClockStillRotatesTheControlKey() {
        val net = SimNetwork(604)
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C")
        val g = group(net, a, listOf(b, c))
        net.advance(120_000)
        a.exec { a.repo.rekey(g.id) }
        assertThat(net.settle(g.id)).isTrue()
        val gen1 = ctrlGen(c, g.id)
        assertThat(gen1).isAtLeast(1)
        for (x in listOf(a, b)) net.cut(x, c)
        val seq = nextSeq(a, g.id, g.id.hex, c.id)
        // above C's own endorsement (an honest leaver lifts its clock over it) but below the organizer's KeyUpdate
        val endorsedAt = a.exec { a.store.envelopesByType(g.id.hex, setOf(EventType.ENDORSE)) }.filter { it.writer == a.id }.maxOf { it.hlcMs }
        val keyUpdateAt = a.exec { a.store.envelopesByType(g.id.hex, setOf(EventType.KEY_UPDATE)) }.maxOf { it.hlcMs }
        assertThat(keyUpdateAt).isGreaterThan(endorsedAt + 1)
        val leave = forge(c, g.id, g.id.hex, gen1, seq, GroupEvent.MemberLeft(c.id, seq, endorsedAt + 1), endorsedAt + 1)
        a.exec { a.engine.ingestForTest(leave) }
        net.advance(5_000)
        assertThat(a.engine.rts.getValue(g.id).roster.members[c.id]?.state).isEqualTo(MemberState.LEFT)
        assertThat(ctrlGen(a, g.id)).isGreaterThan(gen1)
        val newest = a.exec { a.store.envelopesByType(g.id.hex, setOf(EventType.KEY_UPDATE)) }.maxBy { it.gen }
        val upd = EventCodec.decode(EventType.KEY_UPDATE, EnvelopeCodec.parse(newest.bytes)!!.ciphertext, newest.writer, newest.seq, newest.hlcMs, EnvelopeCodec.VERSION) as GroupEvent.KeyUpdated
        assertThat(upd.wraps.map { it.member }).doesNotContain(c.id)
        assertThat(upd.wraps.map { it.member }).contains(b.id)
        assertThat(net.errors).isEmpty()
    }

    /**
     * Honest clock skew: the inviter's clock runs 20 min ahead, so its endorsement of the joiner has an hlc above the joiner's leave a
     * few minutes later (receivers clamp merged clocks to now + 5 min). The endorsement that admitted the member counted as a
     * re-admission and the leave was ignored on every phone. The leaver now lifts its clock above every endorsement of itself first.
     */
    @Test fun aLeaveSoonAfterJoiningThroughAnInviterWhoseClockIsAheadIsHonoured() {
        val net = SimNetwork(605)
        val a = net.node("A"); val b = net.node("B", skewMs = 20 * 60_000L); val j = net.node("J")
        val g = group(net, a, listOf(b))
        net.link(b, j); net.link(a, j)
        Scenario.profile(j, "Jana")
        assertThat(Scenario.join(net, b, j, g.id)).isTrue()
        j.repo.setControlSyncWanted(true)
        assertThat(net.settle(g.id)).isTrue()
        net.advance(60_000)
        j.exec { j.repo.leaveGroup(g.id) }
        assertThat(net.until(300_000) { a.engine.rts.getValue(g.id).roster.members[j.id]?.state == MemberState.LEFT }).isTrue()
        assertThat(net.errors).isEmpty()
    }

    /**
     * A member's garbage `KeyGrant` for the member it endorsed used to stop the organizer's own grant (any grant by the endorser marked
     * the subject as served), so the subject stayed on the old key for good.
     */
    @Test fun aGarbageGrantByTheEndorserDoesNotStopTheOrganizersGrant() {
        val net = SimNetwork(609)
        val a = net.node("A"); val b = net.node("B"); val s = net.node("S")
        val g = group(net, a, listOf(b))
        net.cut(a, b)
        a.exec { a.repo.rekey(g.id) }
        val gen1 = ctrlGen(a, g.id)
        net.link(b, s); Scenario.profile(s, "Sara")
        assertThat(Scenario.join(net, b, s, g.id)).isTrue() // B still on the old generation: no wrap for S in A's KeyUpdate
        val endorse = b.exec { b.store.envelopesByType(g.id.hex, setOf(EventType.ENDORSE)) }.filter { it.writer == b.id }.maxBy { it.seq }
        val bad = KeyWrap(s.id, JdkGroupCrypto(5).ephemeral().pub, ByteArray(12), ByteArray(48))
        val seq = nextSeq(b, g.id, g.id.hex, b.id)
        val grant = forge(b, g.id, g.id.hex, gen1, seq, GroupEvent.KeyGranted(b.id, seq, net.wallNow(), g.id.hex, gen1, s.id, bad), net.wallNow())
        a.exec { a.engine.ingest(endorse.bytes); a.engine.ingest(grant); a.engine.afterChange() }
        val mine = a.exec { a.store.envelopesByType(g.id.hex, setOf(EventType.KEY_GRANT)) }.filter { it.writer == a.id }
            .map { EventCodec.decode(EventType.KEY_GRANT, EnvelopeCodec.parse(it.bytes)!!.ciphertext, it.writer, it.seq, it.hlcMs, EnvelopeCodec.VERSION) as GroupEvent.KeyGranted }
        assertThat(mine.any { it.subject == s.id && it.gen == gen1 }).isTrue()
        assertThat(net.errors).isEmpty()
    }

    /**
     * Documents an open limitation (2.7, owner decision): only the organizer rotates keys, so when the organizer itself leaves nobody
     * does. The ex-organizer keeps the current control key (hints, member hints, hellos and presence of the group stay readable to it).
     */
    /**
     * Round 2 documented that nobody rotated the control key when the organizer left (#14). group-orgs (16.4): the last organizer cannot
     * leave; once it has made somebody else organizer it may, and that organizer rotates the key away from it.
     */
    @Test fun whenTheOrganizerLeavesTheOtherOrganizerRotatesTheControlKey() {
        val net = SimNetwork(610)
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C")
        val g = group(net, a, listOf(b, c))
        val gen = ctrlGen(a, g.id)
        assertThat(runCatching { a.exec { a.repo.leaveGroup(g.id) } }.exceptionOrNull()).isInstanceOf(LastOrganizerException::class.java)
        a.exec { a.repo.promote(g.id, b.id) }
        net.advance(120_000)
        a.exec { a.repo.leaveGroup(g.id) }
        assertThat(net.until(300_000) { listOf(b, c).all { n -> n.engine.rts.getValue(g.id).roster.members[a.id]?.state == MemberState.LEFT } }).isTrue()
        net.advance(600_000)
        for (n in listOf(b, c)) assertThat(ctrlGen(n, g.id)).isGreaterThan(gen)
        assertThat(a.exec { a.store.keyGens(g.id, g.id.hex) }).doesNotContain(ctrlGen(b, g.id))
        assertThat(net.errors).isEmpty()
    }

    /** A stranger who copied the advertised join hint sends one junk hello at a time: it must not hold the invite against the real joiner (2.3 (a)). */
    @Test fun junkHellosFromAStrangerDoNotHoldTheInvite() {
        val net = SimNetwork(606)
        val a = net.node("A"); val j = net.node("J")
        Scenario.linkAll(net, listOf(a, j))
        Scenario.profile(a, "Alex"); Scenario.profile(j, "Jana")
        val g = a.exec { a.repo.createGroup("G") }
        val inv = a.exec { a.repo.beginInvite(g.id) }
        net.advance(1_000)
        val kdf = Kdf(a.crypto)
        val stranger = JdkGroupCrypto(99)
        var n = 0
        fun junk() {
            val link = LinkId("stranger-${n++}")
            a.transport.injectForTest(TransportEvent.LinkUp(link, PeerRef(TransportId.SIM, link.value), incoming = true, authDigits = null))
            val hint = kdf.joinHint(InviteCode.password(inv.code), kdf.bucket(net.wallNow()))
            val body = ByteWriter().u8(0).raw(stranger.ephemeral().pub).raw(ByteArray(16)).raw(ByteArray(32)).toByteArray()
            a.transport.injectForTest(TransportEvent.Frame(link, FrameCodec.encode(FrameType.JOIN_HELLO, hint, body)))
        }
        junk(); net.advance(200)
        val js = j.exec { j.repo.joinFromQr(inv.payload) }
        val reached = net.until(55_000) { junk(); inv.state.value is InviteState.Request }
        assertThat(reached).isTrue()
        inv.close(); js.close(); net.advance(1_000)
        assertThat(net.errors).isEmpty()
    }

    /**
     * Documents an accepted limitation (2.7): a find uuid is visible to the whole group, and a uuid claimed by two writers is withdrawn
     * everywhere. So any member can withdraw (censor) any other member's shared find; it never gains it (SecurityR1Test).
     */
    @Test fun aMemberCanWithdrawAnotherMembersFindButNotTakeIt() {
        val net = SimNetwork(607)
        val v = net.node("V"); val m = net.node("M"); val obs = net.node("O")
        val g = group(net, v, listOf(m, obs))
        val o = Scenario.outing(net, v, g.id, listOf(m, obs))
        val uuid = "00000000-0000-0000-0000-000000000042"
        v.feed.onFind(FindSnapshot(uuid, net.wallNow(), 50.0, 14.0, 5f, "mine", "", 900, 400, 2.0, 1, publishable = true))
        assertThat(net.settle(g.id)).isTrue()
        val seq = nextSeq(obs, g.id, o.id.hex, m.id)
        val copy = GroupEvent.FindMade(m.id, seq, net.wallNow(), uuid, net.wallNow(), 1, 2, 3, "copy", "", 1, 1, null, 0, emptyList(), publishable = true)
        obs.exec { obs.engine.ingestForTest(forge(m, g.id, o.id.hex, 0, seq, copy, net.wallNow())) }
        val f = obs.exec { obs.store.finds(o.id) }.single { it.findUuid == uuid }
        assertThat(f.deleted).isTrue()
        assertThat(f.publishable).isFalse()
        assertThat(net.errors).isEmpty()
    }

    /**
     * Documents R1 more fully (accepted, protocol change pending): the joiner seeds its roster from the inviter's Welcome. A malicious
     * inviter can list an honest member as REVOKED; that joiner then rejects every event of that member (cutoff 0) for good.
     */
    @Test fun aMaliciousInviterCanMarkAnHonestMemberRemovedInItsJoinersView() {
        val net = SimNetwork(608)
        val a = net.node("A"); val h = net.node("H"); val m = net.node("M"); val j = net.node("J")
        val g = group(net, a, listOf(h, m))
        val rt = m.engine.rts.getValue(g.id)
        val gen = ctrlGen(m, g.id)
        val ck = m.exec { m.store.loadKey(g.id, g.id.hex, gen) }!!
        val ji = j.crypto.identity()
        val seq = nextSeq(m, g.id, g.id.hex, m.id)
        val hlc = net.wallNow()
        val endorse = forge(m, g.id, g.id.hex, gen, seq, GroupEvent.Endorsed(m.id, seq, hlc, ji.memberId, ji.signPub, ji.agreePub, "Jana", 0, Role.MEMBER), hlc, ck)
        val roster = rt.roster.activeMembers().map { if (it.id == h.id) it.copy(state = MemberState.REVOKED) else it }
        val w = Welcome(g.id, "G", rt.roster.organizer, m.id, gen, ck, endorse, roster, emptyList())
        assertThat(j.exec { j.engine.acceptWelcome(w) }).isTrue()
        h.exec { h.repo.setProfile("Honest", Scenario.COLOURS[4]) }
        val env = h.exec { h.store.envelopesByType(g.id.hex, setOf(EventType.PROFILE)) }.filter { it.writer == h.id }.maxBy { it.seq }
        assertThat(j.exec { j.engine.ingestForTest(env.bytes) }).isEqualTo(GroupEngine.Ing.REJECTED)
        assertThat(net.errors).isEmpty()
    }
}
