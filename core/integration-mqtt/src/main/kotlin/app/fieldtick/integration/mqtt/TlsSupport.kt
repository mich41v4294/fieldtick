package app.fieldtick.integration.mqtt

import app.fieldtick.codec.toHex
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Locale
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * TLS trust helpers supporting system trust store, custom CA PEM, and leaf certificate SHA-256 pinning.
 *
 * Hostname verification remains enabled by default via the underlying TLS stack; pinning validates the
 * server leaf certificate digest directly.
 */
object TlsSupport {
    /** Builds a [TrustManagerFactory] matching [config], or `null` to use the platform default. */
    fun trustManagerFactory(config: MqttConfig): TrustManagerFactory? = when (config.tlsMode) {
        TlsMode.NONE, TlsMode.SYSTEM_CA -> null
        TlsMode.CUSTOM_CA -> {
            val pem = config.customCaPem ?: error("Custom CA PEM is missing")
            buildCustomCaTrustManagerFactory(pem)
        }
        TlsMode.PINNED_LEAF_SHA256 -> {
            val pin = normalizeFingerprint(config.pinnedSha256)
            require(pin.length == 64) { "SHA-256 fingerprint must be 64 hex characters (got ${pin.length})" }
            // HiveMQ client accepts a TrustManagerFactory; we wrap it below via buildPinnedTrustManager.
            null
        }
    }

    /** Builds a single [X509TrustManager] enforcing [config]'s TLS mode. */
    fun trustManager(config: MqttConfig): X509TrustManager? = when (config.tlsMode) {
        TlsMode.NONE, TlsMode.SYSTEM_CA -> null
        TlsMode.CUSTOM_CA -> {
            val pem = config.customCaPem ?: error("Custom CA PEM is missing")
            firstX509(buildCustomCaTrustManagerFactory(pem))
        }
        TlsMode.PINNED_LEAF_SHA256 -> buildPinnedTrustManager(config.pinnedSha256.orEmpty())
    }

    /** Parses one or more PEM-encoded X.509 certificates into an in-memory [KeyStore]-backed TMF. */
    fun buildCustomCaTrustManagerFactory(pem: String): TrustManagerFactory {
        val cf = CertificateFactory.getInstance("X.509")
        val certs = cf.generateCertificates(ByteArrayInputStream(pem.toByteArray(StandardCharsets.UTF_8)))
        require(certs.isNotEmpty()) { "No X.509 certificates found in custom CA PEM" }
        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
        certs.forEachIndexed { i, cert -> ks.setCertificateEntry("ca_$i", cert) }
        return TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ks) }
    }

    /** Returns an [X509TrustManager] that accepts only a leaf certificate matching [expectedSha256]. */
    fun buildPinnedTrustManager(expectedSha256: String): X509TrustManager {
        val expected = normalizeFingerprint(expectedSha256)
        require(expected.length == 64 && expected.all { it in "0123456789abcdef" }) {
            "Invalid SHA-256 certificate fingerprint"
        }
        return object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                throw CertificateException("Client certificate validation not supported")
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                if (chain.isNullOrEmpty()) throw CertificateException("Empty server certificate chain")
                val leaf = chain[0]
                leaf.checkValidity()
                val actual = sha256Hex(leaf)
                if (!constantTimeEquals(actual, expected)) {
                    throw CertificateException("Server certificate fingerprint mismatch: got $actual")
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
    }

    /** Computes lowercase hex SHA-256 fingerprint of [cert]'s DER encoding. */
    fun sha256Hex(cert: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(cert.encoded).toHex()

    /** Strips colons, spaces, and `sha256/` prefix and lowercases the hex string. */
    fun normalizeFingerprint(raw: String?): String = raw.orEmpty()
        .trim()
        .removePrefix("sha256/")
        .removePrefix("SHA256:")
        .replace(":", "")
        .replace(" ", "")
        .lowercase(Locale.ROOT)

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }

    private fun firstX509(tmf: TrustManagerFactory): X509TrustManager =
        tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
}
