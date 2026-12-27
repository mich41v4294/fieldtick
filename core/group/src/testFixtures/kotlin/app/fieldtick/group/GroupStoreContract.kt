package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test

/** Behaviour every [GroupStore] must show; the in-memory store and the Room store both run it. */
abstract class GroupStoreContract {
    abstract fun newStore(): GroupStore

    protected val g = GroupId("00000000000000000000000000000001")
    protected val outing = OutingId("00000000000000000000000000000002")
    protected val alice = MemberId("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
    protected val bob = MemberId("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb")
    protected val control get() = StreamId(g.hex, alice)
    protected val ostream get() = StreamId(outing.hex, alice)

    protected fun env(scope: String, writer: MemberId, seq: Long, type: Int = EventType.FIX, fill: Int = 1, gen: Int = 0) =
        Envelope(g, scope, gen, writer, seq, type, 1000 + seq, ByteArray(40) { (fill + seq.toInt()).toByte() })

    private fun run(block: suspend () -> Unit) { runBlocking { block() } }

    @Test fun putIsIdempotentAndDetectsConflicts() = run {
        val s = newStore()
        assertThat(s.putEnvelope(env(outing.hex, alice, 1))).isEqualTo(PutResult.Inserted)
        assertThat(s.putEnvelope(env(outing.hex, alice, 1))).isEqualTo(PutResult.Duplicate)
        assertThat(s.putEnvelope(env(outing.hex, alice, 1, fill = 9))).isEqualTo(PutResult.Conflict)
        assertThat(s.envelopes(ostream, 1, 10, 10)).hasSize(1)
    }

    @Test fun envelopesAreReturnedInSeqOrderWithLimit() = run {
        val s = newStore()
        for (i in listOf(3L, 1L, 2L, 5L)) s.putEnvelope(env(outing.hex, alice, i))
        assertThat(s.envelopes(ostream, 1, 10, 10).map { it.seq }).containsExactly(1L, 2L, 3L, 5L).inOrder()
        assertThat(s.envelopes(ostream, 2, 5, 2).map { it.seq }).containsExactly(2L, 3L).inOrder()
        val back = s.envelopes(ostream, 5, 5, 1).single()
        assertThat(back.bytes).isEqualTo(env(outing.hex, alice, 5).bytes)
        assertThat(back.type).isEqualTo(EventType.FIX)
        assertThat(back.hlcMs).isEqualTo(1005L)
    }

    @Test fun versionVectorCountsLiveRejectedAndCompactedRows() = run {
        val s = newStore()
        s.saveGroup(Group(g, "G", alice, alice, 0, 5))
        s.saveOuting(Outing(outing, g, "O", 1, null, alice, 0, OutingState.ACTIVE))
        for (i in 1L..6L) s.putEnvelope(env(outing.hex, alice, i))
        s.putRejected(env(outing.hex, alice, 8))
        s.markCompacted(ostream, 3)
        val vv = s.versionVector(g)
        assertThat(vv.ranges(ostream).ranges).containsExactly(1L..6L, 8L..8L).inOrder()
        // compacted rows leave the live list but not the vector
        assertThat(s.envelopes(ostream, 1, 20, 50).map { it.seq }).containsExactly(3L, 4L, 5L, 6L).inOrder()
        assertThat(s.compactedBelow(ostream)).isEqualTo(2L)
        // a rejected row keeps its seq, never returns bytes, and a re-put of the same bytes is a duplicate
        assertThat(s.putEnvelope(env(outing.hex, alice, 8))).isEqualTo(PutResult.Duplicate)
        assertThat(s.envelopes(ostream, 8, 8, 5)).isEmpty()
    }

    /** Retention (round 2): only compacted rows up to the bound go; live, rejected and later rows stay. */
    @Test fun dropCompactedDeletesOnlyCompactedRowsUpToTheBound() = run {
        val s = newStore()
        s.saveGroup(Group(g, "G", alice, alice, 0, 5))
        s.saveOuting(Outing(outing, g, "O", 1, null, alice, 0, OutingState.ENDED))
        for (i in 1L..6L) s.putEnvelope(env(outing.hex, alice, i))
        s.putEnvelope(env(outing.hex, alice, 7, type = EventType.FIND))
        s.putRejected(env(outing.hex, alice, 8))
        s.putEnvelope(env(outing.hex, alice, 9))
        s.markCompacted(ostream, 6)   // seqs 1..5
        assertThat(s.dropCompacted(ostream, 4)).isEqualTo(4)
        assertThat(s.versionVector(g).ranges(ostream).ranges).containsExactly(5L..9L)
        assertThat(s.envelopes(ostream, 1, 20, 50).map { it.seq }).containsExactly(6L, 7L, 9L).inOrder()
        assertThat(s.dropCompacted(ostream, 100)).isEqualTo(1)   // seq 5; the live, rejected and find rows stay
        assertThat(s.versionVector(g).ranges(ostream).ranges).containsExactly(6L..9L)
        assertThat(s.compactedBelow(ostream)).isEqualTo(5L)
    }

    @Test fun countLiveCountsOnlyLiveRowsOfOneWriterAndType() = run {
        val s = newStore()
        s.saveGroup(Group(g, "G", alice, alice, 0, 5))
        for (i in 1L..6L) s.putEnvelope(env(outing.hex, alice, i))
        s.putEnvelope(env(outing.hex, alice, 7, type = EventType.FIND))
        s.putEnvelope(env(outing.hex, bob, 1))
        s.putRejected(env(outing.hex, alice, 9))
        s.markCompacted(ostream, 3)   // seqs 1 and 2 lose their payload
        assertThat(s.countLive(outing.hex, alice, EventType.FIX)).isEqualTo(4)
        assertThat(s.countLive(outing.hex, alice, EventType.FIND)).isEqualTo(1)
        assertThat(s.countLive(outing.hex, bob, EventType.FIX)).isEqualTo(1)
        assertThat(s.countLive(outing.hex, bob, EventType.FIND)).isEqualTo(0)
    }

    @Test fun purgeAboveTurnsLiveRowsIntoRejectedRows() = run {
        val s = newStore()
        s.saveGroup(Group(g, "G", alice, alice, 0, 5))
        for (i in 1L..5L) s.putEnvelope(env(outing.hex, bob, i))
        assertThat(s.purgeAbove(StreamId(outing.hex, bob), 3)).isEqualTo(2)
        assertThat(s.envelopes(StreamId(outing.hex, bob), 1, 9, 9).map { it.seq }).containsExactly(1L, 2L, 3L).inOrder()
        assertThat(s.versionVector(g).ranges(StreamId(outing.hex, bob)).ranges).containsExactly(1L..5L)
    }

    @Test fun seqReservationOnlyGrowsAndSurvivesTailLoss() = run {
        val s = newStore()
        assertThat(s.seqReserved(control)).isEqualTo(0L)
        assertThat(s.reserveSeqBlock(control, 64)).isEqualTo(64L)
        assertThat(s.reserveSeqBlock(control, 64)).isEqualTo(128L)
        assertThat(s.reserveSeqBlock(control, 1, atLeast = 500)).isEqualTo(500L)
        assertThat(s.nextSeq(control)).isEqualTo(501L)
        assertThat(s.seqReserved(control)).isEqualTo(501L)
        assertThat(s.seqReserved(ostream)).isEqualTo(0L)
    }

    @Test fun envelopesByTypeFiltersByScopeAndType() = run {
        val s = newStore()
        s.putEnvelope(env(outing.hex, alice, 1, EventType.FIND))
        s.putEnvelope(env(outing.hex, alice, 2, EventType.FIX))
        s.putEnvelope(env(outing.hex, bob, 1, EventType.FIND_EDIT))
        s.putEnvelope(env(g.hex, alice, 1, EventType.FIND))
        assertThat(s.envelopesByType(outing.hex, setOf(EventType.FIND, EventType.FIND_EDIT)).map { it.writer to it.seq })
            .containsExactly(alice to 1L, bob to 1L)
    }

    @Test fun groupMembersOutingsKeysRoundTrip() = run {
        val s = newStore()
        val grp = Group(g, "Hřebeny", alice, alice, 2, 99, false)
        s.saveGroup(grp)
        assertThat(s.groups()).containsExactly(grp)
        val m = Member(alice, ByteArray(65) { 1 }, ByteArray(65) { 2 }, "Alex", 0xFF112233.toInt(), Role.ORGANIZER, MemberState.ACTIVE, 12, 34)
        s.upsertMember(g, m)
        s.upsertMember(g, m.copy(name = "Alex B"))
        s.saveSeed(g, listOf(m)); s.saveSeed(g, listOf(m, m.copy(name = "Seed2")))
        assertThat(s.seed(g)).hasSize(2)
        assertThat(s.members(g)).hasSize(1)
        assertThat(s.members(g).single().name).isEqualTo("Alex B")
        assertThat(s.members(g).single().agreePub).isEqualTo(ByteArray(65) { 2 })
        val o = Outing(outing, g, "Walk", 10, null, alice, 1, OutingState.ACTIVE, "uuid", true)
        s.saveOuting(o)
        assertThat(s.outings(g)).containsExactly(o)
        s.saveOuting(o.copy(endMs = 77, state = OutingState.ENDED))
        assertThat(s.outings(g).single().state).isEqualTo(OutingState.ENDED)
        s.saveKey(g, g.hex, 0, ByteArray(32) { 7 }); s.saveKey(g, g.hex, 1, ByteArray(32) { 8 })
        assertThat(s.loadKey(g, g.hex, 1)).isEqualTo(ByteArray(32) { 8 })
        assertThat(s.loadKey(g, g.hex, 5)).isNull()
        assertThat(s.keyGens(g, g.hex)).containsExactly(0, 1).inOrder()
        s.deleteKeys(g, g.hex)
        assertThat(s.keyGens(g, g.hex)).isEmpty()
    }

    @Test fun equivocationEvidenceIsKeptOnceAndHlcNeverDecreases() = run {
        val s = newStore()
        s.recordEquivocation(env(outing.hex, bob, 3, fill = 5)); s.recordEquivocation(env(outing.hex, bob, 3, fill = 5))
        assertThat(s.equivocations(g)).hasSize(1)
        s.saveHlc(500); s.saveHlc(300)
        assertThat(s.loadHlc()).isEqualTo(500L)
    }

    @Test fun projectionsTrackFindsCoverageSweep() = run {
        val s = newStore()
        val p = { seq: Long -> TrackPoint(alice, seq, 1000 * seq, 100, 200, 5, 7L, 8L) }
        s.putTrackPoints(outing, listOf(p(2), p(1)))
        s.putTrackPoints(outing, listOf(p(2), p(3)))
        assertThat(s.trackPoints(outing, alice).map { it.seq }).containsExactly(1L, 2L, 3L).inOrder()
        assertThat(s.observeTrack(outing, alice).first()).hasSize(3)
        s.deleteTrackPoints(outing, alice)
        assertThat(s.trackPoints(outing, alice)).isEmpty()

        val f = GroupFind("f1", outing, alice, 5, 1, 2, 30, "A", "note", 10, 20, 1500, 2, listOf(PhotoBlob("b", ByteArray(32), 5)))
        s.upsertFind(f); s.upsertFind(f.copy(name = "B"))
        assertThat(s.finds(outing)).hasSize(1)
        assertThat(s.finds(outing).single().name).isEqualTo("B")
        assertThat(s.finds(outing).single().photoBlobs).isEqualTo(f.photoBlobs)
        s.setSavedFind("f1", 42)
        assertThat(s.finds(outing).single().savedFindId).isEqualTo(42L)
        s.upsertFind(f.copy(name = "C", deleted = true))
        assertThat(s.observeFinds(outing).first()).isEmpty()
        assertThat(s.finds(outing).single().savedFindId).isEqualTo(42L)

        s.addCoverage(outing, "wm-z21", longArrayOf(1, 2, 3), bob, 500)
        s.addCoverage(outing, "wm-z21", longArrayOf(2, 4), alice, 100)
        s.addCoverage(outing, "wm-z21", longArrayOf(3), alice, 900)
        assertThat(s.coverage(outing, "wm-z21")).containsExactly(1L, bob, 2L, alice, 3L, bob, 4L, alice)

        val plan = SweepPlan("p", listOf(1.0 to 2.0, 1.0 to 2.5, 1.5 to 2.0), 10, 90, 7, "x")
        val sw = SweepState(outing, plan, 77, alice, mapOf(2 to bob))
        s.saveSweep(outing, sw)
        assertThat(s.sweep(outing)).isEqualTo(sw)
        s.saveSweep(outing, null)
        assertThat(s.sweep(outing)).isNull()
    }

    /**
     * A find shared during one outing and later chosen for another (explicit Group choice, section 15.2) has a projection in each: the
     * engine folds per (outing, uuid), and rebuilding one outing (deleteFinds then upsert) must not take the other outing's copy along.
     */
    @Test fun theSameFindSharedInTwoOutingsKeepsOneProjectionPerOuting() = run {
        val s = newStore()
        val other = OutingId("00000000000000000000000000000003")
        val f = GroupFind("f1", outing, alice, 5, 1, 2, 30, "A", "note", 10, 20, 1500, 2)
        s.upsertFind(f)
        s.upsertFind(f.copy(outing = other, name = "A again"))
        assertThat(s.finds(outing).map { it.name }).containsExactly("A")
        assertThat(s.finds(other).map { it.name }).containsExactly("A again")
        s.deleteFinds(other)
        assertThat(s.finds(outing).map { it.name }).containsExactly("A")
    }

    @Test fun findPublishableFlagRoundTripsWithAndWithoutPhotos() = run {
        val s = newStore()
        val photos = listOf(PhotoBlob("b", ByteArray(32) { 3 }, 5, "fb", ByteArray(32) { 4 }, 900))
        val f = GroupFind("f1", outing, alice, 5, 1, 2, 30, "A", "note", 10, 20, 1500, 2, photos, publishable = true)
        s.upsertFind(f)
        assertThat(s.finds(outing).single().publishable).isTrue()
        assertThat(s.finds(outing).single().photoBlobs).isEqualTo(photos)
        assertThat(s.observeFinds(outing).first().single().publishable).isTrue()
        s.upsertFind(f.copy(publishable = false))
        assertThat(s.finds(outing).single().publishable).isFalse()
        assertThat(s.finds(outing).single().photoBlobs).isEqualTo(photos)
        s.upsertFind(f.copy(findUuid = "f2", photoBlobs = emptyList()))
        assertThat(s.finds(outing).first { it.findUuid == "f2" }.publishable).isTrue()
        assertThat(s.finds(outing).first { it.findUuid == "f2" }.photoBlobs).isEmpty()
    }

    @Test fun deleteGroupRemovesEverythingOfThatGroupOnly() = run {
        val s = newStore()
        val g2 = GroupId("00000000000000000000000000000009")
        s.saveGroup(Group(g, "A", alice, alice, 0, 1)); s.saveGroup(Group(g2, "B", alice, alice, 0, 1))
        s.saveOuting(Outing(outing, g, "O", 1, null, alice, 0, OutingState.ACTIVE))
        s.putEnvelope(env(outing.hex, alice, 1)); s.putEnvelope(Envelope(g2, g2.hex, 0, alice, 1, 1, 1, ByteArray(40) { 3 }))
        s.saveKey(g, g.hex, 0, ByteArray(32)); s.saveKey(g2, g2.hex, 0, ByteArray(32))
        s.reserveSeqBlock(ostream, 64)
        s.putTrackPoints(outing, listOf(TrackPoint(alice, 1, 1, 1, 1, 1)))
        s.deleteGroup(g)
        assertThat(s.groups().map { it.id }).containsExactly(g2)
        assertThat(s.outings(g)).isEmpty()
        assertThat(s.envelopes(ostream, 1, 9, 9)).isEmpty()
        assertThat(s.versionVector(g).streams).isEmpty()
        assertThat(s.keyGens(g, g.hex)).isEmpty()
        assertThat(s.keyGens(g2, g2.hex)).containsExactly(0)
        assertThat(s.seqReserved(ostream)).isEqualTo(64L) // survives: same identity + same keys on a rejoin must never reuse a nonce
        assertThat(s.trackPoints(outing, alice)).isEmpty()
        assertThat(s.versionVector(g2).streams).hasSize(1)
    }

    @Test fun wipeAllLeavesNothing() = run {
        val s = newStore()
        s.saveGroup(Group(g, "A", alice, alice, 0, 1)); s.putEnvelope(env(g.hex, alice, 1)); s.saveKey(g, g.hex, 0, ByteArray(32))
        s.reserveSeqBlock(control, 64); s.saveHlc(99)
        s.wipeAll()
        assertThat(s.groups()).isEmpty(); assertThat(s.seqReserved(control)).isEqualTo(0L)
        assertThat(s.loadHlc()).isEqualTo(0L); assertThat(s.keyGens(g, g.hex)).isEmpty()
    }

    @Test fun kvValuesAreDurablePerGroupAndGoWithTheGroup() = run {
        val s = newStore()
        val g2 = GroupId("00000000000000000000000000000009")
        assertThat(s.loadKv(g, "k")).isNull()
        s.saveKv(g, "k", byteArrayOf(1, 2, 3)); s.saveKv(g2, "k", byteArrayOf(9))
        s.saveKv(g, "k", byteArrayOf(4, 5))
        assertThat(s.loadKv(g, "k")).isEqualTo(byteArrayOf(4, 5)); assertThat(s.loadKv(g2, "k")).isEqualTo(byteArrayOf(9))
        s.deleteGroup(g)
        assertThat(s.loadKv(g, "k")).isNull(); assertThat(s.loadKv(g2, "k")).isEqualTo(byteArrayOf(9))
        s.wipeAll(); assertThat(s.loadKv(g2, "k")).isNull()
    }

    @Test fun blobsAreAppendedInOrderReadBackAndRemovedWithTheGroup() = run {
        val s = newStore()
        val id = "0123456789abcdef0123456789abcdef"
        fun info(received: Long, complete: Boolean) = BlobInfo(id, g, outing, 10, ByteArray(32) { 1 }, received, complete, false, false, 5, 0)
        assertThat(s.blobInfo(id)).isNull()
        s.saveBlobInfo(info(0, false))
        assertThat(s.appendBlob(id, 0, byteArrayOf(1, 2, 3, 4))).isEqualTo(4L)
        assertThat(s.appendBlob(id, 4, byteArrayOf(5, 6, 7, 8, 9, 10))).isEqualTo(10L)
        try { s.appendBlob(id, 3, byteArrayOf(1)); error("appended out of order") } catch (e: IllegalArgumentException) { }
        s.saveBlobInfo(info(10, true))
        assertThat(s.readBlob(id, 0, 100)).isEqualTo(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10))
        assertThat(s.readBlob(id, 8, 100)).isEqualTo(byteArrayOf(9, 10))
        assertThat(s.readBlob(id, 11, 1)).isNull()
        val back = s.blobInfo(id)!!
        assertThat(back.complete).isTrue(); assertThat(back.received).isEqualTo(10L); assertThat(back.group).isEqualTo(g); assertThat(back.sha256).isEqualTo(ByteArray(32) { 1 })
        assertThat(s.blobInfos(g).map { it.blobId }).containsExactly(id)
        s.dropBlobData(id); s.saveBlobInfo(back.copy(received = 0, complete = false, evicted = true))
        assertThat(s.readBlob(id, 0, 5)).isNull(); assertThat(s.blobInfo(id)!!.evicted).isTrue()
        s.saveBlobInfo(info(0, false)); s.appendBlob(id, 0, byteArrayOf(7))
        s.deleteGroup(g)
        assertThat(s.blobInfo(id)).isNull(); assertThat(s.readBlob(id, 0, 1)).isNull()
    }

