package app.fieldtick.group

import app.fieldtick.codec.Hex
import com.google.common.truth.Truth.assertThat
import java.util.Random
import org.junit.Test

class CodecTest {
    private val w = MemberId("0123456789abcdef0123456789abcdef")

    @Test fun varintsAndZigZagRoundTrip() {
        val values = listOf(0L, 1L, 127L, 128L, 300L, 16_383L, 16_384L, Int.MAX_VALUE.toLong(), Long.MAX_VALUE, 1L shl 62)
        val bw = ByteWriter(); values.forEach { bw.varint(it) }
        val signed = listOf(0L, -1L, 1L, -64L, 64L, Long.MIN_VALUE, Long.MAX_VALUE)
        signed.forEach { bw.svarint(it) }
        val r = ByteReader(bw.toByteArray())
        values.forEach { assertThat(r.varint()).isEqualTo(it) }
        signed.forEach { assertThat(r.svarint()).isEqualTo(it) }
        assertThat(r.atEnd).isTrue()
    }

    @Test fun varintGoldenVectors() {
        assertThat(ByteWriter().varint(300L).toByteArray()).isEqualTo(byteArrayOf(0xAC.toByte(), 0x02))
        assertThat(ByteWriter().svarint(-1L).toByteArray()).isEqualTo(byteArrayOf(1))
        assertThat(ByteWriter().u32(0xDEADBEEFL).u16(0x0102).toByteArray()).isEqualTo(byteArrayOf(0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte(), 1, 2))
    }

    @Test fun truncatedAndOverlongInputIsRejected() {
        val bad = listOf(byteArrayOf(0x80.toByte()), ByteArray(11) { 0xFF.toByte() }, byteArrayOf())
        for (b in bad) try { ByteReader(b).varint(); error("accepted") } catch (e: WireException) { }
        try { ByteReader(byteArrayOf(5, 1, 2)).bytes(); error("accepted") } catch (e: WireException) { }
        try { ByteReader(ByteWriter().varint(1000L).raw(ByteArray(1000)).toByteArray()).bytes(100); error("accepted") } catch (e: WireException) { }
        try { ByteReader(byteArrayOf(2, 0xC0.toByte(), 0xC0.toByte())).str(); error("accepted") } catch (e: WireException) { }
    }

