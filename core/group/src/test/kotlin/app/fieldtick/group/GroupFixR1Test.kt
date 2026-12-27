package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import org.junit.Test
import java.security.MessageDigest

/**
 * Round-1 fix pass, core half: one test per finding routed from the protocol, security, data and e2e reviews (each failed before its
 * fix). See GROUP_MODE.md, "Threat model and accepted limitations", for what is deliberately left.
 */
class GroupFixR1Test {
    private fun find(net: SimNetwork, uuid: String, name: String) =
        FindSnapshot(uuid, net.wallNow(), 50.0, 14.0, 5f, name, "note", 900, 400, 2.5, 2)

    private fun rtOf(n: SimNode, g: GroupId) = n.engine.rts.getValue(g)

    // ------------------------------------------------------------------------------------------------ C1 / X12: forged compaction marker

    /**
     * Security C1 (= data X12): a member announces another member's range as "compacted". A summary spans the writer's finds too, so the
     * receiver used to put the range into its vector, never accept the find again, and store-but-not-apply it if it came anyway.
     */
    @Test fun aForgedCompactionMarkerDoesNotHideAnotherMembersFind() {
        val net = SimNetwork(201)
        val a = net.node("A"); val b = net.node("B"); val x = net.node("X")
        Scenario.linkAll(net, listOf(a, b, x))
        val g = Scenario.formGroup(net, a, listOf(b, x))
        val o = Scenario.outing(net, a, g.id, listOf(b, x))
        net.advance(30_000)
        net.partition(setOf(a), setOf(b), setOf(x))
        a.walk(Scenario.straight(net, 50.0, 14.0, 5), 10_000); net.advance(60_000)
        a.feed.onFind(find(net, "c1c1c1c1-0000-0000-0000-000000000001", "Uraninite")); net.advance(5_000)
        a.walk(Scenario.straight(net, 50.001, 14.0, 5), 10_000); net.advance(60_000)
        a.exec { a.repo.leaveOuting(o.id) }
        val aStream = StreamId(o.id.hex, a.id)
        val summary = a.store.allLive().single { it.stream == aStream && it.type == EventType.TRACK_SUMMARY }
        val findEnv = a.store.allLive().single { it.stream == aStream && it.type == EventType.FIND }
        assertThat(b.exec { b.engine.ingestForTest(summary.bytes) }).isEqualTo(GroupEngine.Ing.APPLIED)
        val sum = b.exec { b.engine.lock.withLock { rtOf(b, g.id).summaries.getValue(aStream).single() } }
        assertThat(findEnv.seq).isIn(sum.fromSeq..sum.toSeq)
        // X holds nothing of A's: it only lies about it
        net.heal(b, x); net.advance(30_000)
        assertThat(x.exec { x.engine.lock.withLock { x.engine.links!!.sendForTest(g.id, b.id, FrameType.COMPACTED, Bodies.compacted(aStream, sum.fromSeq, sum.toSeq)) } }).isTrue()
        net.advance(5_000)
        assertThat(b.exec { b.engine.lock.withLock { rtOf(b, g.id).vv.has(aStream, findEnv.seq) } }).isFalse()
        // the find itself, arriving from anyone, is applied
        assertThat(b.exec { b.engine.ingestForTest(findEnv.bytes) }).isEqualTo(GroupEngine.Ing.APPLIED)
        assertThat(b.exec { b.store.finds(o.id) }.map { it.name }).containsExactly("Uraninite")
        assertThat(net.errors).isEmpty()
    }

    // ------------------------------------------------------------------------------------------------ X3: compaction and retention

