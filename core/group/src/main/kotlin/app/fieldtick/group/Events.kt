package app.fieldtick.group

import app.fieldtick.codec.Hex

/** Event type numbers on the wire (section 4.3). */
object EventType {
    const val PROFILE = 1
    const val ENDORSE = 2
    const val REVOKE = 3
    const val KEY_UPDATE = 4
    const val OUTING_START = 5
    const val OUTING_LEAVE = 6
    const val MEMBERSHIP = 7        // subtype: 0 OrganizerTransfer, 1 Dissolve, 2 Leave
    const val FIX = 10
    const val TRACK_SUMMARY = 11
    const val FIND = 12
    const val FIND_EDIT = 13
    const val FIND_DELETE = 14
    const val ALARM = 15
    const val ALARM_CLEAR = 16
    const val COVERAGE = 17
    const val SWEEP_PLAN = 18
    const val SWEEP_CLAIM = 19
    const val DETECTOR_INFO = 20
    const val SEQ_SKIP = 21
    const val KEY_GRANT = 22
    const val SWEEP_ACCEPT = 23
    const val SWEEP_PART = 24
    /** Round-1 fix: "I take part in this outing" (empty payload). Lets the others count me for discovery duty (3.6) before I write anything. */
    const val OUTING_JOIN = 25
    /** group-orgs (v4): promote a member to organizer or demote an organizer (16.1); an authority event with a causal past (16.2). */
    const val ROLE = 26
    /** group-orgs (v4): keys and metadata of earlier outings for a new member, sealed to it (history sharing, 16.5). Key material. */
    const val HISTORY_GRANT = 27
    const val NOOP = 99

    /** Priority class: 0 control / alarms, 1 finds, 2 coverage and plans, 3 positions, 4 the rest (section 4.4). */
    fun priority(type: Int): Int = when (type) {
        ENDORSE, REVOKE, KEY_UPDATE, OUTING_START, MEMBERSHIP, SEQ_SKIP, KEY_GRANT, ALARM, ROLE, HISTORY_GRANT -> 0
        PROFILE, OUTING_LEAVE, OUTING_JOIN, FIND, FIND_EDIT, FIND_DELETE -> 1
        ALARM_CLEAR, COVERAGE, SWEEP_PLAN, SWEEP_CLAIM, SWEEP_ACCEPT, SWEEP_PART -> 2
        TRACK_SUMMARY, FIX, DETECTOR_INFO -> 3
        else -> 4
    }

    /** Types of priority 0..2 (control, alarms, finds, coverage, plans): what a peer always gets before any position. */
    val HIGH_PRIORITY_TYPES: Set<Int> = setOf(PROFILE, ENDORSE, REVOKE, KEY_UPDATE, OUTING_START, OUTING_LEAVE, OUTING_JOIN, MEMBERSHIP, FIND, FIND_EDIT, FIND_DELETE,
        ALARM, ALARM_CLEAR, COVERAGE, SWEEP_PLAN, SWEEP_CLAIM, SWEEP_ACCEPT, SWEEP_PART, SEQ_SKIP, KEY_GRANT, ROLE, HISTORY_GRANT)

    /** Events whose body is not encrypted under the group key (the old key is compromised by definition). */
    fun isKeyMaterial(type: Int): Boolean = type == KEY_UPDATE || type == KEY_GRANT || type == HISTORY_GRANT

    /**
     * Written in the clear (envelope kind 1, signed only) in envelope [version]: key material, and from v4 the authority events
     * `Role`, `Revoke`, membership (leave, dissolve) and `SeqSkip` (group-orgs, 16.2: a declared hole must be readable by every member,
     * or a member that lacks that key generation could never complete the writer's log prefix). Every member can read them under any key generation, so
     * no phone ever waits for a key to judge who may act (an authority event's past must be readable to be complete). They hold only
     * roster facts every member sees anyway (who, which role, cutoffs).
     */
    fun isPlain(type: Int, version: Int): Boolean = isKeyMaterial(type) || (version >= 4 && (type == ROLE || type == REVOKE || type == MEMBERSHIP || type == SEQ_SKIP)) ||
        // group-decisions (v5): endorsements too, so a member admitted after a rotation reads a re-admission written under an older key
        // (its roster would otherwise keep the member gone while every other phone has it back)
        (version >= 5 && type == ENDORSE)

