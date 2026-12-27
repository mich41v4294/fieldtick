package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class EnvelopeTest {
    private val a = JdkGroupCrypto(11); private val b = JdkGroupCrypto(12)
    private val kdf = Kdf(a)
    private val group = GroupId("00000000000000000000000000000001")
    private val key = ByteArray(32) { (it * 3).toByte() }

    private fun build(seq: Long = 7, type: Int = EventType.FIX, payload: ByteArray = ByteArray(28) { 5 }) =
        EnvelopeCodec.build(a, kdf, group, group.hex, 2, seq, type, 123456, payload, key)

    @Test fun buildParseVerifyOpenRoundTrip() {
        val env = build()
        val h = EnvelopeCodec.parse(env.bytes)!!
        assertThat(h.group).isEqualTo(group); assertThat(h.scope).isEqualTo(group.hex); assertThat(h.gen).isEqualTo(2)
        assertThat(h.writer).isEqualTo(a.identity().memberId); assertThat(h.seq).isEqualTo(7L); assertThat(h.type).isEqualTo(EventType.FIX)
        assertThat(h.hlcMs).isEqualTo(123456L)
        assertThat(EnvelopeCodec.verify(b, Kdf(b), h, a.identity().signPub)).isTrue()
        assertThat(EnvelopeCodec.verify(b, Kdf(b), h, b.identity().signPub)).isFalse()
        assertThat(EnvelopeCodec.open(b, Kdf(b), h, key)).isEqualTo(ByteArray(28) { 5 })
        assertThat(EnvelopeCodec.open(b, Kdf(b), h, ByteArray(32))).isNull()
        assertThat(env.bytes.size).isLessThan(28 + 16 + 160)
    }

    @Test fun everySingleByteFlipIsRejectedByParseSignatureOrDecryption() {
        val env = build()
        for (i in env.bytes.indices) {
            val bad = env.bytes.copyOf().also { it[i] = (it[i].toInt() xor 0x40).toByte() }
            val h = EnvelopeCodec.parse(bad) ?: continue
            val sigOk = EnvelopeCodec.verify(b, Kdf(b), h, a.identity().signPub)
            val opened = if (sigOk) EnvelopeCodec.open(b, Kdf(b), h, key) else null
            assertThat(sigOk && opened != null).isFalse()
        }
    }

    @Test fun headerFieldsAreBoundIntoTheCiphertext() {
        // replaying the ciphertext under another seq / scope / writer fails authentication even with a valid signature
        val env = build(seq = 7)
        val h = EnvelopeCodec.parse(env.bytes)!!
        val other = build(seq = 8)
        val ho = EnvelopeCodec.parse(other.bytes)!!
        assertThat(h.ciphertext).isNotEqualTo(ho.ciphertext)
        val nonce8 = kdf.eventNonce(8)
        assertThat(a.open(kdf.eventKey(key, h.writer), nonce8, h.aad, h.ciphertext)).isNull()
        assertThat(a.open(kdf.eventKey(key, MemberId("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")), kdf.eventNonce(7), h.aad, h.ciphertext)).isNull()
    }

    @Test fun keyMaterialIsNotGroupKeyEncrypted() {
        val payload = ByteArray(40) { 1 }
        val env = EnvelopeCodec.build(a, kdf, group, group.hex, 0, 1, EventType.KEY_UPDATE, 1, payload, null)
        val h = EnvelopeCodec.parse(env.bytes)!!
        assertThat(h.kind).isEqualTo(EnvelopeCodec.KIND_KEY)
        assertThat(EnvelopeCodec.open(b, Kdf(b), h, null)).isEqualTo(payload)
        assertThat(EnvelopeCodec.verify(b, Kdf(b), h, a.identity().signPub)).isTrue()
    }

    @Test fun garbageAndOversizedInputNeverParse() {
        val rnd = java.util.Random(1)
        repeat(2000) { assertThat(EnvelopeCodec.parse(ByteArray(rnd.nextInt(300)).also(rnd::nextBytes))).isNull() }
        assertThat(EnvelopeCodec.parse(ByteArray(Limits.MAX_ENVELOPE_BYTES + 1))).isNull()
        val env = build()
        assertThat(EnvelopeCodec.parse(env.bytes.copyOf(env.bytes.size - 1))).isNull()
        assertThat(EnvelopeCodec.parse(env.bytes + byteArrayOf(0))).isNull()
        assertThat(EnvelopeCodec.parse(env.bytes.copyOf().also { it[0] = (EnvelopeCodec.VERSION + 1).toByte() })).isNull() // unknown version
        assertThat(EnvelopeCodec.parse(env.bytes.copyOf().also { it[0] = 1 })).isNull() // too old
    }

    @Test fun oversizedPayloadIsRefusedAtBuild() {
        try { build(payload = ByteArray(Limits.MAX_ENVELOPE_BYTES)); error("built") } catch (e: IllegalArgumentException) { }
    }
}
