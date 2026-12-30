package app.fieldtick.group

import app.fieldtick.codec.Hex
import app.fieldtick.geo.Coordinates

/** Link frame types. Frames: `[u8 type][8B tag][varint len][body]`; after authentication the body is `nonce12 || AES-GCM`. */
object FrameType {
    const val HELLO = 1
    const val AUTH = 2
    const val SUMMARY = 3
    const val BATCH = 4
    const val ACK = 5
    const val PRESENCE = 6
    const val HEARTBEAT = 7
    const val HEARTBEAT_REPLY = 8
    const val COMPACTED = 9
    const val BYE = 10
    const val BLOB_REQUEST = 11
    const val BLOB_CHUNK = 12

    const val JOIN_HELLO = 20
    const val JOIN_PAKE2 = 21
    const val JOIN_PAKE3 = 22
    const val JOIN_PAKE4 = 23
    const val JOIN_CHALLENGE = 24
    const val JOIN_REQUEST = 25
    const val JOIN_WELCOME = 26
    const val JOIN_DECLINE = 27
    const val JOIN_ERROR = 28
    /** group-orgs: the joiner stored the Welcome (sealed under the handshake key); the inviter publishes the endorsement only now. */
    const val JOIN_ACK = 29

    fun isJoin(type: Int) = type in 20..29
}

class Frame(val type: Int, val tag: GroupHint, val body: ByteArray)

object FrameCodec {
    fun encode(type: Int, tag: GroupHint, body: ByteArray): ByteArray =
        ByteWriter(body.size + 16).u8(type).raw(tag.bytes).varint(body.size).raw(body).toByteArray()

    fun decode(bytes: ByteArray, maxBytes: Int = 65_536): Frame? {
        if (bytes.size > maxBytes || bytes.size < 1 + GroupHint.SIZE + 1) return null
        return try {
            val r = ByteReader(bytes)
            val type = r.u8(); val tag = GroupHint(r.raw(GroupHint.SIZE)); val len = r.varintInt(maxBytes)
            if (len != r.remaining) return null
            Frame(type, tag, r.raw(len))
        } catch (e: WireException) { null }
    }
}

/** What a peer reports for one scope: the key generation it holds and its `have` per stream. */
class ScopeSummary(val scope: String, val gen: Int, val streams: List<StreamSummary>)
class StreamSummary(val member: MemberId, val ranges: RangeSet, val compactedBelow: Long)

class AckEntry(val stream: StreamId, val from: Long, val to: Long, val rejected: Boolean)

object Bodies {
    private const val MAX_RANGES = 64
    /** Streams per scope a summary reader accepts (more makes the whole summary unreadable, so writers cap at it too). */
    const val MAX_SUMMARY_STREAMS = Limits.MAX_ROSTER * 4

    fun summary(scopes: List<ScopeSummary>): ByteArray {
        val w = ByteWriter(); w.varint(scopes.size)
        for (s in scopes) {
            val streams = s.streams.take(MAX_SUMMARY_STREAMS)
            w.raw(Hex.decode(s.scope)).u32(s.gen).varint(streams.size)
            for (st in streams) {
                w.raw(st.member.bytes())
                val rs = st.ranges.ranges.let { if (it.size > MAX_RANGES) it.take(MAX_RANGES) else it }
                w.varint(rs.size); for (r in rs) w.varint(r.first).varint(r.last - r.first)
                w.varint(st.compactedBelow)
            }
        }
        return w.toByteArray()
    }

    /**
     * The leading [scopes] (the caller lists the control scope and the running outing first) whose encoded summary stays within
     * [maxBytes]; at least the first one. Older outings left out are not synced over the link (the usual 48 scopes of up to 8 members
     * need about 10 kB; only very fragmented logs come near the limit), which beats a frame the transport cannot carry.
     */
    fun fitSummary(scopes: List<ScopeSummary>, maxBytes: Int): List<ScopeSummary> {
        var size = 2 // the scope count varint
        var n = 0
        for (s in scopes) {
            size += summary(listOf(s)).size - 1
            if (n > 0 && size > maxBytes) break
            n++
        }
        return scopes.take(n)
    }

