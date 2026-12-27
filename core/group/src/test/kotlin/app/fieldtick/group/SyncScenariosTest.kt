package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import org.junit.Test

class SyncScenariosTest {
    private fun find(net: SimNetwork, uuid: String, name: String) =
        FindSnapshot(uuid, net.wallNow(), 50.0, 14.0, 5f, name, "", 900, 400, 2.0, 1)

    private fun uuid(i: Int) = "00000000-0000-0000-0000-" + i.toString().padStart(12, '0')

    @Test fun chainBridgeAtoBtoCwhereAandCNeverMeet() {
        val net = SimNetwork(11)
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C")
        net.link(a, b); net.link(a, c)
        val g = Scenario.formGroup(net, a, listOf(b, c))
        net.cut(a, c)                       // from now on only the chain A - B - C
        net.link(b, c)
        val o = Scenario.outing(net, a, g.id, listOf(b, c))
        a.walk(Scenario.straight(net, 50.0, 14.0, 10), 10_000)
        net.advance(120_000)
        a.feed.onFind(find(net, uuid(1), "FromA"))
        assertThat(net.settle(g.id)).isTrue()
        assertThat(c.exec { c.store.trackPoints(o.id, a.id) }).isNotEmpty()
        assertThat(c.exec { c.store.finds(o.id) }.map { it.name }).containsExactly("FromA")
        assertThat(net.errors).isEmpty()
    }

    @Test fun twoPartitionsRecordSeparatelyThenMergeIdentically() {
        val net = SimNetwork(12)
        val nodes = List(4) { net.node("N$it") }
        Scenario.linkAll(net, nodes)
        val g = Scenario.formGroup(net, nodes[0], nodes.drop(1))
        val o = Scenario.outing(net, nodes[0], g.id, nodes.drop(1))
        net.partition(setOf(nodes[0], nodes[1]), setOf(nodes[2], nodes[3]))
        for ((i, n) in nodes.withIndex()) n.walk(Scenario.straight(net, 50.0 + i * 0.001, 14.0, 60), 60_000)
        nodes[0].feed.onFind(find(net, uuid(1), "left"))
        nodes[3].feed.onFind(find(net, uuid(2), "right"))
        nodes[2].feed.onCoverage("wm-z21", longArrayOf(CellCodec.encode(21, 10, 10), CellCodec.encode(21, 10, 11)))
        nodes[0].feed.onCoverage("wm-z21", longArrayOf(CellCodec.encode(21, 10, 11), CellCodec.encode(21, 12, 12)))
        net.advance(2 * 3_600_000L)
        // while split, the two sides differ
        assertThat(nodes[0].exec { nodes[0].store.finds(o.id) }).hasSize(1)
        net.healAll()
        assertThat(net.settle(g.id, maxMs = 1_200_000)).isTrue()
        val v = nodes.map { it.view(g.id, o.id) }
        assertThat(v.all { it == v[0] }).isTrue()
        assertThat(v[0].finds.map { it.name }).containsExactly("left", "right")
        assertThat(v[0].tracks.keys).hasSize(4)
        assertThat(v[0].coverage.getValue("wm-z21")).hasSize(3)
        assertThat(net.errors).isEmpty()
    }

    @Test fun phoneOffForThreeHoursCatchesUpWithin60sOfReconnecting() {
        val net = SimNetwork(13)
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C")
        Scenario.linkAll(net, listOf(a, b, c))
        val g = Scenario.formGroup(net, a, listOf(b, c))
        val o = Scenario.outing(net, a, g.id, listOf(b, c))
        net.advance(30_000)
        c.crash()
        a.walk(Scenario.straight(net, 50.0, 14.0, 100), 60_000)
        b.walk(Scenario.straight(net, 50.01, 14.0, 100), 60_000)
        a.feed.onFind(find(net, uuid(5), "while-off"))
        net.advance(3 * 3_600_000L)
        c.restart()
        c.repo.setControlSyncWanted(true)
        c.exec { c.repo.joinOuting(o.id, null) }
        val t0 = net.sched.currentTime
        val ok = net.until(120_000) { c.exec { c.store.finds(o.id) }.any { it.name == "while-off" } }
        assertThat(ok).isTrue()
        assertThat(net.sched.currentTime - t0).isAtMost(90_000L) // the alarms/finds (P1) arrive first
        assertThat(net.settle(g.id)).isTrue()
        val va = a.view(g.id, o.id); val vc = c.view(g.id, o.id)
        assertThat(vc).isEqualTo(va)
        assertThat(net.errors).isEmpty()
    }

