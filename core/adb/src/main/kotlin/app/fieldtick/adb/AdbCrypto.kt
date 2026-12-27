package app.fieldtick.adb

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

/**
 * The RSA side of ADB authentication: the "adb key" wire format, token signing and key
 * (de)serialization for persistence.
 *
 * adbd authorizes a client by the public key of the X.509 certificate it presents in the TLS
 * handshake; the authorized keys are stored as base64 of a little-endian [RSAPublicKey]-like
 * struct (the same struct `adb keygen` writes to `~/.android/adb_keys`):
 *
 * ```c
 * typedef struct RSAPublicKey {
 *     int len;        // length of n[] in number of uint32_t (64 for 2048-bit)
 *     uint32_t n0inv; // -n[0]^-1 mod 2^32
 *     uint32_t n[64]; // modulus, little-endian words
 *     uint32_t rr[64];// R^2 mod n (R = 2^2048), little-endian words
 *     int exponent;   // 65537
 * } RSAPublicKey;     // 524 bytes
 * ```
 */
object AdbCrypto {
    const val KEY_LENGTH_BITS = 2048
    const val KEY_LENGTH_BYTES = KEY_LENGTH_BITS / 8
    const val KEY_LENGTH_WORDS = KEY_LENGTH_BYTES / 4
    const val STRUCT_SIZE = 4 + 4 + KEY_LENGTH_WORDS * 4 * 2 + 4

    fun generateKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("RSA").apply { initialize(KEY_LENGTH_BITS) }.generateKeyPair()

    /** The 524-byte little-endian adb key struct of [publicKey]. */
    fun adbPublicKeyStruct(publicKey: RSAPublicKey): ByteArray {
        val r32 = BigInteger.ONE.shiftLeft(32)
        var n = publicKey.modulus
        val r = BigInteger.ONE.shiftLeft(KEY_LENGTH_WORDS * 32)
        var rr = r.modPow(BigInteger.valueOf(2), n)
        // n0inv = (n mod 2^32)^-1 mod 2^32, stored negated (as -n0^-1, matching adb's C code).
        val n0inv = n.mod(r32).modInverse(r32)
        val myN = IntArray(KEY_LENGTH_WORDS)
        val myRr = IntArray(KEY_LENGTH_WORDS)
        for (i in 0 until KEY_LENGTH_WORDS) {
            var res = rr.divideAndRemainder(r32)
            rr = res[0]
            myRr[i] = res[1].toInt()
            res = n.divideAndRemainder(r32)
            n = res[0]
            myN[i] = res[1].toInt()
        }
        val buffer = ByteBuffer.allocate(STRUCT_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(KEY_LENGTH_WORDS)
        buffer.putInt(n0inv.negate().toInt())
        for (v in myN) buffer.putInt(v)
        for (v in myRr) buffer.putInt(v)
        buffer.putInt(publicKey.publicExponent.toInt())
        return buffer.array()
    }

    /**
     * The key as adbd stores/compares it: base64 of [adbPublicKeyStruct] followed by " name\0"
     * (the name is informational; adbd splits on the first space/NUL).
     */
    fun adbFormattedPublicKey(publicKey: RSAPublicKey, name: String): ByteArray {
        val encoded = Base64.getEncoder().encodeToString(adbPublicKeyStruct(publicKey)).toByteArray(Charsets.US_ASCII)
        val suffix = (" " + name + "\u0000").toByteArray(Charsets.UTF_8)
        return encoded + suffix
    }

    /** Signs an AUTH token (SHA1withRSA — exactly what adbd's RSA_verify(NID_sha1, ...) expects). */
    fun signToken(privateKey: PrivateKey, token: ByteArray): ByteArray =
        Signature.getInstance("SHA1withRSA").let { sig ->
            sig.initSign(privateKey)
            sig.update(token)
            sig.sign()
        }

    /** Verifies a token signature (used by the fake-adbd tests; mirrors adbd's check). */
    fun verifyToken(publicKey: java.security.PublicKey, token: ByteArray, signature: ByteArray): Boolean =
        Signature.getInstance("SHA1withRSA").let { sig ->
            sig.initVerify(publicKey)
            sig.update(token)
            sig.verify(signature)
        }

    /** PKCS#8 encoding of [key] (for SharedPreferences persistence). */
    fun encodePrivateKey(key: PrivateKey): ByteArray = key.encoded

    fun decodePrivateKey(bytes: ByteArray): PrivateKey =
        KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(bytes))
}