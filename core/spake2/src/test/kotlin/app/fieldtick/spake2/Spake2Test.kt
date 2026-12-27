package app.fieldtick.spake2

import app.fieldtick.spake2.Spake2.Ed25519
import com.google.common.truth.Truth.assertThat
import java.math.BigInteger
import java.security.MessageDigest
import org.junit.Test

class Spake2Test {
    private val CLIENT_NAME = "adb pair client\u0000".toByteArray()
    private val SERVER_NAME = "adb pair server\u0000".toByteArray()

    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private fun alice(random: (Int) -> ByteArray = { n -> java.security.SecureRandom().generateSeed(n) }) =
        Spake2(true, CLIENT_NAME, SERVER_NAME, random)

    private fun bob(random: (Int) -> ByteArray = { n -> java.security.SecureRandom().generateSeed(n) }) =
        Spake2(false, SERVER_NAME, CLIENT_NAME, random)

    // ---- group arithmetic, against external known answers -------------------------------------

    @Test fun rfc8032TestVector1PublicKeyFromSeed() {
        // RFC 8032 section 7.1, TEST 1: secret key -> public key.
        val seed = hex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
        val h = MessageDigest.getInstance("SHA-512").digest(seed).copyOf(32)
        h[0] = (h[0].toInt() and 248).toByte()
        h[31] = ((h[31].toInt() and 127) or 64).toByte()
        val pub = Ed25519.encode(Ed25519.multiplyBase(Spake2.leToInt(h)))
        assertThat(pub.hex()).isEqualTo("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")
    }

    @Test fun basePointEncodesAsTheStandardOne() {
        assertThat(Ed25519.encode(Ed25519.BASE).hex())
            .isEqualTo("5866666666666666666666666666666666666666666666666666666666666666")
    }

    @Test fun boringSslMAndNMatchTheirPublishedEncodingsAndAreOnTheCurve() {
        // Encodings from the comment above kSpakeMSmallPrecomp / kSpakeNSmallPrecomp in BoringSSL.
        assertThat(Ed25519.encode(Spake2.N).hex()).isEqualTo("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778")
        assertThat(Ed25519.encode(Spake2.M).hex()).isEqualTo("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e")
        val identity = Ed25519.multiply(Ed25519.BASE, Spake2.L)
        assertThat(identity.x).isEqualTo(BigInteger.ZERO)
        assertThat(identity.y).isEqualTo(BigInteger.ONE)
        // M and N are not necessarily in the prime-order subgroup (which is why BoringSSL makes the
        // password scalar and the ephemeral scalar multiples of 8); they are on the curve and
        // L * point has order dividing the cofactor.
        for (pt in listOf(Spake2.M, Spake2.N)) {
            assertThat(Ed25519.isOnCurve(pt)).isTrue()
            val torsion = Ed25519.multiply(Ed25519.multiply(pt, Spake2.L), BigInteger.valueOf(8))
            assertThat(torsion.x).isEqualTo(BigInteger.ZERO)
            assertThat(torsion.y).isEqualTo(BigInteger.ONE)
        }
    }

    /**
     * Nothing up the sleeve: M and N are what BoringSSL's generator (comment above `kSpakeMSmallPrecomp`) yields: SHA-256 of the
     * seed string, re-hashed until the 32 bytes decode as a point (RFC 8032 decoding). Both decode on the first try.
     */
    @Test fun mAndNAreTheHashToPointOfBoringSslsSeedStrings() {
        for ((seed, expected) in listOf("edwards25519 point generation seed (M)" to Spake2.M, "edwards25519 point generation seed (N)" to Spake2.N)) {
            var v = MessageDigest.getInstance("SHA-256").digest(seed.toByteArray())
            var pt = Ed25519.decode(v)
            var tries = 1
            while (pt == null && tries < 100) { v = MessageDigest.getInstance("SHA-256").digest(v); pt = Ed25519.decode(v); tries++ }
            assertThat(pt!!.x).isEqualTo(expected.x)
            assertThat(pt.y).isEqualTo(expected.y)
            assertThat(tries).isEqualTo(1)
        }
    }

