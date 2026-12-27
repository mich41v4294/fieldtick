package app.fieldtick.adb

import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.security.KeyPair
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/**
 * A self-signed X.509 certificate for the ADB client key, encoded by hand (no BouncyCastle, no
 * platform cert APIs) so [core:adb] stays a dependency-light pure-JVM module.
 *
 * The certificate is presented in the TLS handshake of both the pairing and the connect phase;
 * adbd only ever reads its public key (it compares it against the authorized keys saved during
 * pairing), so a minimal v3 certificate with a SHA-256/RSA signature is all that is needed — but
 * it must be *strictly* valid DER: it is parsed by BoringSSL on the watch and by
 * java.security.cert.CertificateFactory inside JSSE on the phone. [parse] round-trips it through
 * CertificateFactory, which the unit tests use as the correctness check.
 */
object AdbCertificate {
    // 1.2.840.113549.1.1.1 (rsaEncryption)
    private val OID_RSA_ENCRYPTION = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x01)

    // 1.2.840.113549.1.1.11 (sha256WithRSAEncryption)
    private val OID_SHA256_WITH_RSA = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x0B)
    private val OID_COMMON_NAME = byteArrayOf(0x55, 0x04, 0x03) // 2.5.4.3
    private val OID_BASIC_CONSTRAINTS = byteArrayOf(0x55, 0x1D, 0x13) // 2.5.29.19
    private val OID_KEY_USAGE = byteArrayOf(0x55, 0x1D, 0x0F) // 2.5.29.15

    private const val TAG_BOOLEAN = 0x01
    private const val TAG_INTEGER = 0x02
    private const val TAG_BIT_STRING = 0x03
    private const val TAG_OCTET_STRING = 0x04
    private const val TAG_NULL = 0x05
    private const val TAG_OID = 0x06
    private const val TAG_UTF8_STRING = 0x0C
    private const val TAG_UTCTIME = 0x17
    private const val TAG_SEQUENCE = 0x30
    private const val TAG_SET = 0x31
    private const val TAG_CONTEXT_0 = 0xA0
    private const val TAG_CONTEXT_3 = 0xA3

    /**
     * Generates a self-signed certificate for [keyPair] (CN = [subjectCn]), valid from one day ago
     * until ten years from now. Returns the DER encoding.
     */
    fun generateSelfSigned(keyPair: KeyPair, subjectCn: String = "FieldTick", random: SecureRandom = SecureRandom()): ByteArray {
        val publicKey = keyPair.public as RSAPublicKey
        val now = Instant.now()
        val notBefore = now.minus(1, ChronoUnit.DAYS)
        val notAfter = now.plus(3650, ChronoUnit.DAYS)
        // Positive, DER-minimal: a 63-bit magnitude never needs a sign byte and never has leading zeros.
        val serial = BigInteger(63, random).toByteArray()

        val name = relativeDistinguishedName(subjectCn)
        val signatureAlgorithm = algorithmIdentifier(OID_SHA256_WITH_RSA)
        val validity = tlv(TAG_SEQUENCE, tlv(TAG_UTCTIME, utcTime(notBefore)) + tlv(TAG_UTCTIME, utcTime(notAfter)))
        val spki = subjectPublicKeyInfo(publicKey)
        val basicConstraints = tlv(TAG_SEQUENCE, tlv(TAG_OID, OID_BASIC_CONSTRAINTS) + tlv(TAG_BOOLEAN, byteArrayOf(0xFF.toByte())) + tlv(TAG_OCTET_STRING, tlv(TAG_SEQUENCE, ByteArray(0))))
        val keyUsage = tlv(TAG_SEQUENCE, tlv(TAG_OID, OID_KEY_USAGE) + tlv(TAG_BOOLEAN, byteArrayOf(0xFF.toByte())) + tlv(TAG_OCTET_STRING, tlv(TAG_BIT_STRING, byteArrayOf(0x00, 0x80.toByte()))))
        val extensions = tlv(TAG_CONTEXT_3, tlv(TAG_SEQUENCE, basicConstraints + keyUsage))

        val tbs = tlv(
            TAG_SEQUENCE,
            tlv(TAG_CONTEXT_0, tlv(TAG_INTEGER, byteArrayOf(0x02))) +
                tlv(TAG_INTEGER, serial) +
                signatureAlgorithm +
                name +
                validity +
                name +
                spki +
                extensions,
        )
        val signature = Signature.getInstance("SHA256withRSA").let { sig ->
            sig.initSign(keyPair.private)
            sig.update(tbs)
            sig.sign()
        }
        return tlv(TAG_SEQUENCE, tbs + signatureAlgorithm + tlv(TAG_BIT_STRING, byteArrayOf(0x00) + signature))
    }

    /** Parses DER back into an [X509Certificate] (what JSSE and the unit tests consume). */
    fun parse(der: ByteArray): X509Certificate =
        CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate

    // ---- DER helpers -------------------------------------------------------------------------

    private fun tlv(tag: Int, value: ByteArray): ByteArray {
        val length = value.size
        return when {
            length < 0x80 -> byteArrayOf(tag.toByte(), length.toByte()) + value
            length < 0x100 -> byteArrayOf(tag.toByte(), 0x81.toByte(), length.toByte()) + value
            else -> byteArrayOf(tag.toByte(), 0x82.toByte(), (length ushr 8).toByte(), length.toByte()) + value
        }
    }

    private fun algorithmIdentifier(oid: ByteArray): ByteArray =
        tlv(TAG_SEQUENCE, tlv(TAG_OID, oid) + tlv(TAG_NULL, ByteArray(0)))

    /** A one-RDN name: CN = [commonName] (UTF8String). */
    private fun relativeDistinguishedName(commonName: String): ByteArray {
        val attribute = tlv(TAG_SEQUENCE, tlv(TAG_OID, OID_COMMON_NAME) + tlv(TAG_UTF8_STRING, commonName.toByteArray(Charsets.UTF_8)))
        return tlv(TAG_SEQUENCE, tlv(TAG_SET, attribute))
    }

    private fun subjectPublicKeyInfo(publicKey: RSAPublicKey): ByteArray {
        val rsaPublicKey = tlv(TAG_SEQUENCE, tlv(TAG_INTEGER, publicKey.modulus.toByteArray()) + tlv(TAG_INTEGER, publicKey.publicExponent.toByteArray()))
        return tlv(TAG_SEQUENCE, algorithmIdentifier(OID_RSA_ENCRYPTION) + tlv(TAG_BIT_STRING, byteArrayOf(0x00) + rsaPublicKey))
    }

    /** UTCTime ("YYMMDDHHMMSSZ"); valid until 2049, which the 10-year validity stays well inside. */
    private fun utcTime(instant: Instant): ByteArray {
        val z = instant.atZone(ZoneOffset.UTC)
        val text = "%02d%02d%02d%02d%02d%02dZ".format(
            z.year % 100, z.monthValue, z.dayOfMonth, z.hour, z.minute, z.second,
        )
        return text.toByteArray(Charsets.US_ASCII)
    }
}