    /** Data X3: compaction only ever ran for a dummy outing id, so `group_events` grew without bound. */
    @Test fun anEndedOutingIsCompactedADayLaterAndKeepsItsTracks() {
        val net = SimNetwork(202)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        a.walk(Scenario.straight(net, 50.0, 14.0, 30), 15_000)
        b.walk(Scenario.straight(net, 50.01, 14.0, 30), 15_000)
        b.feed.onFind(find(net, "c3c3c3c3-0000-0000-0000-000000000001", "Pitchblende"))
        net.advance(600_000)
        for (n in listOf(a, b)) n.exec { n.repo.leaveOuting(o.id) }
        net.advance(60_000)
        for (n in listOf(a, b)) assertThat(n.exec { n.store.outings(g.id) }.single { it.id == o.id }.state).isEqualTo(OutingState.ENDED)
        val tracksBefore = a.view(g.id, o.id).tracks
        fun liveFixes(n: SimNode) = n.store.allLive().count { it.scope == o.id.hex && it.type == EventType.FIX }
        assertThat(liveFixes(a)).isGreaterThan(40)
        net.advance(2 * 3_600_000L)
        assertThat(liveFixes(a)).isGreaterThan(40) // not before a day has passed
        for (n in listOf(a, b)) n.skewMs += 24 * 3_600_000L
        net.advance(65 * 60_000L)
        for (n in listOf(a, b)) {
            assertThat(liveFixes(n)).isEqualTo(0)
            assertThat(n.view(g.id, o.id).tracks).isEqualTo(tracksBefore)
            assertThat(n.exec { n.store.finds(o.id) }.map { it.name }).containsExactly("Pitchblende") // only fixes are compacted
            // the projections still equal a rebuild from what is left
            n.exec { n.engine.lock.withLock { n.engine.rebuildOutingProjections(rtOf(n, g.id), o.id) } }
            assertThat(n.view(g.id, o.id).tracks).isEqualTo(tracksBefore)
        }
        assertThat(net.errors).isEmpty()
    }

    /**
     * Compaction by a phone that is not the stream's writer, relayed to a late joiner reachable only through it: the joiner gets the
     * summary track, counts the compacted range as known-empty (sync complete) and is not sent the marker again and again.
     */
    @Test fun aLateJoinerReachedOnlyThroughANonAuthorCompactorIsCompleteAndNotFlooded() {
        val net = SimNetwork(203)
        val a = net.node("A"); val b = net.node("B"); val late = net.node("L")
        Scenario.linkAll(net, listOf(a, b, late))
        net.cut(late, a); net.cut(late, b)
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        a.walk(Scenario.straight(net, 50.0, 14.0, 40), 10_000)
        net.advance(500_000)
        a.exec { a.repo.leaveOuting(o.id) }
        net.advance(30_000)
        b.exec { b.repo.compact(o.id) } // B compacts A's stream: B is not its writer
        assertThat(b.store.allLive().count { it.stream == StreamId(o.id.hex, a.id) && it.type == EventType.FIX }).isEqualTo(0)
        net.partition(setOf(a), setOf(b, late))
        net.heal(late, b)
        Scenario.profile(late, "Late")
        assertThat(Scenario.join(net, b, late, g.id)).isTrue()
        late.repo.setControlSyncWanted(true); late.exec { late.repo.joinOuting(o.id, null) }
        assertThat(net.until(600_000) { late.exec { late.repo.outing(o.id).first().tracks[a.id]?.isNotEmpty() == true } }).isTrue()
        net.advance(180_000)
        assertThat(late.repo.syncStatus.value.members.single { it.member == b.id }.complete).isTrue()
        var markers = 0
        net.inspect = { f -> if (f.isNotEmpty() && (f[0].toInt() and 0xFF) == FrameType.COMPACTED) markers++ }
        net.advance(10 * 60_000L)
        net.inspect = null
        assertThat(markers).isEqualTo(0)
        assertThat(net.errors).isEmpty()
    }

    /** Signatures as a keyed hash: the 8 x 10 000 scale test is about compaction and storage, not ECDSA speed. */
    private class FastSig(private val inner: GroupCrypto) : GroupCrypto by inner {
        private fun mac(pub: ByteArray, data: ByteArray) = MessageDigest.getInstance("SHA-512").digest(pub + data)
        override fun sign(data: ByteArray): ByteArray = mac(inner.identity().signPub, data)
        override fun verify(pub: ByteArray, data: ByteArray, sig: ByteArray) = MessageDigest.isEqual(mac(pub, data), sig)
    }