    private fun events(): List<GroupEvent> {
        val blob = PhotoBlob("b1", ByteArray(32) { it.toByte() }, 1234)
        val wrap = KeyWrap(w, ByteArray(65) { 4 }, ByteArray(12) { 5 }, ByteArray(48) { 6 })
        return listOf(
            GroupEvent.Fix(w, 5, 100, 1_700_000_000_000, 501234567, 149876543, 12, 123456, 42, 150, 270, -35),
            GroupEvent.Fix(w, 6, 101, 5, -1, -2, 0, null, null, null, null),
            GroupEvent.TrackSummary(w, 7, 102, 1, 6, listOf(SummaryPoint(1000, 10, 20), SummaryPoint(900, 5, 30))),
            GroupEvent.FindMade(w, 8, 103, "uuid-1", 99, 100, 200, 15, "Fluorite", "yellow \u010d", 900, 400, 2500, 3, listOf(blob)),
            GroupEvent.FindMade(w, 9, 103, "uuid-2", 99, null, null, 15, "", "", 0, 0, null, 0, emptyList()),
            GroupEvent.FindEdited(w, 10, 104, "uuid-1", "New", null, listOf(blob)),
            GroupEvent.FindMade(w, 33, 127, "uuid-4", 99, 100, 200, 15, "Public", "", 900, 400, null, 3, emptyList(), publishable = true),
            GroupEvent.FindEdited(w, 34, 128, "uuid-4", null, null, null, publishable = false),
            GroupEvent.FindEdited(w, 35, 129, "uuid-4", "Again", "n", emptyList(), publishable = true),
            GroupEvent.FindDeleted(w, 11, 105, "uuid-1"),
            GroupEvent.AlarmRaised(w, 12, 106, 2, 55, 1, 2, 9999, AlarmKind.HOTSPOT),
            GroupEvent.AlarmCleared(w, 13, 107, 12),
            GroupEvent.SweepPlanned(w, 15, 109, SweepPlan("p1", listOf(50.1 to 14.2, 50.2 to 14.25, 50.15 to 14.3), 10, 45, 12, "k=v")),
            GroupEvent.SweepClaimed(w, 16, 110, "p1", 3, true),
            GroupEvent.SweepAccepted(w, 30, 124, "p1", false), GroupEvent.SweepPlanPart(w, 31, 125, "p9", 1, 3, ByteArray(40) { it.toByte() }),
            GroupEvent.FindMade(w, 32, 126, "uuid-3", 99, 100, 200, 15, "Photo", "", 900, 400, null, 3, listOf(PhotoBlob("aa", ByteArray(32) { 1 }, 4000, "bb", ByteArray(32) { 2 }, 3_000_000))),
            GroupEvent.DetectorInfo(w, 17, 111, "RC-110"),
            GroupEvent.ProfileChanged(w, 18, 112, "Alex", 0xFF123456.toInt(), "1.2.3", 3),
            GroupEvent.Endorsed(w, 19, 113, MemberId("ffffffffffffffffffffffffffffffff"), ByteArray(65) { 1 }, ByteArray(65) { 2 }, "Jana", -1, Role.MEMBER),
            GroupEvent.Revoked(w, 20, 114, MemberId("ffffffffffffffffffffffffffffffff"), 1, mapOf("00000000000000000000000000000001" to 55L),
                mapOf(MemberId("ffffffffffffffffffffffffffffffff") to 7L)),
            GroupEvent.RoleChanged(w, 21, 115, MemberId("ffffffffffffffffffffffffffffffff"), true, mapOf(w to 20L)),
            GroupEvent.OutingLeft(w, 24, 118, EventCodec.REASON_PAUSED),
            GroupEvent.OrganizerTransferred(w, 25, 119, MemberId("ffffffffffffffffffffffffffffffff")),
            GroupEvent.Dissolved(w, 26, 120, emptyMap()), GroupEvent.MemberLeft(w, 27, 121),
            GroupEvent.SeqSkipped(w, 28, 122, 30, 64), GroupEvent.Noop(w, 29, 123), GroupEvent.OutingJoined(w, 30, 124),
        )
    }

    @Test fun everyEventTypeRoundTrips() {
        for (e in events()) {
            val (type, payload) = EventCodec.encode(e)
            val back = EventCodec.decode(type, payload, e.writer, e.seq, e.hlcMs)
            assertThat(back).isEqualTo(e)
        }
    }

    @Test fun publishableIsOnlyInV3AndV2PayloadsReadAsNotPublishable() {
        val made = GroupEvent.FindMade(w, 8, 103, "uuid-1", 99, 100, 200, 15, "Fluorite", "", 900, 400, null, 3, emptyList(), publishable = true)
        val edit = GroupEvent.FindEdited(w, 9, 104, "uuid-1", "New", null, null, publishable = true)
        // v3: the flag survives
        val (t, p3) = EventCodec.encode(made)
        assertThat((EventCodec.decode(t, p3, w, 8, 103, version = 3) as GroupEvent.FindMade).publishable).isTrue()
        val (te, e3) = EventCodec.encode(edit)
        assertThat((EventCodec.decode(te, e3, w, 9, 104, version = 3) as GroupEvent.FindEdited).publishable).isTrue()
        // an older peer (v2) writes no flag: its finds are not publishable and its edits leave the flag as it was
        val (_, p2) = EventCodec.encode(made, version = 2)
        assertThat(p2.size).isEqualTo(p3.size - 1)
        assertThat(EventCodec.decode(t, p2, w, 8, 103, version = 2)).isEqualTo(made.copy(publishable = false))
        val (_, e2) = EventCodec.encode(edit, version = 2)
        assertThat(EventCodec.decode(te, e2, w, 9, 104, version = 2)).isEqualTo(edit.copy(publishable = null))
        // the two formats never pass for each other
        assertThat(EventCodec.decode(t, p2, w, 8, 103, version = 3)).isNull()
        assertThat(EventCodec.decode(t, p3, w, 8, 103, version = 2)).isNull()
        assertThat(EventCodec.decode(te, e3, w, 9, 104, version = 2)).isNull()
        // reserved bits of the Find flags are ignored (forward compatible), bit 0 is the flag
        val reserved = p3.copyOf().also { it[it.size - 1] = 0xFE.toByte() }
        assertThat((EventCodec.decode(t, reserved, w, 8, 103) as GroupEvent.FindMade).publishable).isFalse()
    }