    /** Types only an organizer may write (judged against the event's own past, 16.2); a writer that never was one is parked. */
    fun organizerOnly(type: Int): Boolean = type == REVOKE || type == KEY_UPDATE || type == ROLE
}

/** One key wrapped to one member: ECDH with a fresh ephemeral key, HKDF, AES-GCM (section 2.4). */
class KeyWrap(val member: MemberId, val ephPub: ByteArray, val nonce: ByteArray, val sealed: ByteArray) {
    override fun equals(other: Any?) = other is KeyWrap && member == other.member && ephPub.contentEquals(other.ephPub) &&
        nonce.contentEquals(other.nonce) && sealed.contentEquals(other.sealed)
    override fun hashCode() = member.hashCode()
}

/** Decoded, verified event. */
sealed interface GroupEvent {
    val writer: MemberId
    val seq: Long
    val hlcMs: Long

    data class Fix(
        override val writer: MemberId, override val seq: Long, override val hlcMs: Long,
        val tMs: Long, val latE7: Int, val lonE7: Int, val accDm: Int, val doseNSvH: Long?, val cps: Long?,
        val speedCmS: Int?, val headingDeg: Int?, val altDm: Int? = null,
    ) : GroupEvent

    data class TrackSummary(
        override val writer: MemberId, override val seq: Long, override val hlcMs: Long,
        val fromSeq: Long, val toSeq: Long, val points: List<SummaryPoint>,
    ) : GroupEvent

    data class FindMade(
        override val writer: MemberId, override val seq: Long, override val hlcMs: Long,
        val findUuid: String, val tMs: Long, val latE7: Int?, val lonE7: Int?, val accDm: Int,
        val name: String, val note: String, val peakDoseNSvH: Long, val peakCps: Long, val ratioMilli: Int?, val band: Int,
        val photoBlobs: List<PhotoBlob>,
        /**
         * The writer marked the find Public: others may pass it on to public destinations (if the writer also allows public sharing
         * in the profile). Signed with the event; false for v2 envelopes, which predate the field (section 15).
         */
        val publishable: Boolean = false,
    ) : GroupEvent

    /** Changed fields only (null = unchanged). [publishable] null = unchanged (always null in v2 envelopes). */
    data class FindEdited(
        override val writer: MemberId, override val seq: Long, override val hlcMs: Long,
        val findUuid: String, val name: String?, val note: String?, val photoBlobs: List<PhotoBlob>?,
        val publishable: Boolean? = null,
    ) : GroupEvent

    data class FindDeleted(
        override val writer: MemberId, override val seq: Long, override val hlcMs: Long, val findUuid: String,
    ) : GroupEvent

    data class AlarmRaised(
        override val writer: MemberId, override val seq: Long, override val hlcMs: Long,
        val level: Int, val tMs: Long, val latE7: Int?, val lonE7: Int?, val doseNSvH: Long, val kind: AlarmKind,
    ) : GroupEvent

    data class AlarmCleared(
        override val writer: MemberId, override val seq: Long, override val hlcMs: Long, val refSeq: Long,
    ) : GroupEvent

    class CoverageAdded(
        override val writer: MemberId, override val seq: Long, override val hlcMs: Long,
        val gridId: String, val z: Int, val cells: LongArray,
    ) : GroupEvent

    data class SweepPlanned(
        override val writer: MemberId, override val seq: Long, override val hlcMs: Long, val plan: SweepPlan,
    ) : GroupEvent

    /** One chunk of a plan too large for a single event; the plan is adopted when all [count] parts of ([writer], [planId]) are present. */
    class SweepPlanPart(
        override val writer: MemberId, override val seq: Long, override val hlcMs: Long,
        val planId: String, val index: Int, val count: Int, val chunk: ByteArray,
    ) : GroupEvent {
        override fun equals(other: Any?) = other is SweepPlanPart && writer == other.writer && seq == other.seq && planId == other.planId &&
            index == other.index && count == other.count && chunk.contentEquals(other.chunk)
        override fun hashCode() = (writer.hashCode() * 31 + seq.toInt()) * 31 + index
    }

