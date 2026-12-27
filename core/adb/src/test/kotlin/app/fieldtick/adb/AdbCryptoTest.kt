package app.fieldtick.adb

import com.google.common.truth.Truth.assertThat
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import org.junit.Test

/**
 * The adb key format (what adbd stores in adb_keys and compares against the TLS client
 * certificate) and token signing — the properties adbd's own parser relies on.
 */
class AdbCryptoTest {

    private fun keyPair(): java.security.KeyPair =
        KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private fun words(bytes: ByteArray, offset: Int, count: Int): List<BigInteger> =
        (0 until count).map { i ->
            val word = ByteBuffer.wrap(bytes, offset + i * 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            BigInteger.valueOf(word.toLong() and 0xFFFFFFFFL)
        }

    @Test fun structHasThePinnedLayout() {
        val pair = keyPair()
        val publicKey = pair.public as RSAPublicKey
        val struct = AdbCrypto.adbPublicKeyStruct(publicKey)
        assertThat(struct.size).isEqualTo(524)

        val buffer = ByteBuffer.wrap(struct).order(ByteOrder.LITTLE_ENDIAN)
        assertThat(buffer.int).isEqualTo(64) // len, in uint32 words

        // n0inv: stored negated; (-stored) * (n mod 2^32) == 1 (mod 2^32).
        val n0invStored = buffer.int.toLong() and 0xFFFFFFFFL
        val r32 = BigInteger.ONE.shiftLeft(32)
        val nMod = publicKey.modulus.mod(r32)
        val product = BigInteger.valueOf(n0invStored).negate().mod(r32).multiply(nMod).mod(r32)
        assertThat(product).isEqualTo(BigInteger.ONE)

        // n: the modulus as 64 little-endian words.
        var n = BigInteger.ZERO
        for (word in words(struct, 8, 64).asReversed()) n = n.shiftLeft(32).or(word)
        assertThat(n).isEqualTo(publicKey.modulus)

        // rr: R^2 mod n with R = 2^2048.
        var rr = BigInteger.ZERO
        for (word in words(struct, 8 + 256, 64).asReversed()) rr = rr.shiftLeft(32).or(word)
        val bigR = BigInteger.ONE.shiftLeft(2048)
        assertThat(rr).isEqualTo(bigR.modPow(BigInteger.valueOf(2), publicKey.modulus))

        assertThat(buffer.getInt(520)).isEqualTo(65537) // exponent
    }

    @Test fun formattedKeyIsBase64PlusName() {
        val pair = keyPair()
        val formatted = AdbCrypto.adbFormattedPublicKey(pair.public as RSAPublicKey, "FieldTick")
        val text = String(formatted, Charsets.US_ASCII)
        assertThat(text).endsWith(" FieldTick\u0000")
        val base64 = text.substringBefore(' ')
        val decoded = Base64.getDecoder().decode(base64)
        assertThat(decoded).isEqualTo(AdbCrypto.adbPublicKeyStruct(pair.public as RSAPublicKey))
        // adbd decodes with b64_pton into exactly 524 bytes.
        assertThat(decoded.size).isEqualTo(524)
    }

    @Test fun tokenSignatureRoundTrips() {
        val pair = keyPair()
        val token = SecureRandom().let { rng -> ByteArray(20).also { rng.nextBytes(it) } }
        val signature = AdbCrypto.signToken(pair.private, token)
        // adbd verifies with RSA_verify(NID_sha1, ...): SHA1withRSA.
        assertThat(AdbCrypto.verifyToken(pair.public, token, signature)).isTrue()
        // A different token or key must not verify.
        assertThat(AdbCrypto.verifyToken(pair.public, token + byteArrayOf(0), signature)).isFalse()
        val other = keyPair()
        assertThat(AdbCrypto.verifyToken(other.public, token, signature)).isFalse()
    }

    @Test fun privateKeySurvivesPkcs8RoundTrip() {
        val pair = keyPair()
        val encoded = AdbCrypto.encodePrivateKey(pair.private)
        val decoded = AdbCrypto.decodePrivateKey(encoded)
        assertThat(decoded).isEqualTo(pair.private)
        // PKCS#8 RSA keys start with the SEQUENCE + VERSION INTEGER header.
        assertThat(encoded[0]).isEqualTo(0x30.toByte())
    }

    @Test fun keyRingGeneratesAndReloads() {
        val ring = AdbKeyRing.generate()
        assertThat((ring.certificate.publicKey as RSAPublicKey).modulus).isEqualTo(ring.publicKey.modulus)
        val reloaded = AdbKeyRing.fromPkcs8AndDer(AdbCrypto.encodePrivateKey(ring.privateKey), ring.certificateDer)
        assertThat(reloaded.publicKey.modulus).isEqualTo(ring.publicKey.modulus)
        assertThat(reloaded.adbPublicKey).isEqualTo(ring.adbPublicKey)
        // The formatted key adbd will compare against the certificate's public key.
        assertThat(String(ring.adbPublicKey, Charsets.US_ASCII)).startsWith(Base64.getEncoder().encodeToString(AdbCrypto.adbPublicKeyStruct(ring.publicKey)))
    }

    @Test fun keyRingRejectsMismatchedCertificate() {
        val ring = AdbKeyRing.generate()
        val other = AdbKeyRing.generate()
        val failure = runCatching { AdbKeyRing.fromPkcs8AndDer(AdbCrypto.encodePrivateKey(ring.privateKey), other.certificateDer) }
            .exceptionOrNull()
        assertThat(failure).isInstanceOf(IllegalArgumentException::class.java)
    }
}