    /** Eight members with 10 000 fixes each in one outing (design 4.6 bound is 50 000): everything is applied, then compacted. */
    @Test fun eightMembersWithTenThousandFixesEachAreCompactedAfterTheOutingEnds() {
        // eight phones in one room exceed Nearby's 4 links: this test is about storage, not about who links to whom
        val net = SimNetwork(204).apply { linkCaps = false }
        val nodes = List(8) { net.node("M$it", audit = false, wrapCrypto = { c -> FastSig(c) }) }
        Scenario.linkAll(net, nodes)
        val g = Scenario.formGroup(net, nodes[0], nodes.drop(1))
        val o = Scenario.outing(net, nodes[0], g.id, nodes.drop(1))
        net.advance(30_000)
        net.partition(*nodes.map { setOf(it) }.toTypedArray())
        net.advance(5_000)
        val perMember = 10_000
        for ((k, n) in nodes.withIndex()) n.exec {
            n.engine.lock.withLock {
                val rt = rtOf(n, g.id)
                for (i in 0 until perMember) n.engine.write(rt, o.id.hex) { s, h ->
                    GroupEvent.Fix(n.id, s, h, net.wallNow(n.skewMs) + i, 500_000_000 + k * 10_000 + i, 140_000_000 + i, 50, 120L, 3L, null, null)
                }
                n.engine.flushProjections()
            }
        }
        for (n in nodes) n.exec { n.repo.leaveOuting(o.id) }
        val hub = nodes[0]
        val t0 = System.nanoTime()
        hub.exec {
            hub.engine.lock.withLock {
                for (n in nodes.drop(1)) for (env in n.store.allLive().filter { it.scope == o.id.hex }.sortedBy { it.seq }) hub.engine.ingest(env.bytes)
                hub.engine.afterChange()
            }
        }
        val ingestMs = (System.nanoTime() - t0) / 1_000_000
        assertThat(hub.exec { hub.store.outings(g.id) }.single { it.id == o.id }.state).isEqualTo(OutingState.ENDED)
        val fixes = hub.store.allLive().count { it.scope == o.id.hex && it.type == EventType.FIX }
        assertThat(fixes).isEqualTo(8 * perMember)
        val tracks = hub.exec { nodes.associate { it.id to hub.store.trackPoints(o.id, it.id).size } }
        assertThat(tracks.values.toSet()).containsExactly(perMember)
        hub.skewMs += 25 * 3_600_000L
        val t1 = System.nanoTime()
        hub.exec { hub.engine.lock.withLock { hub.engine.compactEnded() } }
        val compactMs = (System.nanoTime() - t1) / 1_000_000
        assertThat(hub.store.allLive().count { it.scope == o.id.hex && it.type == EventType.FIX }).isEqualTo(0)
        // the vector (have) is unchanged: nothing is re-requested; the summaries, leaves and the projection stay
        val vv = hub.exec { hub.store.versionVector(g.id) }
        for (n in nodes) assertThat(vv.maxSeq(StreamId(o.id.hex, n.id))).isAtLeast(perMember.toLong())
        assertThat(hub.store.allLive().count { it.scope == o.id.hex && it.type == EventType.TRACK_SUMMARY }).isEqualTo(8)
        assertThat(hub.exec { nodes.associate { it.id to hub.store.trackPoints(o.id, it.id).size } }).isEqualTo(tracks)
        // a second run finds nothing to do
        val t2 = System.nanoTime()
        hub.exec { hub.engine.lock.withLock { hub.engine.compactEnded() } }
        val againMs = (System.nanoTime() - t2) / 1_000_000
        println("scale: ingest ${ingestMs} ms, compaction ${compactMs} ms, second run ${againMs} ms")
        assertThat(compactMs).isLessThan(30_000L)
        assertThat(againMs).isLessThan(1_000L)
        assertThat(net.errors).isEmpty()
    }

    // ------------------------------------------------------------------------------------------------ X4 / X5: projections