    @Test fun findV3GoldenVector() {
        // the bytes of the core:fuzz seed events/find-v3-publishable.bin (type byte 12 + this payload)
        val e = GroupEvent.FindMade(w, 1, 1, "f", 5, 10, 20, 3, "n", "", 7, 2, null, 1, emptyList(), publishable = true)
        assertThat(Hex.encode(EventCodec.encode(e).second)).isEqualTo(FIND_V3_HEX)
        val edit = GroupEvent.FindEdited(w, 2, 2, "f", null, null, null, publishable = true)
        assertThat(Hex.encode(EventCodec.encode(edit).second)).isEqualTo(FIND_EDIT_V3_HEX)
    }

    @Test fun keyEventsAndCoverageRoundTrip() {
        val wrap = KeyWrap(w, ByteArray(65) { 4 }, ByteArray(12) { 5 }, ByteArray(48) { 6 })
        val ku = GroupEvent.KeyUpdated(w, 3, 9, "00000000000000000000000000000001", 4, ByteArray(8) { 1 }, listOf(wrap, wrap))
        val (t1, p1) = EventCodec.encode(ku)
        val kb = EventCodec.decode(t1, p1, w, 3, 9) as GroupEvent.KeyUpdated
        assertThat(kb.newGen).isEqualTo(4); assertThat(kb.wraps).isEqualTo(ku.wraps); assertThat(kb.keyCheck).isEqualTo(ku.keyCheck)
        val kg = GroupEvent.KeyGranted(w, 4, 9, "00000000000000000000000000000002", 2, w, wrap)
        val (t2, p2) = EventCodec.encode(kg)
        assertThat((EventCodec.decode(t2, p2, w, 4, 9) as GroupEvent.KeyGranted).wrap).isEqualTo(wrap)
        // before v5 the name and start are in the clear (stored logs of older builds still decode)
        val os = GroupEvent.OutingStarted(w, 5, 9, OutingId("00000000000000000000000000000007"), "Hřebeny", 1234, ByteArray(8), listOf(wrap))
        val (t3, p3) = EventCodec.encode(os, 4)
        val ob = EventCodec.decode(t3, p3, w, 5, 9, 4) as GroupEvent.OutingStarted
        assertThat(ob.name).isEqualTo("Hřebeny"); assertThat(ob.startMs).isEqualTo(1234); assertThat(ob.outingId).isEqualTo(os.outingId); assertThat(ob.sealedMeta).isNull()
        // v5 (group-decisions): only the sealed metadata goes on the wire; the name is not in the control-key-readable payload
        val sealed = GroupEvent.OutingStarted(w, 5, 9, os.outingId, "Hřebeny", 1234, ByteArray(8), listOf(wrap), ByteArray(60) { 9 })
        val (t5, p5) = EventCodec.encode(sealed)
        assertThat(String(p5, Charsets.ISO_8859_1)).doesNotContain("ebeny")
        val sb = EventCodec.decode(t5, p5, w, 5, 9) as GroupEvent.OutingStarted
        assertThat(sb.sealedMeta).isEqualTo(sealed.sealedMeta); assertThat(sb.name).isEmpty(); assertThat(sb.startMs).isEqualTo(0); assertThat(sb.wraps).isEqualTo(os.wraps)
        assertThat(EventCodec.decodeOutingMeta(EventCodec.encodeOutingMeta("Hřebeny", 1234))).isEqualTo("Hřebeny" to 1234L)
        // a v5 endorsement carries its writer's past
        val en = GroupEvent.Endorsed(w, 19, 113, MemberId("ffffffffffffffffffffffffffffffff"), ByteArray(65) { 1 }, ByteArray(65) { 2 }, "Jana", -1, Role.MEMBER, 55, mapOf(w to 18L))
        val (te, pe) = EventCodec.encode(en)
        val eb = EventCodec.decode(te, pe, w, 19, 113) as GroupEvent.Endorsed
        assertThat(eb.seen).isEqualTo(mapOf(w to 18L)); assertThat(eb.historyFrom).isEqualTo(55)
        val (te4, pe4) = EventCodec.encode(en, 4)
        assertThat((EventCodec.decode(te4, pe4, w, 19, 113, 4) as GroupEvent.Endorsed).seen).isNull()
        val cells = longArrayOf((21L shl 56) or (1000L shl 28) or 2000, (21L shl 56) or (1001L shl 28) or 1999, 5)
        val cv = GroupEvent.CoverageAdded(w, 6, 9, "wm-z21", 21, cells)
        val (t4, p4) = EventCodec.encode(cv)
        val cb = EventCodec.decode(t4, p4, w, 6, 9) as GroupEvent.CoverageAdded
        assertThat(cb.cells.toList()).containsExactlyElementsIn(cells.toList())
    }

