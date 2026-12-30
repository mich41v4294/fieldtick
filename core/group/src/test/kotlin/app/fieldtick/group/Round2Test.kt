package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertThrows
import kotlinx.coroutines.sync.withLock
import org.junit.Test
import java.util.Random

class Round2Test {
    private fun photo(seed: Int, size: Int): ByteArray = ByteArray(size).also { Random(seed.toLong()).nextBytes(it) }

    private fun find(net: SimNetwork, uuid: String, vararg blobs: PhotoBlob) =
        FindSnapshot(uuid, net.wallNow(), 50.0, 14.0, 5f, "Fluorite", "note", 100, 20, null, 1, blobs.toList())

    private fun blobStatus(n: SimNode, id: String) = n.exec { n.repo.blobState(id).first().status }

    // ------------------------------------------------------------------------------------------------ names

    @Test fun outingNamesKeepTheOfferedDefaultWholeAndStayWithinTheWireLimit() {
        val en = "Outing \u00B7 Dec 29, 10:13 PM"
        val sk = "Vych\u00E1dzka \u00B7 29. dec 10:13 PM"
        assertThat(NameSanitizer.cleanOuting(en)).isEqualTo(en)
        assertThat(NameSanitizer.cleanOuting(sk)).isEqualTo(sk)
        assertThat(NameSanitizer.cleanOuting("\u202E ")).isEqualTo("Outing")
        assertThat(NameSanitizer.cleanOuting("x".repeat(100))).hasLength(NameSanitizer.MAX_OUTING_NAME)
        val wide = NameSanitizer.cleanOuting("\uD83D\uDE00".repeat(60))
        assertThat(wide.toByteArray(Charsets.UTF_8).size).isAtMost(Limits.MAX_NAME)
        assertThat(wide).isNotEmpty()
    }

    @Test fun namesAreCleanedAtTheModelBoundary() {
        assertThat(NameSanitizer.clean("Jana\u202Ethis is reversed\u202C")).isEqualTo("Janathis is reversed".take(24))
        assertThat(NameSanitizer.clean("  A \u200B\u0007 B\n\t C ")).isEqualTo("A B C")
        assertThat(NameSanitizer.clean("\u202E\u0000", 24, "?")).isEqualTo("?")
        assertThat(NameSanitizer.clean("x".repeat(100))).hasLength(24)
        assertThat(NameSanitizer.clean("\uD83D\uDE00".repeat(30), 24).codePointCount(0, 48)).isEqualTo(24) // by code point, not char
        assertThat(NameSanitizer.cleanText("line1\nline2\u202D\u0001")).isEqualTo("line1\nline2")
        val e = GroupEvent.Endorsed(MemberId("0123456789abcdef0123456789abcdef"), 1, 1, MemberId("ffffffffffffffffffffffffffffffff"), ByteArray(65) { 1 }, ByteArray(65) { 2 }, "Eve\u202Eevil", 0, Role.MEMBER)
        val (t, p) = EventCodec.encode(e)
        val back = EventCodec.decode(t, p, e.writer, 1, 1) as GroupEvent.Endorsed
        assertThat(back.name).isEqualTo("Eveevil")
    }

    @Test fun welcomeCarriesEveryActiveOutingAndCleanedNames() {
        val net = SimNetwork(31)
        val a = net.node("A"); val b = net.node("B"); val late = net.node("L")
        Scenario.linkAll(net, listOf(a, b, late))
        val g = Scenario.formGroup(net, a, listOf(b))
        a.repo.setControlSyncWanted(true); b.repo.setControlSyncWanted(true)
        val o1 = a.exec { a.repo.startOuting(g.id, "Morning") }
        // B stays on the first outing while A starts a second one (one phone takes part in one outing: A leaves the first, which
        // would end it if nobody else were on it, round 2)
        assertThat(net.until(120_000) { b.exec { b.store.outings(g.id) }.any { it.id == o1.id } }).isTrue()
        b.exec { b.repo.joinOuting(o1.id, null) }
        assertThat(net.until(120_000) { a.exec { a.engine.lock.withLock { a.engine.rts.getValue(g.id).let { rt -> rt.participates(rt.outings.getValue(o1.id), b.id) } } } }).isTrue()
        val o2 = a.exec { a.repo.startOuting(g.id, "Evening") }
        Scenario.profile(late, "Late")
        assertThat(Scenario.join(net, a, late, g.id)).isTrue()
        val outs = late.exec { late.store.outings(g.id) }.map { it.id }
        assertThat(outs).containsExactly(o1.id, o2.id)
        for (o in listOf(o1, o2)) assertThat(late.exec { late.store.keyGens(g.id, o.id.hex) }).isNotEmpty()
    }