    /** Data X4: only running outings were rebuilt at start, so a crash between storing an ended outing's event and its projection stuck. */
    @Test fun anEndedOutingThatReceivedAnEditIsRebuiltAfterACrash() {
        val net = SimNetwork(205)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        val u = "c4c4c4c4-0000-0000-0000-000000000001"
        b.feed.onFind(find(net, u, "Torbernite"))
        net.advance(60_000)
        for (n in listOf(a, b)) n.exec { n.repo.leaveOuting(o.id) }
        net.advance(60_000)
        b.feed.onFindEdited(find(net, u, "Torbernite, big"))
        assertThat(net.until(120_000) { a.exec { a.store.finds(o.id) }.any { it.name == "Torbernite, big" } }).isTrue()
        a.crash(0); a.store.dropProjections(); a.restart()
        net.advance(10_000)
        assertThat(a.exec { a.store.finds(o.id) }.map { it.name }).containsExactly("Torbernite, big")
        assertThat(net.errors).isEmpty()
    }

    /** Data X5: the "kept" state of a friend's find was lost whenever the outing's projections were rebuilt. */
    @Test fun aKeptFriendsFindStaysKeptAcrossARebuild() {
        val net = SimNetwork(206)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        val u = "c5c5c5c5-0000-0000-0000-000000000001"
        b.feed.onFind(find(net, u, "Autunite"))
        assertThat(net.until(120_000) { a.exec { a.store.finds(o.id) }.isNotEmpty() }).isTrue()
        a.engine.findKeeper = GroupEngine.FindKeeper { _, _, _ -> 42L }
        assertThat(a.exec { a.repo.keepFind(GroupFindId(u)) }).isEqualTo(42L)
        a.exec { a.engine.lock.withLock { a.engine.rebuildOutingProjections(rtOf(a, g.id), o.id) } }
        assertThat(a.exec { a.store.finds(o.id) }.single().savedFindId).isEqualTo(42L)
        // and after a restart (the kept map is durable)
        a.crash(0); a.store.dropProjections(); a.restart(); net.advance(5_000)
        assertThat(a.exec { a.store.finds(o.id) }.single().savedFindId).isEqualTo(42L)
        assertThat(net.errors).isEmpty()
    }

    // ------------------------------------------------------------------------------------------------ X10: blobs

    @Test fun anOwnPhotoAddedAgainInAnotherGroupBelongsToThatOuting() {
        val net = SimNetwork(207)
        val a = net.node("A")
        Scenario.profile(a, "Alex")
        val g1 = a.exec { a.repo.createGroup("One") }; val o1 = a.exec { a.repo.startOuting(g1.id, "Walk 1") }
        val g2 = a.exec { a.repo.createGroup("Two") }; val o2 = a.exec { a.repo.startOuting(g2.id, "Walk 2") }
        val bytes = ByteArray(10_000) { (it * 31).toByte() }
        val p1 = a.exec { a.repo.addPhoto(o1.id, bytes, null) }
        val p2 = a.exec { a.repo.addPhoto(o2.id, bytes, null) }
        assertThat(p2.blobId).isEqualTo(p1.blobId)
        val info = a.exec { a.store.blobInfo(p2.blobId) }!!
        assertThat(info.group).isEqualTo(g2.id)
        assertThat(info.outing).isEqualTo(o2.id)
        assertThat(net.errors).isEmpty()
    }

    // ------------------------------------------------------------------------------------------------ R7, R2, C3: security decisions

    /** R7: one forged summary pushed a member's own counter to 2^40 (where synthetic summary points collide with real fixes). */
    @Test fun aForgedSummaryCannotPushAMembersCounterFar() {
        val net = SimNetwork(208)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        a.repo.setControlSyncWanted(true); b.repo.setControlSyncWanted(true)
        net.advance(30_000)
        val bStream = StreamId(g.id.hex, b.id)
        val body = Bodies.summary(listOf(ScopeSummary(g.id.hex, 0, listOf(StreamSummary(b.id, RangeSet.of(1L..(1L shl 40) - 1), 0L)))))
        assertThat(a.exec { a.engine.lock.withLock { a.engine.links!!.sendForTest(g.id, b.id, FrameType.SUMMARY, body) } }).isTrue()
        net.advance(5_000)
        Scenario.profile(b, "Jana B.")
        net.advance(5_000)
        val newest = b.store.allLive().filter { it.stream == bStream }.maxOf { it.seq }
        assertThat(newest).isLessThan(2_000_000L)
        assertThat(net.errors).isEmpty()
    }