    fun readSummary(b: ByteArray): List<ScopeSummary>? = try {
        val r = ByteReader(b); val n = r.varintInt(128)
        List(n) {
            val scope = Hex.encode(r.raw(16)); val gen = r.u32().toInt(); val ns = r.varintInt(MAX_SUMMARY_STREAMS)
            ScopeSummary(scope, gen, List(ns) {
                val m = MemberId.of(r.raw(16)); val nr = r.varintInt(MAX_RANGES)
                var set = RangeSet.EMPTY
                repeat(nr) { val f = r.varint(); val d = r.varint(); if (f < 1 || d < 0) throw WireException("bad range"); set = set.add(f, f + d) }
                StreamSummary(m, set, r.varint())
            })
        }.also { if (!r.atEnd) return null }
    } catch (e: WireException) { null } catch (e: IllegalArgumentException) { null }

    fun batch(id: Long, envelopes: List<Envelope>): ByteArray {
        val w = ByteWriter(); w.varint(id).varint(envelopes.size); for (e in envelopes) w.bytes(e.bytes); return w.toByteArray()
    }

    class Batch(val id: Long, val items: List<ByteArray>)
    fun readBatch(b: ByteArray): Batch? = try {
        val r = ByteReader(b); val id = r.varint(); val n = r.varintInt(10_000)
        Batch(id, List(n) { r.bytes(Limits.MAX_ENVELOPE_BYTES) }).also { if (!r.atEnd) return null }
    } catch (e: WireException) { null }

    fun ack(id: Long, entries: List<AckEntry>): ByteArray {
        val w = ByteWriter(); w.varint(id).varint(entries.size)
        for (e in entries) w.raw(Hex.decode(e.stream.scope)).raw(e.stream.member.bytes()).varint(e.from).varint(e.to - e.from).u8(if (e.rejected) 1 else 0)
        return w.toByteArray()
    }

    class Ack(val id: Long, val entries: List<AckEntry>)
    fun readAck(b: ByteArray): Ack? = try {
        val r = ByteReader(b); val id = r.varint(); val n = r.varintInt(100_000)
        Ack(id, List(n) {
            val scope = Hex.encode(r.raw(16)); val m = MemberId.of(r.raw(16)); val f = r.varint(); val d = r.varint()
            if (f < 1 || d < 0) throw WireException("bad ack"); AckEntry(StreamId(scope, m), f, f + d, r.u8() == 1)
        }).also { if (!r.atEnd) return null }
    } catch (e: WireException) { null }

    fun compacted(stream: StreamId, from: Long, to: Long): ByteArray =
        ByteWriter().raw(Hex.decode(stream.scope)).raw(stream.member.bytes()).varint(from).varint(to - from).toByteArray()

    fun readCompacted(b: ByteArray): Triple<StreamId, Long, Long>? = try {
        val r = ByteReader(b); val s = StreamId(Hex.encode(r.raw(16)), MemberId.of(r.raw(16))); val f = r.varint(); val d = r.varint()
        if (f < 1 || d < 0) null else Triple(s, f, f + d)
    } catch (e: WireException) { null }

    fun blobRequest(blobId: String, offset: Long): ByteArray = ByteWriter().str(blobId).varint(offset).toByteArray()
    class BlobRequest(val blobId: String, val offset: Long)
    fun readBlobRequest(b: ByteArray): BlobRequest? = try {
        val r = ByteReader(b); val id = r.str(64); val o = r.varint()
        if (!r.atEnd || o < 0 || o > Limits.BLOB_FULL_MAX) null else BlobRequest(id, o)
    } catch (e: WireException) { null }

    /** flags: 1 = last chunk, 2 = "I do not have it" (no data). */
    fun blobChunk(blobId: String, offset: Long, flags: Int, gen: Int, sealed: ByteArray): ByteArray =
        ByteWriter(sealed.size + 80).str(blobId).varint(offset).u8(flags).u32(gen).bytes(sealed).toByteArray()
    class BlobChunk(val blobId: String, val offset: Long, val flags: Int, val gen: Int, val sealed: ByteArray)
    fun readBlobChunk(b: ByteArray): BlobChunk? = try {
        val r = ByteReader(b); val id = r.str(64); val o = r.varint(); val f = r.u8(); val g = r.u32().toInt(); val s = r.bytes(Limits.BLOB_CHUNK + 64)
        if (!r.atEnd || o < 0 || o > Limits.BLOB_FULL_MAX) null else BlobChunk(id, o, f, g, s)
    } catch (e: WireException) { null }

