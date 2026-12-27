package app.fieldtick.adb

import com.google.common.truth.Truth.assertThat
import java.security.interfaces.RSAPublicKey
import java.util.Date
import org.junit.Test

/**
 * The hand-rolled self-signed certificate must be strictly valid DER: it is parsed by JSSE
 * (CertificateFactory) on the phone and by BoringSSL on the watch, and its public key is what
 * adbd authorizes against the pairing-saved keys.
 */
class AdbCertificateTest {

    @Test fun certificateIsParsableAndSelfConsistent() {
        val ring = AdbKeyRing.generate()
        val certificate = AdbCertificate.parse(ring.certificateDer)

        // Signature verifies against the embedded public key (self-signed).
        certificate.verify(ring.publicKey)
        assertThat((certificate.publicKey as RSAPublicKey).modulus).isEqualTo(ring.publicKey.modulus)
        assertThat(certificate.publicKey.algorithm).isEqualTo("RSA")

        // v3, SHA-256-with-RSA signature algorithm.
        assertThat(certificate.version).isEqualTo(3) // JCA reports the human version (v3)
        assertThat(certificate.sigAlgOID).isEqualTo("1.2.840.113549.1.1.11")

        // CN = FieldTick in subject and issuer.
        val subject = certificate.subjectX500Principal.name
        assertThat(subject).contains("CN=FieldTick")
        assertThat(certificate.issuerX500Principal.name).contains("CN=FieldTick")

        // Validity covers "now" (generated a day ago, ten years out).
        val now = Date().time
        assertThat(certificate.notBefore.time).isAtMost(now)
        assertThat(certificate.notAfter.time).isAtLeast(now)

        // CA:FALSE and digitalSignature usage.
        assertThat(certificate.basicConstraints).isEqualTo(-1)
        assertThat(certificate.keyUsage[0]).isTrue() // digitalSignature
    }

    @Test fun certificateKeyMatchesPrivateKey() {
        val ring = AdbKeyRing.generate()
        // The certificate really belongs to the private key: a signature made with the private key
        // verifies against the certificate's public key (SHA1withRSA, like the adb token auth).
        val token = "fieldtick".toByteArray(Charsets.UTF_8)
        val signature = AdbCrypto.signToken(ring.privateKey, token)
        assertThat(AdbCrypto.verifyToken(ring.certificate.publicKey, token, signature)).isTrue()
    }
}