    /** Consent to (or refusal of) a proposed plan; the latest answer of a member counts. */
    data class SweepAccepted(
        override val writer: MemberId, override val seq: Long, override val hlcMs: Long, val planId: String, val accept: Boolean,
    ) : GroupEvent

    data class SweepClaimed(
        override val writer: MemberId, override val seq: Long, override val hlcMs: Long,
        val planId: String, val line: Int, val claim: Boolean,
    ) : GroupEvent

    data class DetectorInfo(
        override val writer: MemberId, override val seq: Long, override val hlcMs: Long, val model: String,
    ) : GroupEvent

    data class ProfileChanged(
        override val writer: MemberId, override val seq: Long, override val hlcMs: Long,
        val name: String, val colourArgb: Int, val appVersion: String, val capabilities: Int,
    ) : GroupEvent

    /**
     * [historyFrom] (v4): the subject may read outings that ran at or after this wall time of the writer (16.5); null before v4.
     * [seen] (v5, group-decisions): the writer's causal past, as on authority events (16.2). Only an organizer may share history from
     * before the admission: a window that reaches back counts only when the writer was an organizer in that past (16.5).
     */
    data class Endorsed(
        override val writer: MemberId, override val seq: Long, override val hlcMs: Long,
        val subject: MemberId, val signPub: ByteArray, val agreePub: ByteArray, val name: String, val colourArgb: Int, val role: Role,
        val historyFrom: Long? = null, val seen: Map<MemberId, Long>? = null,
    ) : GroupEvent {
        override fun equals(other: Any?) = other is Endorsed && writer == other.writer && seq == other.seq && subject == other.subject
        override fun hashCode() = writer.hashCode() * 31 + seq.toInt()
    }

    /**
     * [seen] (v4, every authority event, 16.2): per member, the highest seq up to which the writer held that member's control log without
     * a gap when it wrote the event: the event's causal past. null for events written before v4 (judged by the old single-organizer rule).
     */
    data class Revoked(
        override val writer: MemberId, override val seq: Long, override val hlcMs: Long,
        val subject: MemberId, val reason: Int, val cutoffs: Map<String, Long>, val seen: Map<MemberId, Long>? = null,
    ) : GroupEvent

    /** Promote ([organizer] true) or demote [subject] (group-orgs, 16.1). [seen] as for [Revoked]. */
    data class RoleChanged(
        override val writer: MemberId, override val seq: Long, override val hlcMs: Long,
        val subject: MemberId, val organizer: Boolean, val seen: Map<MemberId, Long>,
    ) : GroupEvent

    /** Earlier outings' keys and metadata for [subject] (16.5): [sealed] opens only with the subject's agree key. */
    class HistoryGranted(
        override val writer: MemberId, override val seq: Long, override val hlcMs: Long,
        val subject: MemberId, val ephPub: ByteArray, val nonce: ByteArray, val sealed: ByteArray,
    ) : GroupEvent

    class KeyUpdated(
        override val writer: MemberId, override val seq: Long, override val hlcMs: Long,
        val scope: String, val newGen: Int, val keyCheck: ByteArray, val wraps: List<KeyWrap>, val seen: Map<MemberId, Long>? = null,
    ) : GroupEvent

    class KeyGranted(
        override val writer: MemberId, override val seq: Long, override val hlcMs: Long,
        val scope: String, val gen: Int, val subject: MemberId, val wrap: KeyWrap,
    ) : GroupEvent

    /**
     * [sealedMeta] (v5, group-decisions): `nonce12 || AES-GCM(outingMetaKey(gen-0 key), name, start)`. The control key no longer reads
     * an outing's name or start; only holders of that outing's key do. While it is not opened ([GroupEngine] needs the outing key),
     * [name] is empty and [startMs] 0 and must not be used. null for events written before v5 (name and start in the clear).
     */
    class OutingStarted(
        override val writer: MemberId, override val seq: Long, override val hlcMs: Long,
        val outingId: OutingId, val name: String, val startMs: Long, val keyCheck: ByteArray, val wraps: List<KeyWrap>,
        val sealedMeta: ByteArray? = null,
    ) : GroupEvent

    data class OutingLeft(
        override val writer: MemberId, override val seq: Long, override val hlcMs: Long, val reason: Int,
    ) : GroupEvent

    data class OutingJoined(override val writer: MemberId, override val seq: Long, override val hlcMs: Long) : GroupEvent