    /** Authentication body: member id, signature, optional endorsement envelope. */
    fun auth(me: MemberId, sig: ByteArray, endorsement: ByteArray?): ByteArray {
        val w = ByteWriter().raw(me.bytes()).raw(sig)
        if (endorsement == null) w.u8(0) else w.u8(1).bytes(endorsement)
        return w.toByteArray()
    }

    class Auth(val member: MemberId, val sig: ByteArray, val endorsement: ByteArray?)
    fun readAuth(b: ByteArray): Auth? = try {
        val r = ByteReader(b); val m = MemberId.of(r.raw(16)); val sig = r.raw(64)
        val e = if (r.u8() == 1) r.bytes(Limits.MAX_ENVELOPE_BYTES) else null
        Auth(m, sig, e).also { if (!r.atEnd) return null }
    } catch (e: WireException) { null }
}

/** Presence wire form (section 4.5): signed, encrypted under the control key, flooded with a hop limit. */
object PresenceCodec {
    private const val VERSION = 1

    class Parsed(val group: GroupId, val member: MemberId, val gen: Int, val pSeq: Long, val nonce: ByteArray, val ct: ByteArray, val aad: ByteArray, val signed: ByteArray, val sig: ByteArray)

    fun payload(p: Presence): ByteArray =
        ByteWriter().svarint(p.tMs).i32(Math.round(p.lat * 1e7).toInt()).i32(Math.round(p.lon * 1e7).toInt())
            .varint(Math.round(p.accM * 10f).coerceIn(0, 65_535))
            .optI(p.speedMps?.let { Math.round(it * 100f).toLong() }).optI(p.headingDeg?.let { Math.round(it).toLong() })
            .optI(p.doseMicroSvH?.let { Math.round(it * 1000.0) }).optI(p.batteryPct?.toLong())
            .u8((if (p.linkedDetector) 1 else 0) or (if (p.sharing == SharingState.GHOST) 2 else 0)).toByteArray()

    fun fromPayload(member: MemberId, pSeq: Long, b: ByteArray, heardMs: Long): Presence? = try {
        val r = ByteReader(b)
        val t = r.svarint(); val la = r.i32() / 1e7; val lo = r.i32() / 1e7; val acc = r.varintInt(65_535) / 10f
        val sp = r.optI()?.let { it / 100f }; val hd = r.optI()?.toFloat(); val ds = r.optI()?.let { it / 1000.0 }; val bat = r.optI()?.toInt()
        val flags = r.u8()
        if (!r.atEnd || !Coordinates.isUsable(la, lo)) null
        else Presence(member, pSeq, t, la, lo, acc, sp, hd, ds, bat, heardMs, flags and 1 != 0, if (flags and 2 != 0) SharingState.GHOST else SharingState.ON)
    } catch (e: WireException) { null }

    fun build(crypto: GroupCrypto, kdf: Kdf, group: GroupId, gen: Int, key: ByteArray, pSeq: Long, p: Presence): ByteArray {
        val me = crypto.identity().memberId
        val nonce = crypto.random(12)
        val plain = payload(p)
        val ctLen = plain.size + 16
        val head = ByteWriter().u8(VERSION).raw(group.bytes()).raw(me.bytes()).u32(gen).varint(pSeq).raw(nonce).varint(ctLen).toByteArray()
        val ct = crypto.seal(kdf.presenceKey(key, me), nonce, head, plain)
        val signed = head + ct
        return signed + crypto.sign(kdf.presenceSigned(signed))
    }

    fun parse(b: ByteArray): Parsed? = try {
        if (b.size > 2_000) null else {
            val r = ByteReader(b)
            if (r.u8() != VERSION) null else {
                val g = GroupId.of(r.raw(16)); val m = MemberId.of(r.raw(16)); val gen = r.u32().toInt(); val pSeq = r.varint(); val nonce = r.raw(12)
                val ctLen = r.varintInt(2_000); val off = r.position; val ct = r.raw(ctLen); val sig = r.raw(64)
                if (!r.atEnd) null else Parsed(g, m, gen, pSeq, nonce, ct, b.copyOfRange(0, off), b.copyOfRange(0, off + ctLen), sig)
            }
        }
    } catch (e: WireException) { null } catch (e: IllegalArgumentException) { null }

    fun open(crypto: GroupCrypto, kdf: Kdf, p: Parsed, key: ByteArray): ByteArray? = crypto.open(kdf.presenceKey(key, p.member), p.nonce, p.aad, p.ct)
}
