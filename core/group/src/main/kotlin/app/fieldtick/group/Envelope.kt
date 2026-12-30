package app.fieldtick.group

import app.fieldtick.codec.Hex

/** Parsed envelope header (no crypto done yet). */
class EnvelopeHeader(
    val version: Int, val kind: Int, val group: GroupId, val scope: String, val gen: Int, val writer: MemberId,
    val seq: Long, val type: Int, val hlcMs: Long,
    val ctOffset: Int, val ctLen: Int, val bytes: ByteArray,
) {
    /** Header bytes through `ctLen`: the AEAD additional data. */
    val aad: ByteArray get() = bytes.copyOfRange(0, ctOffset)
    val ciphertext: ByteArray get() = bytes.copyOfRange(ctOffset, ctOffset + ctLen)
    val signed: ByteArray get() = bytes.copyOfRange(0, ctOffset + ctLen)
    val signature: ByteArray get() = bytes.copyOfRange(ctOffset + ctLen, bytes.size)
    fun toEnvelope() = Envelope(group, scope, gen, writer, seq, type, hlcMs, bytes, kind)
}

object EnvelopeCodec {
    /**
     * The version this build writes. 2: photo refs with full-size part, compact sweep plans, plan parts and acceptances
     * (unreleased v1 builds are not compatible). 3: `Find` and `FindEdit` carry the find's `publishable` flag (section 15).
     * The version byte is part of the signed header (and of the AEAD data), so nobody but the writer can change it.
     * 4 (group-orgs, 16.6): several organizers (`Role`, the causal past `seen` on authority events), history sharing (`HistoryGrant`,
     * `historyFrom` in `Endorse`), key generations `epoch << 16 | tag`.
     * 5 (group-decisions, 16.6): an `OutingStart`'s name and start are sealed under the outing's own key (its id no longer includes the
     * start), and `Endorse` carries its writer's causal past (only an organizer may share history from before the admission, 16.5).
     */
    const val VERSION = 5

    /** Oldest version still read: v2 envelopes (older peers, and this phone's own log from before the update) decode with `publishable = false`. */
    const val MIN_VERSION = 2
    const val KIND_EVENT = 0
    const val KIND_KEY = 1
    private const val SIG = 64

    /** null for anything that does not parse (the caller drops it); an unknown [version] is reported via [peekVersion]. */
    fun parse(bytes: ByteArray): EnvelopeHeader? {
        if (bytes.size > Limits.MAX_ENVELOPE_BYTES || bytes.size < 1 + 1 + 16 + 16 + 4 + 16 + 1 + 1 + 1 + 1 + SIG) return null
        return try {
            val r = ByteReader(bytes)
            val v = r.u8(); if (v < MIN_VERSION || v > VERSION) return null
            val kind = r.u8(); if (kind > 1) return null
            val group = GroupId.of(r.raw(16)); val scope = Hex.encode(r.raw(16)); val gen = r.u32().toInt()
            val writer = MemberId.of(r.raw(16)); val seq = r.varint(); val type = r.u8(); val hlc = r.varint()
            val ctLen = r.varintInt(Limits.MAX_ENVELOPE_BYTES)
            val off = r.position
            if (seq < 1 || off + ctLen + SIG != bytes.size) return null
            EnvelopeHeader(v, kind, group, scope, gen, writer, seq, type, hlc, off, ctLen, bytes)
        } catch (e: WireException) { null } catch (e: IllegalArgumentException) { null }
    }

    /** Version byte if present (to relay unknown-version envelopes opaquely is not done: they are dropped). */
    fun peekVersion(bytes: ByteArray): Int? = bytes.firstOrNull()?.toInt()?.and(0xFF)

    /**
     * Builds, encrypts (kind 0) and signs an envelope. [key] is the scope key of generation [gen] (ignored for
     * key material). The caller guarantees [seq] is never used twice by this writer.
     */
    fun build(
        crypto: GroupCrypto, kdf: Kdf, group: GroupId, scope: String, gen: Int, seq: Long, type: Int, hlcMs: Long,
        payload: ByteArray, key: ByteArray?,
        /** Only tests write an older version (to play an older peer); [payload] must then be encoded for that version. */
        version: Int = VERSION,
    ): Envelope {
        require(version in MIN_VERSION..VERSION) { "unsupported envelope version" }
        val me = crypto.identity().memberId
        val kind = if (EventType.isPlain(type, version)) KIND_KEY else KIND_EVENT
        val ct = if (kind == KIND_KEY) payload else {
            requireNotNull(key) { "no key for scope" }
            val ctLen = payload.size + 16
            val aad = header(version, kind, group, scope, gen, me, seq, type, hlcMs, ctLen)
            crypto.seal(kdf.eventKey(key, me), kdf.eventNonce(seq), aad, payload)
        }
        val head = header(version, kind, group, scope, gen, me, seq, type, hlcMs, ct.size)
        val signed = head + ct
        val sig = crypto.sign(kdf.envelopeSigned(signed))
        val bytes = signed + sig
        require(bytes.size <= Limits.MAX_ENVELOPE_BYTES) { "envelope too large" }
        return Envelope(group, scope, gen, me, seq, type, hlcMs, bytes, kind)
    }

    private fun header(version: Int, kind: Int, group: GroupId, scope: String, gen: Int, writer: MemberId, seq: Long, type: Int, hlc: Long, ctLen: Int): ByteArray =
        ByteWriter(96).u8(version).u8(kind).raw(group.bytes()).raw(Hex.decode(scope)).u32(gen).raw(writer.bytes())
            .varint(seq).u8(type).varint(hlc).varint(ctLen).toByteArray()

    fun verify(crypto: GroupCrypto, kdf: Kdf, h: EnvelopeHeader, writerSignPub: ByteArray): Boolean =
        crypto.verify(writerSignPub, kdf.envelopeSigned(h.signed), h.signature)

    /** Decrypts the body (kind 0) or returns it as is (kind 1). null = authentication failure. */
    fun open(crypto: GroupCrypto, kdf: Kdf, h: EnvelopeHeader, key: ByteArray?): ByteArray? {
        if (h.kind == KIND_KEY) return h.ciphertext
        if (key == null) return null
        return crypto.open(kdf.eventKey(key, h.writer), kdf.eventNonce(h.seq), h.aad, h.ciphertext)
    }
}