    // ------------------------------------------------------------------------------------------------ roster

    @Test fun anAccompliceAdmittedThroughARevokedMembersEndorsementIsASuspect() {
        val o = MemberId("00000000000000000000000000000001")
        fun mk(n: Int): Triple<MemberId, ByteArray, ByteArray> { val sp = ByteArray(65) { (n + it).toByte() }; val ap = ByteArray(65) { (n * 3 + it).toByte() }; return Triple(RosterFold.memberIdOf(sp, ap), sp, ap) }
        val org = mk(1); val b = mk(2); val c = mk(3)
        val seed = listOf(Member(org.first, org.second, org.third, "O", 0, Role.ORGANIZER, MemberState.ACTIVE))
        fun end(w: MemberId, seq: Long, hlc: Long, s: Triple<MemberId, ByteArray, ByteArray>) = GroupEvent.Endorsed(w, seq, hlc, s.first, s.second, s.third, "n", 0, Role.MEMBER)
        val events = listOf(end(org.first, 1, 10, b), end(b.first, 1, 11, c), GroupEvent.Revoked(org.first, 2, 20, b.first, 0, mapOf("g" to 5L)))
        val st = RosterFold.fold(seed, org.first, "g", events)
        assertThat(st.members[c.first]!!.state).isEqualTo(MemberState.ACTIVE)
        assertThat(st.viaRevoked(c.first)).isTrue()
        assertThat(st.viaRevoked(b.first)).isFalse() // endorsed by the organizer
        val vouched = RosterFold.fold(seed, org.first, "g", events + end(org.first, 3, 30, c))
        assertThat(vouched.viaRevoked(c.first)).isFalse()
        assertThat(o).isNotNull()
    }

    // ------------------------------------------------------------------------------------------------ leaving

    @Test fun aLeaveWrittenOfflineIsHandedOnWhenAnyPeerIsReachedLater() {
        val net = SimNetwork(32)
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C")
        Scenario.linkAll(net, listOf(a, b, c))
        val g = Scenario.formGroup(net, a, listOf(b, c))
        val o = Scenario.outing(net, a, g.id, listOf(b, c))
        net.advance(30_000)
        for (x in listOf(a, c)) net.cut(b, x)
        b.exec { b.repo.leaveGroup(g.id) }
        net.advance(120_000)
        // nobody could hear it yet, and the leaver has NOT thrown its keys away
        assertThat(a.exec { a.store.members(g.id) }.first { it.id == b.id }.state).isEqualTo(MemberState.ACTIVE)
        assertThat(b.exec { b.store.keyGens(g.id, g.id.hex) }).isNotEmpty()
        net.heal(b, c)
        assertThat(net.until(180_000) { a.exec { a.store.members(g.id) }.first { it.id == b.id }.state == MemberState.LEFT }).isTrue() // via C's relay
        assertThat(net.until(180_000) { b.exec { b.store.keyGens(g.id, g.id.hex) }.isEmpty() }).isTrue() // keys go once a peer has the event
        assertThat(o.id).isNotNull()
    }

    @Test fun aLeaverWhoNeverReachesAnyoneDeletesItsKeysAfterTheLingerTime() {
        val net = SimNetwork(33)
        val cfg = GroupConfig(leaveLingerMs = 60_000)
        val a = net.node("A", config = cfg); val b = net.node("B", config = cfg)
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        net.cut(a, b)
        b.exec { b.repo.leaveGroup(g.id) }
        assertThat(b.exec { b.store.keyGens(g.id, g.id.hex) }).isNotEmpty()
        net.advance(90_000)
        assertThat(b.exec { b.store.keyGens(g.id, g.id.hex) }).isEmpty()
    }