    /** The core:fuzz seeds of group-decisions (`events/outing-start-v5.bin`, `endorse-v5.bin`: type byte + payload) decode as the v5 events they stand for. */
    @Test fun theV5FuzzSeedsDecode() {
        fun dec(hex: String, version: Int = EnvelopeCodec.VERSION): GroupEvent? { val b = Hex.decode(hex); return EventCodec.decode(b[0].toInt(), b.copyOfRange(1, b.size), w, 1, 1, version) }
        val os = dec(OUTING_START_V5_HEX) as GroupEvent.OutingStarted
        assertThat(os.sealedMeta!!.size).isEqualTo(40); assertThat(os.wraps).hasSize(1)
        val en = dec(ENDORSE_V5_HEX) as GroupEvent.Endorsed
        assertThat(en.historyFrom).isEqualTo(1_800_000_000_000L); assertThat(en.seen).isEqualTo(mapOf(MemberId("11111111111111111111111111111111") to 18L))
        // as an older version it does not parse (trailing bytes), as an older build would refuse it
        assertThat(dec(ENDORSE_V5_HEX, 4)).isNull()
    }

    @Test fun malformedPayloadsDecodeToNullNeverThrow() {
        val rnd = Random(7)
        val types = listOf(1, 2, 3, 4, 5, 6, 7, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 99, 77)
        repeat(3000) {
            val b = ByteArray(rnd.nextInt(80)).also(rnd::nextBytes)
            val t = types[rnd.nextInt(types.size)]
            EventCodec.decode(t, b, w, 1, 1) // must not throw
        }
        // truncations of valid events
        for (e in events()) {
            val (type, payload) = EventCodec.encode(e)
            if (payload.isEmpty()) continue
            for (cut in 0 until payload.size) assertThat(EventCodec.decode(type, payload.copyOf(cut), w, 1, 1)).isNull()
            assertThat(EventCodec.decode(type, payload + byteArrayOf(0), w, 1, 1)).isNull()
        }
        assertThat(EventCodec.decode(250, ByteArray(3), w, 1, 1)).isNull()
        assertThat(EventCodec.decode(EventType.FIX, ByteArray(Limits.MAX_PAYLOAD_BYTES + 1), w, 1, 1)).isNull()
    }