    data class OrganizerTransferred(
        override val writer: MemberId, override val seq: Long, override val hlcMs: Long, val newOrganizer: MemberId,
    ) : GroupEvent

    data class Dissolved(override val writer: MemberId, override val seq: Long, override val hlcMs: Long, val seen: Map<MemberId, Long>? = null) : GroupEvent
    data class MemberLeft(override val writer: MemberId, override val seq: Long, override val hlcMs: Long) : GroupEvent

    data class SeqSkipped(
        override val writer: MemberId, override val seq: Long, override val hlcMs: Long, val from: Long, val to: Long,
    ) : GroupEvent

    data class Noop(override val writer: MemberId, override val seq: Long, override val hlcMs: Long) : GroupEvent

    data class Unknown(override val writer: MemberId, override val seq: Long, override val hlcMs: Long, val type: Int) : GroupEvent
}

data class SummaryPoint(val tMs: Long, val latE7: Int, val lonE7: Int)

/** Payload codec (binary, varint, integers scaled). [decode] returns null for malformed payloads (kept as Unknown). */
object EventCodec {
    const val REASON_DONE = 0
    const val REASON_PAUSED = 1
    /** group-orgs (16.1): an organizer ended the outing for everyone. */
    const val REASON_ENDED = 2

    /** `FindEdit` flag bits (which fields follow). */
    private const val EDIT_NAME = 1
    private const val EDIT_NOTE = 2
    private const val EDIT_PHOTOS = 4
    /** v3: a `publishable` bool follows the photos. */
    private const val EDIT_PUBLISHABLE = 8

    /** `Find` (v3) trailing flags byte: bit 0 publishable; the other bits are reserved (written 0, ignored on read). */
    private const val FIND_PUBLISHABLE = 1