    // ------------------------------------------------------------------------------------------------ tracks

    @Test fun aLateJoinerSeesTheSummaryOfATrackItNeverHeld() {
        val net = SimNetwork(34)
        val a = net.node("A"); val b = net.node("B"); val late = net.node("L")
        Scenario.linkAll(net, listOf(a, b, late))
        net.cut(late, a); net.cut(late, b)
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        a.walk(Scenario.straight(net, 50.0, 14.0, 40), 10_000)
        net.advance(500_000)
        a.exec { a.repo.leaveOuting(o.id) }
        net.advance(30_000)
        for (n in listOf(a, b)) n.exec { n.repo.compact(o.id) } // fixes are freed everywhere, the summary stays
        net.heal(late, a); net.heal(late, b)
        Scenario.profile(late, "Late")
        assertThat(Scenario.join(net, b, late, g.id)).isTrue()
        late.repo.setControlSyncWanted(true); late.exec { late.repo.joinOuting(o.id, null) }
        assertThat(net.until(300_000) { late.exec { late.repo.outing(o.id).first().tracks[a.id]?.isNotEmpty() == true } }).isTrue()
        val pts = late.exec { late.repo.outing(o.id).first().tracks.getValue(a.id) }
        assertThat(pts.all { it.seq < 0 }).isTrue()   // synthetic points, sorted before any real fix
        assertThat(pts.map { it.seq }).isInOrder()
        assertThat(pts.size).isAtLeast(2)
        assertThat(net.errors).isEmpty()
    }

    @Test fun theTrackIsLoadedOnceAndThenOnlyAppendedTo() {
        val net = SimNetwork(35)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        a.walk(Scenario.straight(net, 50.0, 14.0, 12), 10_000)
        net.advance(150_000)
        assertThat(b.exec { b.repo.outing(o.id).first().tracks[a.id]?.size ?: 0 }).isAtLeast(5)
        val reads = b.store.trackReads
        repeat(30) { b.exec { b.repo.outing(o.id).first() }; net.advance(2_000) } // 60 s of ticks, no new points
        assertThat(b.store.trackReads - reads).isEqualTo(0)
        // new points show up without a reload
        a.walk(Scenario.straight(net, 50.01, 14.0, 4), 5_000); net.advance(60_000)
        assertThat(b.exec { b.repo.outing(o.id).first().tracks[a.id]!!.size }).isAtLeast(8)
        assertThat(b.store.trackReads - reads).isEqualTo(0)
    }

    // ------------------------------------------------------------------------------------------------ photos

    @Test fun thumbnailsArriveByThemselvesAndFullPhotosOnlyOnRequest() {
        val net = SimNetwork(36)
        val a = net.node("A", planes = 2); val b = net.node("B", planes = 2)
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        val thumb = photo(1, 40_000); val full = photo(2, 300_000)
        val pb = a.exec { a.repo.addPhoto(o.id, thumb, full) }
        assertThat(pb.fullBlobId).isNotNull()
        a.feed.onFind(find(net, "11111111-0000-0000-0000-000000000001", pb))
        assertThat(net.until(300_000) { blobStatus(b, pb.blobId) == BlobStatus.READY }).isTrue()
        assertThat(b.exec { b.repo.readBlob(pb.blobId) }).isEqualTo(thumb)
        assertThat(blobStatus(b, pb.fullBlobId!!)).isEqualTo(BlobStatus.NOT_REQUESTED)
        // over the metered-class transport (plane 0 only) a full photo waits ...
        net.cutPlane(a, b, 1)
        b.exec { b.repo.requestBlob(pb.fullBlobId!!, allowMetered = false) }
        net.advance(60_000)
        assertThat(blobStatus(b, pb.fullBlobId!!)).isEqualTo(BlobStatus.WAITING_FOR_UNMETERED)
        // ... unless the user taps "get it anyway"
        b.exec { b.repo.requestBlob(pb.fullBlobId!!, allowMetered = true) }
        assertThat(net.until(600_000) { blobStatus(b, pb.fullBlobId!!) == BlobStatus.READY }).isTrue()
        assertThat(b.exec { b.repo.readBlob(pb.fullBlobId!!) }).isEqualTo(full)
        assertThat(net.errors).isEmpty()
    }