    @Test fun oversizedCollectionsAreRejected() {
        val bw = ByteWriter().str("g").varint(21).varint(Limits.MAX_CELLS + 1)
        assertThat(EventCodec.decode(EventType.COVERAGE, bw.toByteArray(), w, 1, 1)).isNull()
        val huge = ByteWriter().varint(1L).varint(2L).varint(Limits.MAX_SUMMARY_POINTS + 1)
        assertThat(EventCodec.decode(EventType.TRACK_SUMMARY, huge.toByteArray(), w, 1, 1)).isNull()
    }

    @Test fun priorities() {
        assertThat(EventType.priority(EventType.ALARM)).isEqualTo(0)
        assertThat(EventType.priority(EventType.FIND)).isEqualTo(1)
        assertThat(EventType.priority(EventType.COVERAGE)).isEqualTo(2)
        assertThat(EventType.priority(EventType.TRACK_SUMMARY)).isEqualTo(3)
        assertThat(EventType.priority(EventType.FIX)).isEqualTo(3)
        assertThat(EventType.priority(EventType.NOOP)).isEqualTo(4)
    }
}

/** Payloads of the checked-in fuzz seeds (core/fuzz GroupFuzzTestInputs/events). */
const val FIND_V3_HEX = "0166" + "0a" + "0114" + "0128" + "03" + "016e" + "00" + "0e" + "04" + "00" + "01" + "00" + "01"
const val FIND_EDIT_V3_HEX = "0166" + "08" + "01"

class CapabilitiesTest {
    @Test fun publicSharingCapabilityRoundTripsAndDefaultsOff() {
        val w = MemberId("0123456789abcdef0123456789abcdef")
        val e = GroupEvent.ProfileChanged(w, 1, 1, "A", 1, "v", Capabilities.HAS_DETECTOR or Capabilities.ALLOWS_PUBLIC_SHARING)
        val (t, p) = EventCodec.encode(e)
        val back = EventCodec.decode(t, p, w, 1, 1) as GroupEvent.ProfileChanged
        assertThat(back.capabilities and Capabilities.ALLOWS_PUBLIC_SHARING).isNotEqualTo(0)
        val m = Member(w, ByteArray(65), ByteArray(65), "A", 1, Role.MEMBER, MemberState.ACTIVE)
        assertThat(m.allowsPublicSharing).isFalse()
        assertThat(m.copy(capabilities = back.capabilities).allowsPublicSharing).isTrue()
    }
}
const val OUTING_START_V5_HEX = "0507070707070707070707070707070707080808080808080801111111111111111111111111111111110422222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222333333333333333333333333444444444444444444444444444444444444444444444444444444444444444444444444444444444444444444444444285a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a"
const val ENDORSE_V5_HEX = "02aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa04010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010402020202020202020202020202020202020202020202020202020202020202020202020202020202020202020202020202020202020202020202020202020202044a616e61ffffffff0080c0e285e368011111111111111111111111111111111112"

/** Golden vector of the self-certifying member id (the one derivation shared by Identity, the roster fold and the join protocol). */
class MemberIdDeriveTest {
    @org.junit.Test fun derivesTheFirst16BytesOfSha256OfBothPublicKeys() {
        val id = MemberId.derive(byteArrayOf(1, 2), byteArrayOf(3, 4))
        com.google.common.truth.Truth.assertThat(id.hex).isEqualTo("9f64a747e1b97f131fabb6b447296c9b")
        com.google.common.truth.Truth.assertThat(Identity(byteArrayOf(1, 2), byteArrayOf(3, 4)).memberId).isEqualTo(id)
    }
}