    /**
     * Returns `type to payload` in the format of envelope [version] (the current one, except in tests that play an older peer:
     * v2 has no `publishable` field, so it is left out).
     */
    fun encode(e: GroupEvent, version: Int = EnvelopeCodec.VERSION): Pair<Int, ByteArray> {
        val w = ByteWriter()
        val type: Int = when (e) {
            is GroupEvent.Fix -> {
                w.svarint(e.tMs).i32(e.latE7).i32(e.lonE7).varint(e.accDm).optI(e.doseNSvH).optI(e.cps)
                    .optI(e.speedCmS?.toLong()).optI(e.headingDeg?.toLong()).optI(e.altDm?.toLong()); EventType.FIX
            }
            is GroupEvent.TrackSummary -> {
                w.varint(e.fromSeq).varint(e.toSeq).varint(e.points.size)
                var t = 0L; var la = 0; var lo = 0
                for (p in e.points) { w.svarint(p.tMs - t).svarint((p.latE7 - la).toLong()).svarint((p.lonE7 - lo).toLong()); t = p.tMs; la = p.latE7; lo = p.lonE7 }
                EventType.TRACK_SUMMARY
            }
            is GroupEvent.FindMade -> {
                w.str(e.findUuid).svarint(e.tMs).optI(e.latE7?.toLong()).optI(e.lonE7?.toLong()).varint(e.accDm)
                    .str(e.name).str(e.note).svarint(e.peakDoseNSvH).svarint(e.peakCps).optI(e.ratioMilli?.toLong()).varint(e.band)
                blobs(w, e.photoBlobs)
                if (version >= 3) w.u8(if (e.publishable) FIND_PUBLISHABLE else 0)
                EventType.FIND
            }
            is GroupEvent.FindEdited -> {
                val pub = e.publishable.takeIf { version >= 3 }
                w.str(e.findUuid)
                w.u8((if (e.name != null) EDIT_NAME else 0) or (if (e.note != null) EDIT_NOTE else 0) or (if (e.photoBlobs != null) EDIT_PHOTOS else 0) or
                    (if (pub != null) EDIT_PUBLISHABLE else 0))
                e.name?.let { w.str(it) }; e.note?.let { w.str(it) }; e.photoBlobs?.let { blobs(w, it) }; pub?.let { w.bool(it) }; EventType.FIND_EDIT
            }
            is GroupEvent.FindDeleted -> { w.str(e.findUuid); EventType.FIND_DELETE }
            is GroupEvent.AlarmRaised -> {
                w.varint(e.level).svarint(e.tMs).optI(e.latE7?.toLong()).optI(e.lonE7?.toLong()).svarint(e.doseNSvH).u8(e.kind.ordinal); EventType.ALARM
            }
            is GroupEvent.AlarmCleared -> { w.varint(e.refSeq); EventType.ALARM_CLEAR }
            is GroupEvent.CoverageAdded -> {
                w.str(e.gridId).varint(e.z).varint(e.cells.size)
                val sorted = e.cells.sortedArray(); var prev = 0L
                for (c in sorted) { w.varint(c - prev); prev = c }
                EventType.COVERAGE
            }
            is GroupEvent.SweepPlanned -> {
                val b = SweepPlanWire.encode(e.plan)
                require(b.size <= SweepPlanWire.PART_BYTES) { "plan needs several parts" }
                w.bytes(b); EventType.SWEEP_PLAN
            }
            is GroupEvent.SweepPlanPart -> { w.str(e.planId).varint(e.index).varint(e.count).bytes(e.chunk); EventType.SWEEP_PART }
            is GroupEvent.SweepAccepted -> { w.str(e.planId).bool(e.accept); EventType.SWEEP_ACCEPT }
            is GroupEvent.SweepClaimed -> { w.str(e.planId).varint(e.line).bool(e.claim); EventType.SWEEP_CLAIM }
            is GroupEvent.DetectorInfo -> { w.str(e.model); EventType.DETECTOR_INFO }
            is GroupEvent.ProfileChanged -> { w.str(e.name).i32(e.colourArgb).str(e.appVersion).varint(e.capabilities); EventType.PROFILE }
            is GroupEvent.Endorsed -> {
                w.raw(e.subject.bytes()).raw(e.signPub).raw(e.agreePub).str(e.name).i32(e.colourArgb).u8(e.role.ordinal)
                if (version >= 4) w.svarint(e.historyFrom ?: -1L)
                if (version >= 5) seen(w, e.seen.orEmpty())
                EventType.ENDORSE
            }
            is GroupEvent.Revoked -> {
                w.raw(e.subject.bytes()).varint(e.reason).varint(e.cutoffs.size)
                for ((s, c) in e.cutoffs.toSortedMap()) w.raw(Hex.decode(s)).varint(c)
                if (version >= 4) seen(w, e.seen.orEmpty())
                EventType.REVOKE
            }
            is GroupEvent.RoleChanged -> { w.raw(e.subject.bytes()).bool(e.organizer); seen(w, e.seen); EventType.ROLE }
            is GroupEvent.HistoryGranted -> { w.raw(e.subject.bytes()).raw(e.ephPub).raw(e.nonce).bytes(e.sealed); EventType.HISTORY_GRANT }
            is GroupEvent.KeyUpdated -> {
                w.raw(Hex.decode(e.scope)).varint(e.newGen).raw(e.keyCheck); wraps(w, e.wraps)
                if (version >= 4) seen(w, e.seen.orEmpty())
                EventType.KEY_UPDATE
            }
            is GroupEvent.KeyGranted -> {
                w.raw(Hex.decode(e.scope)).varint(e.gen).raw(e.subject.bytes()); wrap(w, e.wrap); EventType.KEY_GRANT
            }
            is GroupEvent.OutingStarted -> {
                if (version >= 5) {
                    // group-decisions: name and start only inside the meta sealed under the outing's own key
                    val meta = requireNotNull(e.sealedMeta) { "v5 outing start without sealed metadata" }
                    w.raw(e.outingId.bytes()).raw(e.keyCheck); wraps(w, e.wraps); w.bytes(meta)
                } else {
                    w.raw(e.outingId.bytes()).str(e.name).svarint(e.startMs).raw(e.keyCheck); wraps(w, e.wraps)
                }
                EventType.OUTING_START
            }
            is GroupEvent.OutingLeft -> { w.u8(e.reason); EventType.OUTING_LEAVE }
            is GroupEvent.OutingJoined -> EventType.OUTING_JOIN
            is GroupEvent.OrganizerTransferred -> { w.u8(0).raw(e.newOrganizer.bytes()); EventType.MEMBERSHIP }
            is GroupEvent.Dissolved -> { w.u8(1); if (version >= 4) seen(w, e.seen.orEmpty()); EventType.MEMBERSHIP }
            is GroupEvent.MemberLeft -> { w.u8(2); EventType.MEMBERSHIP }
            is GroupEvent.SeqSkipped -> { w.varint(e.from).varint(e.to); EventType.SEQ_SKIP }
            is GroupEvent.Noop -> { EventType.NOOP }
            is GroupEvent.Unknown -> throw IllegalArgumentException("cannot encode Unknown")
        }
        return type to w.toByteArray()
    }