    @Test fun onlyTheFirstConflictingEnvelopePerSeqIsKeptAsEvidence() = run {
        val s = newStore()
        for (fill in 1..5) s.recordEquivocation(env(outing.hex, bob, 3, fill = fill))
        s.recordEquivocation(env(outing.hex, bob, 4, fill = 1))
        val kept = s.equivocations(g)
        assertThat(kept.map { it.seq }).containsExactly(3L, 4L)
        assertThat(kept.first { it.seq == 3L }.bytes).isEqualTo(env(outing.hex, bob, 3, fill = 1).bytes)
    }

    @Test fun aBlobDownloadResumesAtTheRecordedOffsetAfterAnUnrecordedWrite() = run {
        val s = newStore()
        val id = "fedcba9876543210fedcba9876543210"
        fun info(received: Long) = BlobInfo(id, g, outing, 8, ByteArray(32) { 2 }, received, false, false, false, 5, 0)
        s.saveBlobInfo(info(0))
        s.appendBlob(id, 0, byteArrayOf(1, 2, 3, 4)); s.saveBlobInfo(info(4))
        s.appendBlob(id, 4, byteArrayOf(9, 9)) // the process dies before the row says 6
        assertThat(s.appendBlob(id, 4, byteArrayOf(5, 6, 7, 8))).isEqualTo(8L)
        assertThat(s.readBlob(id, 0, 100)).isEqualTo(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8))
        try { s.appendBlob(id, 2, byteArrayOf(1)); error("appended out of order") } catch (e: IllegalArgumentException) { }
    }

    @Test fun rejectedRowsAreCappedPerStream() = run {
        val s = newStore()
        val stream = StreamId(outing.hex, bob)
        val n = Limits.MAX_REJECTED_PER_STREAM
        for (seq in 1L..(n + 50L)) s.putRejected(env(outing.hex, bob, seq))
        assertThat(s.versionVector(g).has(stream, n.toLong())).isTrue()
        assertThat(s.versionVector(g).has(stream, n + 1L)).isFalse()
        // a live envelope still turns rejected past the cap (revocation purge of what was held)
        s.putEnvelope(env(outing.hex, alice, 1)); s.putRejected(env(outing.hex, alice, 1))
        assertThat(s.envelopes(ostream, 1, 1, 1)).isEmpty()
        // other streams are not affected
        s.putRejected(env(outing.hex, alice, 2))
        assertThat(s.versionVector(g).has(ostream, 2)).isTrue()
    }

    @Test fun aRangeOfTrackPointsCanBeRemoved() = run {
        val s = newStore()
        s.putTrackPoints(outing, listOf(-5L, -4L, 1L, 2L).map { TrackPoint(alice, it, it * 10, 1, 2, 3) })
        s.deleteTrackPointRange(outing, alice, -10, -1)
        assertThat(s.trackPoints(outing, alice).map { it.seq }).containsExactly(1L, 2L).inOrder()
    }
}