    /**
     * M and N carry a small-order component (unlike RFC 9382, which puts them in the prime-order subgroup), so the "password scalar
     * hack" is load-bearing: only a multiple-of-8 scalar makes `pw * M` land in the prime-order subgroup, whatever the password.
     */
    @Test fun mAndNHaveATorsionPartThatThePasswordScalarClears() {
        fun isIdentity(p: Ed25519.Point) = p.x == BigInteger.ZERO && p.y == BigInteger.ONE
        for (pt in listOf(Spake2.M, Spake2.N)) {
            assertThat(isIdentity(Ed25519.multiply(pt, Spake2.L))).isFalse()
            for (pw in listOf("123456", "0000AAAA", "ZZZZ9999", "")) {
                var scalar = Spake2.leToInt(MessageDigest.getInstance("SHA-512").digest(pw.toByteArray())).mod(Spake2.L)
                var order = Spake2.L
                for (bit in 0..2) { if (scalar.testBit(bit)) scalar += order; order = order.shiftLeft(1) }
                assertThat(isIdentity(Ed25519.multiply(Ed25519.multiply(pt, scalar), Spake2.L))).isTrue()
            }
        }
    }

    /** Fuzz-style: random 32-byte peer messages never throw and never repeat the honest key. */
    @Test fun randomPeerMessagesNeverThrow() {
        val rnd = java.util.Random(7)
        repeat(200) {
            val a = alice { n -> ByteArray(n).also(rnd::nextBytes) }
            a.generateMessage("pw".toByteArray())
            val junk = ByteArray(32).also(rnd::nextBytes)
            a.processMessage(junk) // null or a key; must not throw
            assertThat(a.processMessage(junk)).isNull() // a second call is out of order
        }
    }

    @Test fun decodeInvertsEncodeAndRejectsOffCurveBytes() {
        for (pt in listOf(Spake2.M, Spake2.N, Ed25519.multiplyBase(BigInteger.valueOf(123456789)))) {
            val back = Ed25519.decode(Ed25519.encode(pt))!!
            assertThat(back.x).isEqualTo(pt.x)
            assertThat(back.y).isEqualTo(pt.y)
        }
        // y = 2 is not the y coordinate of any curve point.
        assertThat(Ed25519.decode(ByteArray(32).also { it[0] = 2 })).isNull()
    }

    // ---- protocol -----------------------------------------------------------------------------

    @Test fun clientAndServerAgreeOnA64ByteKey() {
        repeat(5) {
            val a = alice()
            val b = bob()
            val pw = "123456".toByteArray()
            val ma = a.generateMessage(pw)
            val mb = b.generateMessage(pw)
            assertThat(ma).hasLength(32)
            assertThat(ma).isNotEqualTo(mb)
            val ka = a.processMessage(mb)!!
            val kb = b.processMessage(ma)!!
            assertThat(ka).hasLength(64)
            assertThat(ka).isEqualTo(kb)
        }
    }

    @Test fun wrongPasswordGivesDifferentKeys() {
        val a = alice()
        val b = bob()
        val ma = a.generateMessage("123456".toByteArray())
        val mb = b.generateMessage("123457".toByteArray())
        assertThat(a.processMessage(mb)).isNotEqualTo(b.processMessage(ma))
    }

    @Test fun wrongNamesGiveDifferentKeys() {
        val a = alice()
        val b = Spake2(false, "other".toByteArray(), CLIENT_NAME)
        val ma = a.generateMessage("pw".toByteArray())
        val mb = b.generateMessage("pw".toByteArray())
        assertThat(a.processMessage(mb)).isNotEqualTo(b.processMessage(ma))
    }