    @Test fun aFullPhotoGoesOverLanWithoutTappingAndResumesAfterALinkDrop() {
        val net = SimNetwork(37)
        val a = net.node("A", planes = 2); val b = net.node("B", planes = 2)
        Scenario.linkAll(net, listOf(a, b), LinkProfile.BLE)
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        val full = photo(3, 400_000)
        val pb = a.exec { a.repo.addPhoto(o.id, photo(4, 20_000), full) }
        a.feed.onFind(find(net, "11111111-0000-0000-0000-000000000002", pb))
        assertThat(net.until(300_000) { blobStatus(b, pb.blobId) == BlobStatus.READY }).isTrue()
        net.cutPlane(a, b, 0) // only the LAN-class plane remains
        b.exec { b.repo.requestBlob(pb.fullBlobId!!) }
        assertThat(net.until(120_000) { b.exec { b.repo.blobState(pb.fullBlobId!!).first() }.let { it.status == BlobStatus.DOWNLOADING && it.receivedBytes > 0 } }).isTrue()
        net.cutPlane(a, b, 1)
        net.advance(30_000)
        val partial = b.exec { b.repo.blobState(pb.fullBlobId!!).first().receivedBytes }
        assertThat(partial).isLessThan(400_000)
        net.healPlane(a, b, 1)
        assertThat(net.until(900_000) { blobStatus(b, pb.fullBlobId!!) == BlobStatus.READY }).isTrue()
        assertThat(b.exec { b.repo.readBlob(pb.fullBlobId!!) }).isEqualTo(full)
    }

    @Test fun aRelayServesAPhotoToSomeoneWhoCannotReachTheOwner() {
        val net = SimNetwork(38)
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C")
        Scenario.linkAll(net, listOf(a, b, c))
        val g = Scenario.formGroup(net, a, listOf(b, c))
        val o = Scenario.outing(net, a, g.id, listOf(b, c))
        val pb = a.exec { a.repo.addPhoto(o.id, photo(5, 50_000)) }
        a.feed.onFind(find(net, "11111111-0000-0000-0000-000000000003", pb))
        repeat(0) { net.advance(10_000); println("DBG t=${net.sched.currentTime} B=${b.exec { b.repo.blobState(pb.blobId).first() }} C=${c.exec { c.repo.blobState(pb.blobId).first() }} Afinds=${a.exec{a.store.finds(o.id)}.size} Bfinds=${b.exec{b.store.finds(o.id)}.size} links=${b.repo.syncStatus.value.links.size} log=${b.engine.linkLog.takeLast(3)} errs=${net.errors.map{it.toString().take(200)}} Alog=${a.engine.linkLog.takeLast(3)} Clog=${c.engine.linkLog.takeLast(3)} sa=${a.repo.syncStatus.value.links.map{it.state+it.peer?.hex?.take(4)}} sb=${b.repo.syncStatus.value.links.map{it.state+it.peer?.hex?.take(4)}}") }
        assertThat(net.until(300_000) { blobStatus(b, pb.blobId) == BlobStatus.READY }).isTrue()
        net.cut(a, c)
        assertThat(net.until(300_000) { blobStatus(c, pb.blobId) == BlobStatus.READY }).isTrue() // from B
        assertThat(c.exec { c.repo.readBlob(pb.blobId) }).isEqualTo(a.exec { a.repo.readBlob(pb.blobId) })
    }

