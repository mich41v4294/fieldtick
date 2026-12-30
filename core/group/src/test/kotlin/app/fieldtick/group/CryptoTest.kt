package app.fieldtick.group

import app.fieldtick.codec.Hex
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CryptoTest {
    private fun hex(s: String) = Hex.decode(s.replace(" ", ""))

    @Test fun hkdfRfc5869TestCase1() {
        val okm = Hkdf.derive(hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"), hex("000102030405060708090a0b0c"), hex("f0f1f2f3f4f5f6f7f8f9"), 42)
        assertThat(Hex.encode(okm)).isEqualTo("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865")
    }

    @Test fun hkdfRfc5869TestCase3EmptySaltAndInfo() {
        val okm = Hkdf.derive(hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"), ByteArray(0), ByteArray(0), 42)
        assertThat(Hex.encode(okm)).isEqualTo("8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8")
    }

    private val a = JdkGroupCrypto(1); private val b = JdkGroupCrypto(2)

    @Test fun identityIsSelfCertifying() {
        val id = a.identity()
        assertThat(id.signPub).hasLength(65); assertThat(id.agreePub).hasLength(65)
        assertThat(id.memberId).isEqualTo(RosterFold.memberIdOf(id.signPub, id.agreePub))
        assertThat(id.memberId).isNotEqualTo(b.identity().memberId)
        assertThat(a.identity().memberId).isEqualTo(id.memberId)
    }

    @Test fun signatureVerifiesAndEveryBitFlipFails() {
        val data = ByteArray(100) { it.toByte() }
        val sig = a.sign(data)
        assertThat(sig).hasLength(64)
        assertThat(b.verify(a.identity().signPub, data, sig)).isTrue()
        assertThat(b.verify(b.identity().signPub, data, sig)).isFalse()
        for (i in listOf(0, 1, 50, 99)) assertThat(b.verify(a.identity().signPub, data.copyOf().also { it[i] = (it[i] + 1).toByte() }, sig)).isFalse()
        for (i in listOf(0, 31, 32, 63)) assertThat(b.verify(a.identity().signPub, data, sig.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() })).isFalse()
        assertThat(b.verify(a.identity().signPub, data, sig.copyOf(63))).isFalse()
        assertThat(b.verify(ByteArray(65), data, sig)).isFalse()
    }

    @Test fun derAndRawSignaturesConvertBothWays() {
        repeat(50) {
            val raw = a.sign(ByteArray(8) { it.toByte() })
            assertThat(P256.derToRaw(P256.rawToDer(raw))).isEqualTo(raw)
        }
        val small = ByteArray(64).also { it[31] = 1; it[63] = 2 }
        assertThat(P256.derToRaw(P256.rawToDer(small))).isEqualTo(small)
    }

    @Test fun publicKeyParsingRejectsOffCurveAndMalformedPoints() {
        val pub = a.identity().agreePub
        assertThat(P256.decode(pub)).isNotNull()
        assertThat(P256.encode(P256.decode(pub)!!)).isEqualTo(pub)
        assertThat(P256.decode(pub.copyOf().also { it[64] = (it[64] + 1).toByte() })).isNull()
        assertThat(P256.decode(pub.copyOf(64))).isNull()
        assertThat(P256.decode(pub.copyOf().also { it[0] = 2 })).isNull()
        assertThat(P256.decode(ByteArray(65).also { it[0] = 4 })).isNull()
        try { a.agree(ByteArray(65)); error("accepted") } catch (e: IllegalArgumentException) { }
    }

    @Test fun ecdhIsSymmetricForIdentityAndEphemeralKeys() {
        assertThat(a.agree(b.identity().agreePub)).isEqualTo(b.agree(a.identity().agreePub))
        val e = a.ephemeral()
        assertThat(e.agree(b.identity().agreePub)).isEqualTo(b.agree(e.pub))
    }

    @Test fun gcmSealOpenAndTamper() {
        val key = ByteArray(32) { 1 }; val nonce = ByteArray(12) { 2 }; val aad = byteArrayOf(9, 9)
        val ct = a.seal(key, nonce, aad, "secret".toByteArray())
        assertThat(ct).hasLength(6 + 16)
        assertThat(String(b.open(key, nonce, aad, ct)!!)).isEqualTo("secret")
        for (i in ct.indices) assertThat(b.open(key, nonce, aad, ct.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() })).isNull()
        assertThat(b.open(key, nonce, byteArrayOf(9), ct)).isNull()
        assertThat(b.open(key, ByteArray(12) { 3 }, aad, ct)).isNull()
        assertThat(b.open(ByteArray(32) { 5 }, nonce, aad, ct)).isNull()
        assertThat(b.open(key, nonce, aad, ByteArray(5))).isNull()
    }

    @Test fun nonceAuditCatchesReuse() {
        val audit = NonceAuditCrypto(JdkGroupCrypto(3))
        val key = ByteArray(32) { 1 }
        audit.seal(key, Kdf(audit).eventNonce(1), ByteArray(0), ByteArray(1))
        audit.seal(key, Kdf(audit).eventNonce(2), ByteArray(0), ByteArray(1))
        audit.seal(ByteArray(32) { 2 }, Kdf(audit).eventNonce(1), ByteArray(0), ByteArray(1))
        try { audit.seal(key, Kdf(audit).eventNonce(1), ByteArray(0), ByteArray(1)); error("reuse not detected") } catch (e: IllegalStateException) { }
    }

    @Test fun keyScheduleSeparatesPurposesAndWrapsRoundTrip() {
        val kdf = Kdf(a)
        val k = ByteArray(32) { 9 }; val m = a.identity().memberId; val m2 = b.identity().memberId
        val keys = listOf(kdf.eventKey(k, m), kdf.eventKey(k, m2), kdf.presenceKey(k, m), kdf.blobKey(k))
        assertThat(keys.map { Hex.encode(it) }.toSet()).hasSize(4)
        assertThat(kdf.eventNonce(5)).isEqualTo(byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 5))
        assertThat(kdf.hint(k, 7)).isNotEqualTo(kdf.hint(k, 8))
        assertThat(kdf.hint(k, 7)).isEqualTo(kdf.hint(k, 7))
        assertThat(kdf.hint(k, 7)).isNotEqualTo(kdf.joinHint(k, 7))
        assertThat(kdf.memberHint(k, m, 1)).isNotEqualTo(kdf.memberHint(k, m, 2))
        val gScope = "00000000000000000000000000000001"
        val recipient = Member(m2, b.identity().signPub, b.identity().agreePub, "B", 0, Role.MEMBER, MemberState.ACTIVE)
        val wrap = kdf.wrap(k, gScope, 3, recipient)
        assertThat(Kdf(b).unwrap(wrap, gScope, 3)).isEqualTo(k)
        assertThat(Kdf(b).unwrap(wrap, gScope, 4)).isNull()
        assertThat(Kdf(b).unwrap(wrap, "00000000000000000000000000000002", 3)).isNull()
        assertThat(Kdf(a).unwrap(wrap, gScope, 3)).isNull() // not addressed to a
        assertThat(kdf.keyCheck(k)).isEqualTo(kdf.keyCheck(k.copyOf()))
        assertThat(kdf.keyCheck(k)).isNotEqualTo(kdf.keyCheck(ByteArray(32)))
    }
}