    /** [version] is the envelope's (from the signed header): it says which fields the payload has. */
    fun decode(type: Int, payload: ByteArray, writer: MemberId, seq: Long, hlc: Long, version: Int = EnvelopeCodec.VERSION): GroupEvent? {
        if (payload.size > Limits.MAX_PAYLOAD_BYTES) return null
        return try {
            val r = ByteReader(payload)
            val e: GroupEvent = when (type) {
                EventType.FIX -> GroupEvent.Fix(writer, seq, hlc, r.svarint(), r.i32(), r.i32(), r.varintInt(65_535), r.optI(), r.optI(),
                    r.optI()?.toInt(), r.optI()?.toInt(), r.optI()?.toInt())
                EventType.TRACK_SUMMARY -> {
                    val from = r.varint(); val to = r.varint(); val n = r.varintInt(Limits.MAX_SUMMARY_POINTS)
                    var t = 0L; var la = 0; var lo = 0
                    val pts = ArrayList<SummaryPoint>(n)
                    repeat(n) { t += r.svarint(); la += r.svarint().toInt(); lo += r.svarint().toInt(); pts += SummaryPoint(t, la, lo) }
                    if (to < from) return null
                    GroupEvent.TrackSummary(writer, seq, hlc, from, to, pts)
                }
                EventType.FIND -> GroupEvent.FindMade(writer, seq, hlc, r.str(64), r.svarint(), r.optI()?.toInt(), r.optI()?.toInt(), r.varintInt(65_535),
                    NameSanitizer.clean(r.str(Limits.MAX_FIND_NAME), 120), NameSanitizer.cleanText(r.str(Limits.MAX_NOTE)), r.svarint(), r.svarint(), r.optI()?.toInt(), r.varintInt(255), readBlobs(r),
                    // v2 (older peers) has no flags: not publishable
                    publishable = version >= 3 && r.u8() and FIND_PUBLISHABLE != 0)
                EventType.FIND_EDIT -> {
                    val id = r.str(64); val flags = r.u8()
                    GroupEvent.FindEdited(writer, seq, hlc, id,
                        if (flags and EDIT_NAME != 0) NameSanitizer.clean(r.str(Limits.MAX_FIND_NAME), 120) else null,
                        if (flags and EDIT_NOTE != 0) NameSanitizer.cleanText(r.str(Limits.MAX_NOTE)) else null,
                        if (flags and EDIT_PHOTOS != 0) readBlobs(r) else null,
                        // the bit means nothing in v2: an edit from an older peer leaves the flag as it was
                        if (version >= 3 && flags and EDIT_PUBLISHABLE != 0) r.bool() else null)
                }
                EventType.FIND_DELETE -> GroupEvent.FindDeleted(writer, seq, hlc, r.str(64))
                EventType.ALARM -> {
                    val lvl = r.varintInt(16); val t = r.svarint(); val la = r.optI()?.toInt(); val lo = r.optI()?.toInt(); val d = r.svarint()
                    val k = AlarmKind.entries.getOrNull(r.u8()) ?: return null
                    GroupEvent.AlarmRaised(writer, seq, hlc, lvl, t, la, lo, d, k)
                }
                EventType.ALARM_CLEAR -> GroupEvent.AlarmCleared(writer, seq, hlc, r.varint())
                EventType.COVERAGE -> {
                    val grid = r.str(32); val z = r.varintInt(30); val n = r.varintInt(Limits.MAX_CELLS)
                    var prev = 0L; val cells = LongArray(n) { prev += r.varint(); prev }
                    GroupEvent.CoverageAdded(writer, seq, hlc, grid, z, cells)
                }
                EventType.SWEEP_PLAN -> {
                    val plan = SweepPlanWire.decode(r.bytes(SweepPlanWire.PART_BYTES)) ?: return null
                    GroupEvent.SweepPlanned(writer, seq, hlc, plan)
                }
                EventType.SWEEP_PART -> {
                    val id = r.str(64); val idx = r.varintInt(SweepPlanWire.MAX_PARTS); val count = r.varintInt(SweepPlanWire.MAX_PARTS)
                    if (count < 1 || idx >= count) return null
                    GroupEvent.SweepPlanPart(writer, seq, hlc, id, idx, count, r.bytes(SweepPlanWire.PART_BYTES))
                }
                EventType.SWEEP_ACCEPT -> GroupEvent.SweepAccepted(writer, seq, hlc, r.str(64), r.bool())
                EventType.SWEEP_CLAIM -> GroupEvent.SweepClaimed(writer, seq, hlc, r.str(64), r.varintInt(100_000), r.bool())
                EventType.DETECTOR_INFO -> GroupEvent.DetectorInfo(writer, seq, hlc, NameSanitizer.clean(r.str(Limits.MAX_NAME), 24))
                EventType.PROFILE -> GroupEvent.ProfileChanged(writer, seq, hlc, NameSanitizer.clean(r.str(Limits.MAX_NAME), 24, "?"), r.i32(), NameSanitizer.clean(r.str(32), 16), r.varintInt())
                EventType.ENDORSE -> {
                    val subj = MemberId.of(r.raw(16)); val sp = r.raw(65); val ap = r.raw(65)
                    val name = NameSanitizer.clean(r.str(Limits.MAX_NAME), 24, "?"); val colour = r.i32(); val role = Role.entries.getOrNull(r.u8()) ?: return null
                    val from = if (version >= 4) r.svarint().takeIf { it >= 0 } else null
                    GroupEvent.Endorsed(writer, seq, hlc, subj, sp, ap, name, colour, role, from, if (version >= 5) readSeen(r) else null)
                }
                EventType.REVOKE -> {
                    val subj = MemberId.of(r.raw(16)); val reason = r.varintInt(255); val n = r.varintInt(Limits.MAX_ROSTER * 64)
                    val cut = LinkedHashMap<String, Long>(); repeat(n) { cut[Hex.encode(r.raw(16))] = r.varint() }
                    GroupEvent.Revoked(writer, seq, hlc, subj, reason, cut, if (version >= 4) readSeen(r) else null)
                }
                EventType.ROLE -> GroupEvent.RoleChanged(writer, seq, hlc, MemberId.of(r.raw(16)), r.bool(), readSeen(r))
                EventType.HISTORY_GRANT -> GroupEvent.HistoryGranted(writer, seq, hlc, MemberId.of(r.raw(16)), r.raw(65), r.raw(12), r.bytes(Limits.MAX_PAYLOAD_BYTES))
                // v4: key generations are `epoch << 16 | writer tag` (16.3), far above the old 2^20 bound
                EventType.KEY_UPDATE -> GroupEvent.KeyUpdated(writer, seq, hlc, Hex.encode(r.raw(16)), r.varintInt(MAX_GEN), r.raw(8), readWraps(r), if (version >= 4) readSeen(r) else null)
                EventType.KEY_GRANT -> GroupEvent.KeyGranted(writer, seq, hlc, Hex.encode(r.raw(16)), r.varintInt(MAX_GEN), MemberId.of(r.raw(16)), readWrap(r))
                EventType.OUTING_START -> if (version >= 5) {
                    val id = OutingId.of(r.raw(16)); val kc = r.raw(8); val ws = readWraps(r); val meta = r.bytes(MAX_SEALED_META)
                    if (meta.size < 12 + 16) return null
                    GroupEvent.OutingStarted(writer, seq, hlc, id, "", 0L, kc, ws, meta)
                } else GroupEvent.OutingStarted(writer, seq, hlc, OutingId.of(r.raw(16)), NameSanitizer.clean(r.str(Limits.MAX_NAME), 24, "Outing"), r.svarint(), r.raw(8), readWraps(r))
                EventType.OUTING_LEAVE -> GroupEvent.OutingLeft(writer, seq, hlc, r.u8())
                EventType.OUTING_JOIN -> GroupEvent.OutingJoined(writer, seq, hlc)
                EventType.MEMBERSHIP -> when (r.u8()) {
                    0 -> GroupEvent.OrganizerTransferred(writer, seq, hlc, MemberId.of(r.raw(16)))
                    1 -> GroupEvent.Dissolved(writer, seq, hlc, if (version >= 4) readSeen(r) else null)
                    2 -> GroupEvent.MemberLeft(writer, seq, hlc)
                    else -> return null
                }
                EventType.SEQ_SKIP -> {
                    val f = r.varint(); val t = r.varint()
                    if (t < f || f < 1 || t - f > 1_000_000) return null
                    GroupEvent.SeqSkipped(writer, seq, hlc, f, t)
                }
                EventType.NOOP -> GroupEvent.Noop(writer, seq, hlc)
                else -> return null
            }
            if (type != EventType.NOOP && !r.atEnd) return null
            e
        } catch (ex: WireException) {
            null
        } catch (ex: IllegalArgumentException) {
            null
        }
    }