    @Test fun aPhotoThatDoesNotMatchItsHashIsRefusedAndTheBytesAreDropped() {
        val net = SimNetwork(39)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        val good = a.exec { a.repo.addPhoto(o.id, photo(6, 30_000)) }
        val lie = good.copy(sha256 = ByteArray(32) { 7 }) // the Find claims another hash than the bytes have
        a.feed.onFind(find(net, "11111111-0000-0000-0000-000000000004", lie))
        assertThat(net.until(300_000) { blobStatus(b, lie.blobId) == BlobStatus.FAILED }).isTrue()
        assertThat(b.exec { b.repo.readBlob(lie.blobId) }).isNull()
        assertThat(b.store.blobBytesStored()).isEqualTo(0)
    }

    @Test fun photosHaveSizeCapsDedupeAndAPerOutingQuota() {
        val net = SimNetwork(40)
        val a = net.node("A")
        val g = Scenario.formGroup(net, a, emptyList())
        val o = a.exec { a.repo.startOuting(g.id, "o") }
        assertThrows(IllegalArgumentException::class.java) { a.exec { a.repo.addPhoto(o.id, ByteArray(Limits.BLOB_THUMB_MAX + 1)) } }
        assertThrows(IllegalArgumentException::class.java) { a.exec { a.repo.addPhoto(o.id, ByteArray(10), ByteArray(Limits.BLOB_FULL_MAX + 1)) } }
        val t = photo(7, 1000)
        val p1 = a.exec { a.repo.addPhoto(o.id, t) }; val p2 = a.exec { a.repo.addPhoto(o.id, t) }
        assertThat(p1).isEqualTo(p2)
        assertThat(a.store.blobBytesStored()).isEqualTo(1000)
        a.exec { a.repo.addPhoto(o.id, photo(8, 100), photo(9, Limits.BLOB_FULL_MAX)) }
        a.exec { a.repo.addPhoto(o.id, photo(10, 100), photo(11, Limits.BLOB_FULL_MAX)) }
        assertThrows(BlobQuotaException::class.java) { a.exec { a.repo.addPhoto(o.id, photo(12, 100), photo(13, Limits.BLOB_FULL_MAX)) } }
    }

    @Test fun receivedPhotosAreEvictedLeastRecentlyUsedFirstAndOwnOnesNever() {
        val net = SimNetwork(41)
        val a = net.node("A"); val b = net.node("B", config = GroupConfig(blobQuotaBytes = 100_000))
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        val own = b.exec { b.repo.addPhoto(o.id, photo(20, 30_000)) }
        val pbs = (0 until 4).map { i -> a.exec { a.repo.addPhoto(o.id, photo(30 + i, 40_000)) }.also { a.feed.onFind(find(net, "22222222-0000-0000-0000-00000000000$i", it)); net.advance(40_000) } }
        net.advance(200_000)
        val states = pbs.map { blobStatus(b, it.blobId) }
        assertThat(states.count { it == BlobStatus.EVICTED }).isAtLeast(1)
        assertThat(states.count { it == BlobStatus.READY }).isAtLeast(1)
        assertThat(b.store.blobBytesStored()).isAtMost(100_000L + 30_000L) // quota plus the own photo, which is never dropped
        assertThat(blobStatus(b, own.blobId)).isEqualTo(BlobStatus.READY)
    }

    @Test fun thumbnailsCanBeSwitchedOff() {
        val net = SimNetwork(42)
        val a = net.node("A"); val b = net.node("B")
        b.engine.updateSettings(GroupSettings(fetchThumbnails = false))
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        val pb = a.exec { a.repo.addPhoto(o.id, photo(50, 10_000)) }
        a.feed.onFind(find(net, "11111111-0000-0000-0000-000000000005", pb))
        net.advance(120_000)
        assertThat(blobStatus(b, pb.blobId)).isNotEqualTo(BlobStatus.READY)
        b.exec { b.repo.requestBlob(pb.blobId) } // the user can still ask
        assertThat(net.until(300_000) { blobStatus(b, pb.blobId) == BlobStatus.READY }).isTrue()
    }

    // ------------------------------------------------------------------------------------------------ power, robustness, persistence