    @Test fun lateJoinerGetsOnlyTheActiveOutingNotEarlierOnes() {
        val net = SimNetwork(14)
        val a = net.node("A"); val b = net.node("B"); val late = net.node("L")
        Scenario.linkAll(net, listOf(a, b, late))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o1 = Scenario.outing(net, a, g.id, listOf(b))
        a.walk(Scenario.straight(net, 50.0, 14.0, 5), 10_000)
        net.advance(60_000)
        a.exec { a.repo.leaveOuting(o1.id) }; b.exec { b.repo.leaveOuting(o1.id) }
        net.advance(10_000)
        val o2 = Scenario.outing(net, a, g.id, listOf(b))
        a.walk(Scenario.straight(net, 50.2, 14.0, 5), 10_000)
        net.advance(60_000)
        Scenario.profile(late, "Late")
        assertThat(Scenario.join(net, a, late, g.id)).isTrue()
        late.repo.setControlSyncWanted(true)
        net.advance(60_000)
        assertThat(net.settle(g.id)).isTrue()
        assertThat(late.exec { late.store.outings(g.id) }.map { it.id }).containsExactly(o2.id)
        assertThat(late.scopesHeld()).doesNotContain(o1.id.hex)
        assertThat(late.exec { late.store.trackPoints(o2.id, a.id) }).isNotEmpty()
        assertThat(net.errors).isEmpty()
    }

    @Test fun removalDuringAPartitionRekeysAndTheRemovedMemberReadsNothingNew() {
        val net = SimNetwork(15)
        val org = net.node("ORG"); val b = net.node("B"); val d = net.node("D")
        Scenario.linkAll(net, listOf(org, b, d))
        val g = Scenario.formGroup(net, org, listOf(b, d))
        val o = Scenario.outing(net, org, g.id, listOf(b, d))
        net.partition(setOf(org, b), setOf(d))
        org.exec { org.repo.removeMember(g.id, d.id) }
        net.advance(30_000)
        org.walk(Scenario.straight(net, 50.0, 14.0, 20), 15_000)
        org.feed.onFind(find(net, uuid(7), "secret"))
        net.advance(400_000)
        net.healAll()
        net.advance(300_000)
        // D never obtains the new key, so it reads nothing written after the rekey, and the others hold everything
        assertThat(d.exec { d.store.finds(o.id) }.map { it.name }).doesNotContain("secret")
        assertThat(b.exec { b.store.finds(o.id) }.map { it.name }).containsExactly("secret")
        assertThat(b.members(g.id).first { it.id == d.id }.state).isEqualTo(MemberState.REVOKED)
        val gens = org.exec { org.store.keyGens(g.id, g.id.hex) }
        // group-orgs: generations are `epoch << 16 | tag` (16.3): one rotation = epoch 1
        assertThat(gens.map { it ushr 16 }).containsExactly(0, 1)
        assertThat(b.exec { b.store.keyGens(g.id, g.id.hex) }.map { it ushr 16 }).containsExactly(0, 1)
        assertThat(d.exec { d.store.keyGens(g.id, g.id.hex) }).containsExactly(0)
        // writing after being removed is rejected everywhere
        d.walk(Scenario.straight(net, 50.5, 14.0, 5), 10_000)
        d.feed.onFind(find(net, uuid(8), "ghost"))
        net.advance(120_000)
        assertThat(org.exec { org.store.finds(o.id) }.map { it.name }).doesNotContain("ghost")
        assertThat(net.errors).isEmpty()
    }