    private fun blobs(w: ByteWriter, l: List<PhotoBlob>) {
        require(l.size <= Limits.MAX_PHOTOS)
        w.varint(l.size)
        for (b in l) {
            w.str(b.blobId).raw(b.sha256).varint(b.size)
            if (b.fullBlobId != null && b.fullSha256 != null) w.u8(1).str(b.fullBlobId).raw(b.fullSha256).varint(b.fullSize) else w.u8(0)
        }
    }
    private fun readBlobs(r: ByteReader): List<PhotoBlob> {
        val n = r.varintInt(Limits.MAX_PHOTOS)
        return List(n) {
            val id = r.str(64); val sha = r.raw(32); val size = r.varintInt(Limits.BLOB_THUMB_MAX)
            when (r.u8()) {
                0 -> PhotoBlob(id, sha, size)
                1 -> PhotoBlob(id, sha, size, r.str(64), r.raw(32), r.varintInt(Limits.BLOB_FULL_MAX))
                else -> throw WireException("bad photo ref")
            }
        }
    }
    /** Upper bound of an outing's sealed metadata (nonce, a name of [Limits.MAX_NAME] bytes, the start, the tag). */
    const val MAX_SEALED_META = 12 + Limits.MAX_NAME + 16 + 16

    /** Plaintext of an outing's sealed metadata (v5): name, start. */
    fun encodeOutingMeta(name: String, startMs: Long): ByteArray = ByteWriter().str(name).svarint(startMs).toByteArray()

