package app.fieldtick.adb

import java.security.KeyPair
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey

/**
 * The ADB client identity: an exportable RSA-2048 key pair plus its self-signed certificate.
 *
 * The same identity is used for:
 * - the TLS client certificate of the pairing handshake (adbd saves its public key as an
 *   authorized key once the pairing code proves possession),
 * - the TLS client certificate of later connect handshakes (adbd compares it against the
 *   authorized keys),
 * - AUTH token signatures if a peer ever asks for the classic challenge/response instead.
 *
 * Persistence is the caller's job (the app stores [encodePrivateKey] output and [certificateDer]
 * base64-encoded in app-private SharedPreferences — the same trust model as the platform's own
 * adbkey files; a Keystore-backed non-exportable key would need a signing oracle around the TLS
 * handshake and is left as future work).
 */
class AdbKeyRing private constructor(
    val privateKey: PrivateKey,
    val publicKey: RSAPublicKey,
    val certificateDer: ByteArray,
    val certificate: X509Certificate,
) {
    /** The key as adbd stores it (base64 of the 524-byte struct + " FieldTick\0"). */
    val adbPublicKey: ByteArray by lazy { AdbCrypto.adbFormattedPublicKey(publicKey, KEY_NAME) }

    companion object {
        const val KEY_NAME = "FieldTick"

        /** Generates a fresh key pair + certificate (the app calls this once, then persists). */
        fun generate(): AdbKeyRing {
            val keyPair: KeyPair = AdbCrypto.generateKeyPair()
            val der = AdbCertificate.generateSelfSigned(keyPair, KEY_NAME)
            return fromPkcs8AndDer(AdbCrypto.encodePrivateKey(keyPair.private), der)
        }

        /** Rebuilds a persisted identity; the certificate must belong to the private key. */
        fun fromPkcs8AndDer(pkcs8: ByteArray, der: ByteArray): AdbKeyRing {
            val privateKey = AdbCrypto.decodePrivateKey(pkcs8) as? java.security.interfaces.RSAPrivateCrtKey
                ?: error("persisted ADB key is not an RSA private key")
            val certificate = AdbCertificate.parse(der)
            val publicKey = certificate.publicKey as RSAPublicKey
            require(publicKey.modulus == privateKey.modulus) { "certificate does not match the private key" }
            return AdbKeyRing(privateKey, publicKey, der, certificate)
        }
    }
}