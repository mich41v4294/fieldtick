package app.fieldtick.group

import app.fieldtick.codec.Hex
import com.google.common.truth.Truth.assertThat
import java.math.BigInteger
import org.junit.Test

/**
 * Round-2 checks of the primitives against their standards (complements CryptoTest / CryptoReviewTest):
 * RFC 5869 appendix A.2, the ECDSA verification rules of SEC 1 v2 section 4.1.4 / FIPS 186-5 (r and s in [1, n-1]) plus this
 * protocol's low-S rule, and the public-key validation of SEC 1 v2 section 3.2.2.1 / NIST SP 800-56A r3 section 5.6.2.3.4 (no
 * infinity, coordinates in [0, p-1], on the curve; P-256 has cofactor 1, so no subgroup check is needed). The invalid cases follow
 * the Wycheproof `ecdsa_secp256r1_sha256` and `ecdh_secp256r1` categories (r/s = 0, r/s >= n, high S, invalid and off-curve points).
 */
class CryptoStandardsR2Test {
    private fun hex(s: String) = Hex.decode(s.replace(" ", ""))
    private val p = BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16)

    @Test fun hkdfRfc5869TestCase2LongInputs() {
        val okm = Hkdf.derive(ByteArray(0x50) { it.toByte() }, ByteArray(0x50) { (0x60 + it).toByte() }, ByteArray(0x50) { (0xb0 + it).toByte() }, 82)
        assertThat(Hex.encode(okm)).isEqualTo(
            "b11e398dc80327a1c8e7f78c596a49344f012eda2d4efad8a050cc4c19afa97c59045a99cac7827271cb41c65e590e09da3275600c2f09b8367793a9aca3db71cc30c58179ec3e87c14c01d5c1f3434f1d87",
        )
    }

    @Test fun hkdfRefusesLengthsOutsideRfc5869Bounds() {
        for (len in listOf(0, 255 * 32 + 1)) assertThat(runCatching { Hkdf.derive(ByteArray(32), ByteArray(0), ByteArray(0), len) }.isFailure).isTrue()
    }

    @Test fun ecdsaRejectsOutOfRangeAndHighSSignatures() {
        val c = JcaGroupCrypto(SoftwareIdentityKeys())
        val msg = "ft".toByteArray()
        val good = c.sign(msg)
        assertThat(c.verify(c.identity().signPub, msg, good)).isTrue()
        fun raw(r: BigInteger, s: BigInteger) = ByteArray(64).also { out ->
            fun put(v: BigInteger, off: Int) { val b = v.toByteArray().let { if (it.size > 32) it.copyOfRange(it.size - 32, it.size) else it }; System.arraycopy(b, 0, out, off + 32 - b.size, b.size) }
            put(r, 0); put(s, 32)
        }
        val r = BigInteger(1, good.copyOfRange(0, 32)); val s = BigInteger(1, good.copyOfRange(32, 64)); val n = P256.order
        val bad = listOf(
            raw(BigInteger.ZERO, s), raw(r, BigInteger.ZERO), // r or s = 0
            raw(r.add(n), s).takeIf { r.add(n).bitLength() <= 256 } ?: raw(n, s), // r >= n
            raw(r, n), // s = n
            raw(r, n.subtract(s)), // the high-S twin (valid ECDSA, refused by this protocol)
            good.copyOf(63), good + byteArrayOf(0), // wrong length
        )
        for (b in bad) assertThat(c.verify(c.identity().signPub, msg, b)).isFalse()
    }

    @Test fun publicKeyValidationFollowsSec1() {
        val good = JcaGroupCrypto(SoftwareIdentityKeys()).identity().agreePub
        assertThat(P256.decode(good)).isNotNull()
        fun point(x: BigInteger, y: BigInteger) = ByteArray(65).also { out ->
            out[0] = 4
            fun put(v: BigInteger, off: Int) { val b = v.toByteArray().let { if (it.size > 32) it.copyOfRange(it.size - 32, it.size) else it }; System.arraycopy(b, 0, out, off + 32 - b.size, b.size) }
            put(x, 1); put(y, 33)
        }
        val x = BigInteger(1, good.copyOfRange(1, 33)); val y = BigInteger(1, good.copyOfRange(33, 65))
        val invalid = listOf(
            byteArrayOf(0), // the point at infinity (SEC 1 2.3.3)
            ByteArray(65), // (0, 0) with the uncompressed prefix: not on the curve
            byteArrayOf(2) + good.copyOfRange(1, 33), byteArrayOf(3) + good.copyOfRange(1, 33), // compressed forms are not accepted
            point(x, y.add(BigInteger.ONE)), // off the curve
            point(x.add(p), y).takeIf { x.add(p).bitLength() <= 256 } ?: point(p, y), // x >= p
            point(x, p.subtract(y).add(p).takeIf { it.bitLength() <= 256 } ?: p), // y >= p (p - y + p is congruent to -y)
            good.copyOf(64), good + byteArrayOf(0),
        )
        for (b in invalid) assertThat(P256.decode(b)).isNull()
        // the negated point is a valid public key; ECDH with any invalid point is refused before the key agreement runs
        assertThat(P256.decode(point(x, p.subtract(y)))).isNotNull()
        val c = JcaGroupCrypto(SoftwareIdentityKeys())
        for (b in invalid) assertThat(runCatching { c.ephemeral().agree(b) }.isFailure).isTrue()
    }

    /** Outing ids are bound to their starter (round 2): the same key check and start under another member id gives another id. */
    @Test fun outingIdsAreBoundToTheirStarter() {
        val kdf = Kdf(JcaGroupCrypto(SoftwareIdentityKeys()))
        val g = GroupId("0123456789abcdef0123456789abcdef")
        val kc = ByteArray(8) { 1 }
        val a = kdf.outingId(g, MemberId("00000000000000000000000000000001"), kc, 1_000)
        assertThat(kdf.outingId(g, MemberId("00000000000000000000000000000001"), kc, 1_000)).isEqualTo(a)
        assertThat(kdf.outingId(g, MemberId("00000000000000000000000000000002"), kc, 1_000)).isNotEqualTo(a)
        assertThat(kdf.outingId(g, MemberId("00000000000000000000000000000001"), ByteArray(8) { 2 }, 1_000)).isNotEqualTo(a)
        assertThat(kdf.outingId(g, MemberId("00000000000000000000000000000001"), kc, 1_001)).isNotEqualTo(a)
    }
}