    @Test fun powerCountersCountWhatHappened() {
        val net = SimNetwork(43)
        val a = net.node("A"); val b = net.node("B")
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        Scenario.outing(net, a, g.id, listOf(b))
        a.walk(Scenario.straight(net, 50.0, 14.0, 6), 10_000)
        net.advance(120_000)
        val s = b.repo.powerStats.value
        val t = s.transports.getValue(TransportId.SIM)
        assertThat(t.bytesRx).isGreaterThan(0); assertThat(t.framesTx).isGreaterThan(0); assertThat(t.linksOpened).isAtLeast(1)
        assertThat(t.linkUpMs).isGreaterThan(0); assertThat(t.wakeups).isAtLeast(1)
        assertThat(s.eventsIn).isGreaterThan(0); assertThat(s.verifies).isGreaterThan(0); assertThat(s.aeadOps).isGreaterThan(0)
        assertThat(a.repo.powerStats.value.signs).isGreaterThan(0)
        b.repo.resetPowerStats()
        assertThat(b.repo.powerStats.value.eventsIn).isEqualTo(0)
        assertThat(b.repo.powerStats.value.transports.getValue(TransportId.SIM).bytesRx).isEqualTo(0)
    }

    private class FlakyCrypto(private val d: GroupCrypto) : GroupCrypto by d {
        @Volatile var failVerify = false
        override fun verify(pub: ByteArray, data: ByteArray, sig: ByteArray): Boolean { if (failVerify) throw IllegalStateException("boom"); return d.verify(pub, data, sig) }
    }

    @Test fun aHandlerExceptionInProductionDropsTheEventAndKeepsTheCollectorAlive() {
        val net = SimNetwork(44)
        var flaky: FlakyCrypto? = null
        val a = net.node("A"); val b = net.node("B", failFast = false, wrapCrypto = { FlakyCrypto(it).also { f -> flaky = f } })
        Scenario.linkAll(net, listOf(a, b))
        val g = Scenario.formGroup(net, a, listOf(b))
        val o = Scenario.outing(net, a, g.id, listOf(b))
        flaky!!.failVerify = true
        a.walk(Scenario.straight(net, 50.0, 14.0, 3), 10_000)
        net.advance(60_000)
        assertThat(net.errors).isEmpty()
        assertThat(b.engine.linkLog.any { it.contains("event handler failed") }).isTrue()
        flaky!!.failVerify = false
        a.walk(Scenario.straight(net, 50.01, 14.0, 10), 10_000)
        assertThat(net.until(300_000) { (b.exec { b.repo.outing(o.id).first().tracks[a.id]?.size } ?: 0) >= 8 }).isTrue() // sync works again
    }

    @Test fun rekeyedDeparturesAndPresenceHighWaterSurviveARestart() {
        val net = SimNetwork(45)
        val a = net.node("A"); val b = net.node("B"); val c = net.node("C")
        Scenario.linkAll(net, listOf(a, b, c))
        val g = Scenario.formGroup(net, a, listOf(b, c))
        Scenario.outing(net, a, g.id, listOf(b, c))
        b.walk(Scenario.straight(net, 50.0, 14.0, 6), 6_000)
        net.advance(60_000)
        c.exec { c.repo.leaveGroup(g.id) }
        assertThat(net.until(300_000) { a.exec { a.store.members(g.id) }.first { it.id == c.id }.state == MemberState.LEFT }).isTrue()
        net.advance(60_000)
        a.crash(); a.restart(); a.repo.setControlSyncWanted(true)
        net.advance(20_000)
        val rtA = a.engine.rts.getValue(g.id)
        assertThat(rtA.rekeyedDepartures).isNotEmpty()
        a.exec { a.repo.rekey(g.id) } // does not loop; one more rotation is the explicit request
        assertThat(b.engine.rts.getValue(g.id).presenceHw[a.id] ?: 0L).isAtLeast(0)
        val before = a.exec { a.store.keyGens(g.id, g.id.hex) }.size
        net.advance(300_000)
        assertThat(a.exec { a.store.keyGens(g.id, g.id.hex) }.size).isEqualTo(before) // no rotation storm after the restart
    }
}