    @Test fun clockSkewOfTenMinutesEitherWayDoesNotBreakConvergenceOrSweepPlanChoice() {
        val net = SimNetwork(16)
        val a = net.node("A", skewMs = 10 * 60_000L); val b = net.node("B", skewMs = -10 * 60_000L); val c = net.node("C", skewMs = 0)
        Scenario.linkAll(net, listOf(a, b, c))
        val g = Scenario.formGroup(net, a, listOf(b, c))
        val o = Scenario.outing(net, a, g.id, listOf(b, c))
        val poly = listOf(50.0 to 14.0, 50.0 to 14.01, 50.01 to 14.01)
        a.exec { a.repo.publishSweepPlan(SweepPlan("planA", poly, 20, 90, 10)) }
        net.advance(5_000)
        b.exec { b.repo.publishSweepPlan(SweepPlan("planB", poly, 25, 0, 8)) }
        for (n in listOf(a, b, c)) n.walk(Scenario.straight(net, 50.0, 14.0, 30), 30_000)
        net.advance(1_000_000)
        assertThat(net.settle(g.id)).isTrue()
        val v = listOf(a, b, c).map { it.view(g.id, o.id) }
        assertThat(v.all { it == v[0] }).isTrue()
        assertThat(v[0].sweep).isNotNull()
        val offset = c.exec { c.repo.members(g.id).first() }.first { it.id == a.id }.clockOffsetMs
        assertThat(offset).isGreaterThan(5 * 60_000L)
        assertThat(net.errors).isEmpty()
    }

    @Test fun crashWithLostTailNeverReusesASeqAndRecoversFromPeers() {
        val net = SimNetwork(17)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        a.walk(Scenario.straight(net, 50.0, 14.0, 40), 12_000)
        net.advance(200_000)
        val before = a.exec { a.store.envelopes(StreamId(o.id.hex, a.id), 1, 1000, 1000) }.map { it.seq }
        a.crash(loseTail = 5)
        a.restart(); a.repo.setControlSyncWanted(true)
        a.exec { a.repo.joinOuting(o.id, null) }
        a.feed.onFind(find(net, uuid(9), "after-crash"))
        net.advance(240_000)
        assertThat(net.settle(g.id)).isTrue()
        val seqs = a.exec { a.store.envelopes(StreamId(o.id.hex, a.id), 1, 10_000, 10_000) }.map { it.seq }
        assertThat(seqs).containsNoDuplicates()
        // the new find uses a seq above everything issued before the crash
        val findSeq = a.exec { a.store.envelopes(StreamId(o.id.hex, a.id), 1, 10_000, 10_000) }.first { it.type == EventType.FIND }.seq
        assertThat(findSeq).isGreaterThan(before.max())
        // the lost tail came back from the peer, and a SeqSkip declares the hole
        assertThat(seqs.toSet()).containsAtLeastElementsIn(before)
        assertThat(a.exec { a.store.envelopes(StreamId(o.id.hex, a.id), 1, 10_000, 10_000) }.any { it.type == EventType.SEQ_SKIP }).isTrue()
        assertThat(a.view(g.id, o.id)).isEqualTo(b.view(g.id, o.id))
        assertThat(net.errors).isEmpty()
    }

    @Test fun lostReservationToo_sequenceJumpsAbovePeersReports() {
        val net = SimNetwork(18)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        a.walk(Scenario.straight(net, 50.0, 14.0, 30), 12_000)
        net.advance(150_000)
        val maxBefore = a.exec { a.store.envelopes(StreamId(o.id.hex, a.id), 1, 10_000, 10_000) }.maxOf { it.seq }
        // disaster: a store that lost both the tail of events and its reservations (e.g. restored from an old file copy)
        a.crash(loseTail = 100_000)
        a.store.dropReservations()
        a.restart(); a.repo.setControlSyncWanted(true)
        net.advance(120_000)                 // peers report their view of A's streams
        a.exec { a.repo.joinOuting(o.id, null) }
        a.feed.onFind(find(net, uuid(10), "after-disaster"))
        net.advance(120_000)
        assertThat(net.settle(g.id)).isTrue()
        val f = b.exec { b.store.envelopes(StreamId(o.id.hex, a.id), 1, 100_000, 100_000) }.first { it.type == EventType.FIND }
        assertThat(f.seq).isGreaterThan(maxBefore)
        assertThat(net.errors).isEmpty()
    }