    /** (name, start) of opened outing metadata; null when it does not parse. */
    fun decodeOutingMeta(plain: ByteArray): Pair<String, Long>? = try {
        val r = ByteReader(plain)
        val name = NameSanitizer.clean(r.str(Limits.MAX_NAME), 24, "Outing"); val start = r.svarint()
        if (r.atEnd) name to start else null
    } catch (_: WireException) { null } catch (_: IllegalArgumentException) { null }

    /** Highest key generation on the wire (generations are `epoch << 16 | tag`, kept positive). */
    const val MAX_GEN = Int.MAX_VALUE

    private fun seen(w: ByteWriter, m: Map<MemberId, Long>) {
        require(m.size <= Limits.MAX_SEEN)
        w.varint(m.size); for ((id, s) in m.toSortedMap(compareBy { it.hex })) w.raw(id.bytes()).varint(s)
    }
    private fun readSeen(r: ByteReader): Map<MemberId, Long> {
        val n = r.varintInt(Limits.MAX_SEEN); val out = LinkedHashMap<MemberId, Long>()
        repeat(n) { out[MemberId.of(r.raw(16))] = r.varint() }
        return out
    }

    fun wrap(w: ByteWriter, k: KeyWrap) { w.raw(k.member.bytes()).raw(k.ephPub).raw(k.nonce).raw(k.sealed) }
    private fun wraps(w: ByteWriter, l: List<KeyWrap>) { require(l.size <= Limits.MAX_WRAPS); w.varint(l.size); for (k in l) wrap(w, k) }
    fun readWrap(r: ByteReader) = KeyWrap(MemberId.of(r.raw(16)), r.raw(65), r.raw(12), r.raw(48))
    private fun readWraps(r: ByteReader): List<KeyWrap> { val n = r.varintInt(Limits.MAX_WRAPS); return List(n) { readWrap(r) } }
}