    /** R2: anyone in radio range can burn the three typed-code tries; that must not also end the QR path of the same invite. */
    @Test fun voidingTheTypedCodeLeavesTheQrOfTheSameInviteWorking() {
        val net = SimNetwork(209)
        val a = net.node("A"); val b = net.node("B")
        net.link(a, b)
        Scenario.profile(a, "Alex"); Scenario.profile(b, "Jana")
        val g = a.exec { a.repo.createGroup("G") }
        val inv = a.exec { a.repo.beginInvite(g.id) }
        net.advance(2_000)
        val impl = inv as LinkManager.InviteImpl
        val eve = JdkGroupCrypto(77)
        repeat(3) { i ->
            a.exec {
                a.engine.lock.withLock {
                    val lm = a.engine.links!!
                    val c = lm.Conn(a.transport, LinkId("evil$i"), PeerRef(TransportId.SIM, "evil$i"), true, 0L)
                    val tag = impl.currentHint(a.engine.kdf.bucket(a.engine.now()))
                    val j = JoinJoiner(eve, "AAAAAAA$i", "Eve", 1)
                    impl.onFrame(c, Frame(FrameType.JOIN_HELLO, tag, j.start()[0].body))
                    val pake2 = FrameCodec.decode(c.outbox.tryReceive().getOrThrow())!!
                    val step = j.onFrame(pake2.type, pake2.body) as JoinerStep.Send
                    impl.onFrame(c, Frame(step.out[0].type, tag, step.out[0].body))
                }
            }
        }
        assertThat(inv.typedCodeVoided.value).isTrue()
        assertThat(inv.state.value).isEqualTo(InviteState.Waiting)
        val js = b.exec { b.repo.joinFromQr(inv.payload) }
        assertThat(net.until(120_000) { inv.state.value is InviteState.Request }).isTrue()
        inv.approve()
        assertThat(net.until(60_000) { js.state.value is JoinState.Joined }).isTrue()
        assertThat(net.errors).isEmpty()
    }

    /** C3: the types without a per-member cap (here `OutingLeave`) could be stored and relayed without limit. */
    @Test fun everyEventTypeIsCappedPerMember() {
        val net = SimNetwork(210)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        val n = Limits.MAX_OUTING_MARKS_PER_MEMBER + 20
        b.exec { b.engine.lock.withLock { val rt = rtOf(b, g.id); repeat(n) { b.engine.write(rt, o.id.hex) { s, h -> GroupEvent.OutingLeft(b.id, s, h, 1) } } } }
        net.advance(300_000)
        val atA = a.store.allLive().count { it.stream == StreamId(o.id.hex, b.id) && it.type == EventType.OUTING_LEAVE }
        assertThat(atA).isEqualTo(Limits.MAX_OUTING_MARKS_PER_MEMBER)
        // the rest is recorded as rejected, so it is not offered again
        assertThat(a.exec { a.store.versionVector(g.id) }.maxSeq(StreamId(o.id.hex, b.id))).isEqualTo(b.exec { b.store.versionVector(g.id) }.maxSeq(StreamId(o.id.hex, b.id)))
        assertThat(net.errors).isEmpty()
    }

    // ------------------------------------------------------------------------------------------------ battery

    /** A member who stayed home kept everyone's discovery duty-cycling all outing long: only participants count as missing. */
    @Test fun aMemberWhoIsNotOnTheOutingDoesNotKeepDiscoveryOn() {
        val net = SimNetwork(211)
        val a = net.node("A"); val b = net.node("B"); val home = net.node("H")
        Scenario.linkAll(net, listOf(a, b, home))
        val g = Scenario.formGroup(net, a, listOf(b, home))
        net.cut(a, home); net.cut(b, home)
        Scenario.outing(net, a, g.id, listOf(b))
        home.repo.setControlSyncWanted(false)
        a.walk(Scenario.straight(net, 50.0, 14.0, 10), 10_000); b.walk(Scenario.straight(net, 50.01, 14.0, 10), 10_000)
        net.advance(300_000)
        assertThat(a.transport.mode).isEqualTo(DutyMode.LOW_POWER_ADVERTISE)
        assertThat(b.transport.mode).isEqualTo(DutyMode.LOW_POWER_ADVERTISE)
        // a participant who drops out of range does switch discovery back on
        net.cut(a, b); net.advance(30_000)
        assertThat(a.transport.mode).isNotEqualTo(DutyMode.LOW_POWER_ADVERTISE)
        assertThat(net.errors).isEmpty()
    }

