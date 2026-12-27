package app.fieldtick.adb

import java.net.Socket
import java.security.Principal
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

/**
 * TLS for ADB: TLS 1.3 only (adbd pins min=max to TLS 1.3), the client identity presented by
 * [AdbKeyRing]'s certificate, and a trust-all server check.
 *
 * The trust-all part is deliberate and matches every shipping ADB client for wireless debugging
 * (adb itself, Shizuku, AppManager): adbd's server certificate is generated fresh from a random
 * key each time the daemon starts, so there is nothing to pin it against — the pairing code (and
 * the TLS exporter binding it into the SPAKE2 password) is what proves the peer's identity during
 * pairing, and after pairing adbd authenticates *us* by our certificate. Documented as a
 * limitation: on the connect phase a LAN attacker could impersonate the watch; nothing installs
 * without the watch's own package installer accepting a signature-matching APK.
 */
object AdbSsl {
    private const val ALIAS = "fieldtick-adb"

    fun clientContext(keyRing: AdbKeyRing): SSLContext =
        SSLContext.getInstance("TLSv1.3").apply {
            init(arrayOf<KeyManager>(keyManager(keyRing)), arrayOf<TrustManager>(trustAll()), SecureRandom())
        }

    /**
     * Wraps [socket] (already connected, e.g. after the STLS exchange) in a TLS 1.3 socket using
     * [keyRing]'s certificate and completes the handshake. The plain socket is closed together
     * with the returned one (asClose).
     */
    @Throws(java.io.IOException::class)
    fun upgrade(socket: Socket, host: String, port: Int, keyRing: AdbKeyRing, timeoutMs: Int): SSLSocket {
        val ssl = clientContext(keyRing).socketFactory.createSocket(socket, host, port, true) as SSLSocket
        // soTimeout bounds the handshake reads as well (JSSE has no separate handshake timeout;
        // Android's Conscrypt SSLSocket.setHandshakeTimeout is not part of the JVM API).
        ssl.soTimeout = timeoutMs
        ssl.startHandshake()
        return ssl
    }

    private fun keyManager(keyRing: AdbKeyRing): X509ExtendedKeyManager =
        object : X509ExtendedKeyManager() {
            override fun chooseClientAlias(keyTypes: Array<out String>?, issuers: Array<out Principal?>?, socket: Socket?): String? =
                // One RSA identity; accept whatever signature scheme the server offers for it.
                ALIAS

            override fun getClientAliases(keyType: String?, issuers: Array<out Principal?>?): Array<out String>? = null

            override fun getServerAliases(keyType: String?, issuers: Array<out Principal?>?): Array<out String>? = null

            override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
                if (alias == ALIAS) arrayOf(keyRing.certificate) else null

            override fun getPrivateKey(alias: String?) = if (alias == ALIAS) keyRing.privateKey else null

            override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal?>?, socket: Socket?): String? = null
        }

    @Suppress("CustomX509TrustManager", "TrustAllX509TrustManager")
    private fun trustAll(): X509ExtendedTrustManager =
        object : X509ExtendedTrustManager() {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) {}
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
}