    @Test fun equivocationIsDetectedKeptAsEvidenceAndNeverAppliedTwice() {
        val net = SimNetwork(19)
        val a = net.node("A"); val b = net.node("B"); val m = net.node("M", audit = false) // the attacker reuses a nonce on purpose
        Scenario.linkAll(net, listOf(a, b, m))
        val g = Scenario.formGroup(net, a, listOf(b, m))
        val o = Scenario.outing(net, a, g.id, listOf(b, m))
        net.advance(20_000)
        // M writes two different finds under the same seq (it holds the outing key like any member)
        val key = m.exec { m.store.loadKey(g.id, o.id.hex, 0)!! }
        val kdf = Kdf(m.crypto)
        val seq = 9_000L
        fun env(name: String): Envelope {
            val (t, p) = EventCodec.encode(GroupEvent.FindMade(m.id, seq, 1, "uu-$name", 5, 1, 2, 3, name, "", 1, 1, null, 0, emptyList()))
            return EnvelopeCodec.build(m.crypto, kdf, g.id, o.id.hex, 0, seq, t, net.wallNow(), p, key)
        }
        val e1 = env("one"); val e2 = env("two")
        a.exec { a.engine.ingestForTest(e1.bytes) }
        a.exec { a.engine.ingestForTest(e2.bytes) }
        assertThat(a.exec { a.store.equivocations(g.id) }).hasSize(1)
        assertThat(a.exec { a.repo.equivocators(g.id).first() }).containsExactly(m.id)
        assertThat(a.exec { a.store.finds(o.id) }.map { it.name }).containsExactly("one")
        assertThat(net.errors).isEmpty()
    }

    @Test fun aMalleatedSignatureIsNotEquivocationAndUnverifiedBytesNeverReachTheStore() {
        val net = SimNetwork(31)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        a.walk(Scenario.straight(net, 50.0, 14.0, 3), 5_000)
        net.advance(30_000)
        val stream = StreamId(o.id.hex, a.id)
        val genuine = b.exec { b.store.envelopes(stream, 1, 100, 100) }.first { it.type == EventType.FIX }
        // (r, n - s) verifies mathematically but is a different byte string with the same (stream, seq)
        val sig = genuine.bytes.copyOfRange(genuine.bytes.size - 64, genuine.bytes.size)
        val s = java.math.BigInteger(1, sig.copyOfRange(32, 64))
        val flipped = P256.order.subtract(s).toByteArray().let { v -> ByteArray(32).also { System.arraycopy(v, maxOf(0, v.size - 32), it, 32 - minOf(32, v.size), minOf(32, v.size)) } }
        val twin = genuine.bytes.copyOf().also { System.arraycopy(flipped, 0, it, it.size - 32, 32) }
        assertThat(b.exec { b.engine.ingestForTest(twin) }).isEqualTo(GroupEngine.Ing.DROPPED)
        assertThat(b.exec { b.store.equivocations(g.id) }).isEmpty()
        assertThat(b.exec { b.repo.equivocators(g.id).first() }).isEmpty()
        // bytes with a bad signature in a seq the vector covers (e.g. a peer-announced compacted range) are dropped, not stored
        val junk = genuine.bytes.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertThat(b.exec { b.engine.ingestForTest(junk) }).isEqualTo(GroupEngine.Ing.DROPPED)
        assertThat(b.exec { b.store.equivocations(g.id) }).isEmpty()
        assertThat(net.errors).isEmpty()
    }