    /** With five or more participants and 4 links per phone nobody may sit in discovery duty all outing long (relayed = present). */
    @Test fun aFullMeshAndALargerGroupDoNotKeepDiscoveryDutyOn() {
        for (size in listOf(5, 7)) {
            val net = SimNetwork(213L + size).apply { linkCaps = false }
            val nodes = List(size) { net.node("P$it") }
            Scenario.linkAll(net, nodes)
            val g = Scenario.formGroup(net, nodes[0], nodes.drop(1))
            Scenario.outing(net, nodes[0], g.id, nodes.drop(1))
            // now the radios' limits: every phone relinks under the caps
            net.linkCaps = true
            net.partition(*nodes.map { setOf(it) }.toTypedArray()); net.advance(10_000); net.healAll()
            for ((i, n) in nodes.withIndex()) n.walk(Scenario.straight(net, 50.0 + i * 0.001, 14.0, 120), 10_000)
            net.advance(15 * 60_000L)
            val modes = nodes.map { it.transport.mode }
            assertThat(modes.filter { it == DutyMode.DISCOVER_DUTY || it == DutyMode.DISCOVER_BURST }).isEmpty()
            assertThat(net.errors).isEmpty()
        }
    }

    /** A member who stayed home and missed a rekey only gets the slow cycle (it may be stranded on the old key), not duty. */
    @Test fun aStayHomeMemberWhoMissedARekeyGetsOnlyTheSlowCycle() {
        val net = SimNetwork(220)
        val a = net.node("A"); val b = net.node("B"); val home = net.node("H"); val gone = net.node("G")
        Scenario.linkAll(net, listOf(a, b, home, gone))
        val g = Scenario.formGroup(net, a, listOf(b, home, gone))
        net.cut(a, home); net.cut(b, home); net.cut(gone, home)
        home.repo.setControlSyncWanted(false)
        a.exec { a.repo.removeMember(g.id, gone.id) } // rekey: H never gets the new key
        net.advance(60_000)
        Scenario.outing(net, a, g.id, listOf(b))
        a.walk(Scenario.straight(net, 50.0, 14.0, 30), 10_000); b.walk(Scenario.straight(net, 50.01, 14.0, 30), 10_000)
        net.advance(240_000)
        assertThat(a.transport.mode).isEqualTo(DutyMode.ALONE)
        assertThat(b.transport.mode).isEqualTo(DutyMode.ALONE)
        assertThat(net.errors).isEmpty()
    }

    // ------------------------------------------------------------------------------------------------ app-data requests

    /** The organizer's dissolve used to drop keys and links at once: with nobody linked at that moment, nobody ever learned of it. */
    @Test fun aDissolveIsHandedOnBeforeTheOrganizerDropsTheKeys() {
        val net = SimNetwork(221)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        a.repo.setControlSyncWanted(true); b.repo.setControlSyncWanted(true)
        net.advance(30_000)
        net.cut(a, b)
        net.advance(30_000)
        a.exec { a.repo.dissolve(g.id) }
        net.advance(5_000)
        assertThat(a.repo.groups.value.single().leaving).isTrue()
        assertThat(a.exec { a.store.keyGens(g.id, g.id.hex) }).isNotEmpty()
        net.heal(a, b)
        assertThat(net.until(240_000) { b.repo.groups.value.single().group.dissolved }).isTrue()
        assertThat(net.until(60_000) { a.repo.groups.value.single().left }).isTrue()
        assertThat(a.repo.groups.value.single().leaving).isFalse()
        assertThat(a.exec { a.store.keyGens(g.id, g.id.hex) }).isEmpty()
        assertThat(b.repo.groups.value.single().left).isTrue()
        assertThat(net.errors).isEmpty()
    }