    @Test fun corruptedMessagesNeverYieldAMatchingKey() {
        for (bit in 0 until 256 step 7) {
            val a = alice()
            val b = bob()
            val ma = a.generateMessage("pw".toByteArray())
            val mb = b.generateMessage("pw".toByteArray())
            val bad = ma.copyOf().also { it[bit / 8] = (it[bit / 8].toInt() xor (1 shl (bit % 8))).toByte() }
            val ka = a.processMessage(mb)
            val kb = b.processMessage(bad)
            if (ka != null && kb != null) assertThat(ka).isNotEqualTo(kb)
        }
    }

    /**
     * Round-2 review, verified-low: like BoringSSL's `x25519_ge_frombytes_vartime`, decode reduces y mod p, so the non-canonical
     * encoding of y + p is accepted (RFC 8032 section 5.1.3 would reject y >= p), and small-order points such as the identity are not
     * refused. Harmless here: the raw message bytes enter the transcript hash, the ephemeral scalar is a multiple of 8 (small-order
     * parts vanish), and a peer fed such a message never shares a key with an honest peer; the group join confirms keys before use.
     */
    @Test fun nonCanonicalAndSmallOrderMessagesNeverMatchAnHonestKey() {
        val identity = ByteArray(32).also { it[0] = 1 }
        val p = Ed25519.P
        val nonCanonical = Spake2.intToLe32(BigInteger.ONE + p)
        for (enc in listOf(identity, nonCanonical)) {
            val pt = Ed25519.decode(enc)!!
            assertThat(pt.x).isEqualTo(BigInteger.ZERO); assertThat(pt.y).isEqualTo(BigInteger.ONE)
        }
        val a = alice(); val b = bob()
        val ma = a.generateMessage("pw".toByteArray()); b.generateMessage("pw".toByteArray())
        val kb = b.processMessage(ma)!!
        for (enc in listOf(identity, nonCanonical)) {
            val a2 = alice(); a2.generateMessage("pw".toByteArray())
            assertThat(a2.processMessage(enc)).isNotEqualTo(kb)
        }
    }

    @Test fun malformedAndOutOfOrderCallsAreRejected() {
        val a = alice()
        assertThat(a.processMessage(ByteArray(32))).isNull() // before generateMessage
        a.generateMessage("pw".toByteArray())
        assertThat(a.processMessage(ByteArray(31))).isNull()
        assertThat(a.processMessage(ByteArray(33))).isNull()
    }

    /**
     * Regression vector: fixed "random" private seeds, so every byte of both messages and the key is
     * pinned. NOTE: BoringSSL ships no fixed vectors; these values were produced by this code and cross-checked
     * against a separate Python implementation of the same BoringSSL algorithm, so it
     * guards against accidental change, not against a misreading of BoringSSL; the group arithmetic,
     * M/N and framing above are checked against external values.
     */
    @Test fun deterministicRegressionVector() {
        val a = alice { n -> ByteArray(n) { (it + 1).toByte() } }
        val b = bob { n -> ByteArray(n) { (0xA0 + it).toByte() } }
        val pw = "123456".toByteArray()
        val ma = a.generateMessage(pw)
        val mb = b.generateMessage(pw)
        val ka = a.processMessage(mb)!!
        assertThat(ka).isEqualTo(b.processMessage(ma)!!)
        assertThat(ma.hex()).isEqualTo(EXPECTED_ALICE)
        assertThat(mb.hex()).isEqualTo(EXPECTED_BOB)
        assertThat(ka.hex()).isEqualTo(EXPECTED_KEY)
    }

    private companion object {
        const val EXPECTED_ALICE = "950ec4a2329addab36f0254719a24be86919b1cf68df68d910a3ea590ff599d4"
        const val EXPECTED_BOB = "3b70b81a0b690423104b2ccd50510c45e9e3ff04e38e3a969982d96336b372ce"
        const val EXPECTED_KEY = "f7eb082e0d715d8f54f7a6b2b0cb11a994224a74463cf7fd71644546b2738b6ba7d974cfe1d21d48efd09e6543afde48953f6a079e2c50736c5e12d65436ae69"
    }
}