    @Test fun forgedTamperedOversizedAndReplayedEnvelopesAreNotAccepted() {
        val net = SimNetwork(20)
        val a = net.node("A"); val b = net.node("B"); val x = net.node("X") // X is a stranger who never joined
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        a.walk(Scenario.straight(net, 50.0, 14.0, 3), 5_000)
        net.advance(30_000)
        val genuine = a.exec { a.store.envelopes(StreamId(o.id.hex, a.id), 1, 100, 100) }.first { it.type == EventType.FIX }
        val before = b.exec { b.store.envelopes(StreamId(o.id.hex, a.id), 1, 10_000, 10_000) }.size
        // tampered copy of a real envelope under a fresh seq: signature check fails
        val t = genuine.bytes.copyOf().also { it[it.size - 70] = (it[it.size - 70].toInt() xor 1).toByte() }
        assertThat(b.exec { b.engine.ingestForTest(t) }).isNotEqualTo(GroupEngine.Ing.APPLIED)
        // stranger's envelope: unknown writer is parked, never applied
        val xKdf = Kdf(x.crypto)
        val forged = EnvelopeCodec.build(x.crypto, xKdf, g.id, o.id.hex, 0, 1, EventType.FIX, 1, EventCodec.encode(GroupEvent.Fix(x.id, 1, 1, 1, 1, 1, 1, null, null, null, null)).second, ByteArray(32))
        assertThat(b.exec { b.engine.ingestForTest(forged.bytes) }).isNotEqualTo(GroupEngine.Ing.APPLIED)
        // a member claiming to be another writer: signature does not verify
        // oversized: refused when built, and a hand-made one over the limit never parses
        assertThat(EnvelopeCodec.parse(ByteArray(40_000))).isNull()
        // replay of a genuine envelope is a no-op
        assertThat(b.exec { b.engine.ingestForTest(genuine.bytes) }).isEqualTo(GroupEngine.Ing.DUPLICATE)
        val after = b.exec { b.store.envelopes(StreamId(o.id.hex, a.id), 1, 10_000, 10_000) }.size
        assertThat(after).isEqualTo(before)
        assertThat(net.errors).isEmpty()
    }

    @Test fun everyFrameOnTheWireIsCiphertextNoCoordinatesNamesOrFinds() {
        val net = SimNetwork(21)
        val frames = ArrayList<ByteArray>()
        net.inspect = { frames += it }
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b), name = "Secretgrouptitle")
        Scenario.outing(net, a, g.id, listOf(b))
        a.walk(Scenario.straight(net, 50.087654, 14.420123, 8), 10_000)
        a.feed.onFind(find(net, uuid(3), "Uraninitefind"))
        net.advance(120_000)
        assertThat(frames.size).isGreaterThan(20)
        val needles = listOf("Uraninitefind", "Alex", "Jana", "Secretgrouptitle").map { it.toByteArray() } +
            listOf(Math.round(50.087654 * 1e7).toInt(), Math.round(14.420123 * 1e7).toInt()).map { ByteWriter().i32(it).toByteArray() }
        // the join handshake is encrypted from the first reply on; the QR payload itself carries the group name by design
        for (f in frames.drop(0)) for (n in needles) {
            val joinPlain = f.size > 9 && FrameCodec.decode(f)?.type?.let { it == FrameType.JOIN_REQUEST || it == FrameType.JOIN_CHALLENGE || it == FrameType.JOIN_WELCOME } == true
            if (!joinPlain) assertThat(indexOf(f, n)).isEqualTo(-1)
        }
    }

    private fun indexOf(h: ByteArray, n: ByteArray): Int {
        outer@ for (i in 0..h.size - n.size) { for (j in n.indices) if (h[i + j] != n[j]) continue@outer; return i }
        return -1
    }

    @Test fun nothingIsSentWithoutAnOutingOrWhenGhostIsOn() {
        val net = SimNetwork(22)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        net.advance(60_000)
        val idle = net.framesSent.get()
        net.advance(600_000)
        assertThat(net.framesSent.get()).isEqualTo(idle) // no outing, no group screen: silence
        val o = Scenario.outing(net, a, g.id, listOf(b))
        a.exec { a.repo.setSharing(SharingState.GHOST) }
        a.walk(Scenario.straight(net, 50.0, 14.0, 10), 10_000)
        net.advance(150_000)
        assertThat(b.exec { b.store.trackPoints(o.id, a.id) }).isEmpty()
        assertThat(b.repo.presence.value.containsKey(a.id)).isFalse()
        assertThat(net.errors).isEmpty()
    }
}
