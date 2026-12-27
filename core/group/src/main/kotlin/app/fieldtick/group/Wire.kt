package app.fieldtick.group

import java.io.ByteArrayOutputStream

class WireException(message: String) : Exception(message)

/** Hard limits of the wire format (section 4.1/4.6): anything larger is rejected before it is parsed further. */
object Limits {
    const val MAX_ENVELOPE_BYTES = 32_000
    const val MAX_PAYLOAD_BYTES = 30_000
    const val MAX_NAME = 24 * 4          // bytes (utf-8) of a member / group / outing name
    const val MAX_FIND_NAME = 120 * 4
    const val MAX_NOTE = 2_000 * 2
    const val MAX_CELLS = 4_096
    const val MAX_POLY = 500
    const val MAX_SUMMARY_POINTS = 2_000
    const val MAX_WRAPS = 32
    const val MAX_PHOTOS = 4
    const val MAX_STR = 4_000
    const val MAX_ROSTER = 16
    /** Members listed in an authority event's causal past (`seen`, 16.2): everybody this phone has a control log of, bounded. */
    const val MAX_SEEN = 256

    /**
     * Rejected rows (no payload) a store keeps per stream. Past it a store forgets further rejections: a member who signs ever
     * new seqs past a cap or cutoff cannot grow a peer's table without limit (honest peers never serve rejected rows, so a
     * forgotten one is only offered again by its own writer).
     */
    const val MAX_REJECTED_PER_STREAM = 4_096
    const val MAX_GROUP_MEMBERS = 8
    const val MAX_WELCOME_OUTINGS = 8
    /** Scopes one summary lists (control + the newest outings): the frame and the reader's limits must always hold. */
    const val MAX_SUMMARY_SCOPES = 48
    const val MAX_FIX_PER_MEMBER = 50_000
    const val MAX_FINDS_PER_MEMBER = 5_000
    const val MAX_COVERAGE_EVENTS_PER_MEMBER = 10_000
    const val MAX_SWEEP_EVENTS_PER_MEMBER = 600
    const val MAX_ALARMS_PER_MEMBER = 2_000
    const val MAX_NOOP_PER_MEMBER = 100
    // C3 (security round 1): per member, per scope, per type; far above what an honest phone writes
    const val MAX_FIND_EDITS_PER_MEMBER = 5_000
    const val MAX_FIND_DELETES_PER_MEMBER = 5_000
    const val MAX_OUTING_MARKS_PER_MEMBER = 500
    const val MAX_PROFILE_PER_MEMBER = 2_000
    const val MAX_ROSTER_EVENTS_PER_MEMBER = 1_000
    const val MAX_KEY_EVENTS_PER_MEMBER = 5_000
    const val MAX_SEQ_SKIPS_PER_MEMBER = 100_000
    const val MAX_UNKNOWN_PER_MEMBER = 500
    const val PARK_MAX_ENVELOPES = 1_000
    const val PARK_MAX_BYTES = 5_000_000
    const val BLOB_MAX_PER_OUTING = 20L * 1024 * 1024
    const val BLOB_THUMB_MAX = 64 * 1024
    const val BLOB_FULL_MAX = 8 * 1024 * 1024
    const val BLOB_CHUNK = 24_000
}

class ByteWriter(initial: Int = 64) {
    private val out = ByteArrayOutputStream(initial)

    fun u8(v: Int): ByteWriter { out.write(v and 0xFF); return this }
    fun u16(v: Int): ByteWriter { u8(v ushr 8); u8(v); return this }
    fun u32(v: Long): ByteWriter { u8((v ushr 24).toInt()); u8((v ushr 16).toInt()); u8((v ushr 8).toInt()); u8(v.toInt()); return this }
    fun u32(v: Int): ByteWriter = u32(v.toLong() and 0xFFFFFFFFL)
    fun u64(v: Long): ByteWriter { for (s in 56 downTo 0 step 8) u8((v ushr s).toInt()); return this }
    fun i32(v: Int): ByteWriter = u32(v)
    fun bool(v: Boolean): ByteWriter = u8(if (v) 1 else 0)

    /** Unsigned LEB128, at most 10 bytes. */
    fun varint(v: Long): ByteWriter {
        var x = v
        while ((x and 0x7FL.inv()) != 0L) { u8(((x and 0x7F) or 0x80).toInt()); x = x ushr 7 }
        u8(x.toInt())
        return this
    }
    fun varint(v: Int): ByteWriter = varint(v.toLong() and 0xFFFFFFFFL)

    /** Zig-zag signed varint. */
    fun svarint(v: Long): ByteWriter = varint((v shl 1) xor (v shr 63))

    fun raw(b: ByteArray): ByteWriter { out.write(b, 0, b.size); return this }
    fun raw(b: ByteArray, off: Int, len: Int): ByteWriter { out.write(b, off, len); return this }
    fun bytes(b: ByteArray): ByteWriter { varint(b.size); return raw(b) }
    fun str(s: String): ByteWriter = bytes(s.toByteArray(Charsets.UTF_8))
    fun optI(v: Long?): ByteWriter { if (v == null) u8(0) else { u8(1); svarint(v) }; return this }

    val size: Int get() = out.size()
    fun toByteArray(): ByteArray = out.toByteArray()
}

class ByteReader(private val b: ByteArray, private var pos: Int = 0, private val end: Int = b.size) {
    val remaining: Int get() = end - pos
    val position: Int get() = pos
    val atEnd: Boolean get() = pos >= end

    private fun need(n: Int) { if (n < 0 || n > end - pos) throw WireException("truncated") }

    fun u8(): Int { need(1); return b[pos++].toInt() and 0xFF }
    fun u16(): Int = (u8() shl 8) or u8()
    fun u32(): Long = (u8().toLong() shl 24) or (u8().toLong() shl 16) or (u8().toLong() shl 8) or u8().toLong()
    fun u64(): Long { var v = 0L; repeat(8) { v = (v shl 8) or u8().toLong() }; return v }
    fun i32(): Int = u32().toInt()
    fun bool(): Boolean = when (u8()) { 0 -> false; 1 -> true; else -> throw WireException("bad bool") }

    fun varint(): Long {
        var shift = 0; var v = 0L
        while (true) {
            val x = u8()
            if (shift == 63 && x > 1) throw WireException("varint overflow")
            v = v or ((x and 0x7F).toLong() shl shift)
            if (x and 0x80 == 0) return v
            shift += 7
            if (shift > 63) throw WireException("varint too long")
        }
    }
    fun varintInt(max: Int = Int.MAX_VALUE): Int { val v = varint(); if (v < 0 || v > max) throw WireException("value out of range"); return v.toInt() }
    fun svarint(): Long { val v = varint(); return (v ushr 1) xor -(v and 1) }

    fun raw(n: Int): ByteArray { need(n); val r = b.copyOfRange(pos, pos + n); pos += n; return r }
    fun bytes(max: Int = Limits.MAX_STR): ByteArray { val n = varintInt(max); return raw(n) }
    fun str(maxBytes: Int = Limits.MAX_STR): String {
        val raw = bytes(maxBytes)
        val dec = Charsets.UTF_8.newDecoder()
        return try { dec.decode(java.nio.ByteBuffer.wrap(raw)).toString() } catch (e: java.nio.charset.CharacterCodingException) { throw WireException("bad utf-8") }
    }
    fun optI(): Long? = when (u8()) { 0 -> null; 1 -> svarint(); else -> throw WireException("bad optional") }
    fun rest(): ByteArray = raw(remaining)
    fun skip(n: Int) { need(n); pos += n }
}