    /** e2e #10: outside an outing the sync status listed nobody and "last synced" stood still between summaries. */
    @Test fun outsideAnOutingTheSyncStatusShowsLinkedMembersAndKeepsLastSyncedFresh() {
        val net = SimNetwork(222)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        a.repo.setControlSyncWanted(true); b.repo.setControlSyncWanted(true)
        net.advance(120_000)
        val st = a.repo.syncStatus.value
        assertThat(st.members.single { it.member == b.id }.linked).isTrue()
        val first = st.lastSyncMs!!
        net.advance(30_000)
        assertThat(a.repo.syncStatus.value.lastSyncMs!!).isGreaterThan(first)
        net.cut(a, b); net.advance(120_000)
        assertThat(a.repo.syncStatus.value.lastSyncMs).isNotNull() // still says when it last synced
        assertThat(net.errors).isEmpty()
        assertThat(g.id).isNotNull()
    }

    // ------------------------------------------------------------------------------------------------ pairing (item 8)

    /**
     * The Welcome listed active members only, and the joiner recorded the inviter as the outing's starter. A member who left after a
     * rekey (organizer away, so no second rekey) wrote under the current key: a late joiner could never verify those events (they stayed
     * parked), because its endorsement was written under a key generation the joiner never gets.
     */
    @Test fun aLateJoinerKnowsMembersWhoAlreadyLeftAndWhoStartedTheOuting() {
        val net = SimNetwork(212)
        val a = net.node("A"); val b = net.node("B"); val x = net.node("X"); val y = net.node("Y"); val late = net.node("L")
        Scenario.linkAll(net, listOf(a, b, x, y, late))
        for (n in listOf(a, b, x, y)) net.cut(late, n)
        val g = Scenario.formGroup(net, a, listOf(b, x, y))
        val o = Scenario.outing(net, a, g.id, listOf(b, x, y))
        a.exec { a.repo.removeMember(g.id, y.id) }
        net.advance(120_000)
        assertThat(b.exec { b.store.keyGens(g.id, o.id.hex) }.map { it ushr 16 }).contains(1)
        net.partition(setOf(a), setOf(b, x), setOf(y), setOf(late)) // the organizer is away: no rekey after X leaves
        x.walk(Scenario.straight(net, 50.0, 14.0, 6), 10_000)
        net.advance(90_000)
        x.exec { x.repo.leaveGroup(g.id) }
        net.advance(60_000)
        net.cut(b, x)
        assertThat(b.members(g.id).first { it.id == x.id }.state).isEqualTo(MemberState.LEFT)
        net.heal(late, b)
        Scenario.profile(late, "Late")
        assertThat(Scenario.join(net, b, late, g.id)).isTrue()
        late.repo.setControlSyncWanted(true); late.exec { late.repo.joinOuting(o.id, null) }
        net.advance(180_000)
        // what X wrote under the current outing key (its OutingJoin under generation 0 is unreadable for a late joiner by design)
        val xNow = b.store.allLive().filter { it.stream == StreamId(o.id.hex, x.id) && it.gen >= 1 }.map { it.seq }.toSet()
        assertThat(xNow).isNotEmpty()
        assertThat(late.store.allLive().filter { it.stream == StreamId(o.id.hex, x.id) }.map { it.seq }.toSet()).isEqualTo(xNow)
        assertThat(late.exec { late.engine.lock.withLock { rtOf(late, g.id).parked.size } }).isEqualTo(0)
        val roster = late.members(g.id).associate { it.id to it.state }
        assertThat(roster[x.id]).isEqualTo(MemberState.LEFT)
        assertThat(roster[y.id]).isEqualTo(MemberState.REVOKED)
        assertThat(late.exec { late.store.outings(g.id) }.single { it.id == o.id }.startedBy).isEqualTo(a.id)
        assertThat(net.errors).isEmpty()
    }
}
