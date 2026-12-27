package app.fieldtick.adb

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

/**
 * A loopback stand-in for the watch's adbd: speaks the real wire protocol (CNXN / STLS + TLS 1.3 /
 * OPEN / OKAY / WRTE / CLSE) so the client, the installer and their failure handling are exercised
 * end to end without a device. One connection at a time.
 */
class FakeAdbd(
    private val tls: Boolean = false,
    private val features: String = "shell_v2,cmd",
    /** TLS only: reject the client certificate (an unpaired phone). */
    private val rejectClient: Boolean = false,
    /** Send nothing at all after accepting (handshake timeout). */
    private val silent: Boolean = false,
    /** Install report written once all bytes arrived; null = never answer (hang). */
    private val report: String? = "Success\n",
    private val reportDelayMs: Long = 0,
    /** Close the connection after receiving this many payload bytes (null = never). */
    private val dropAfterBytes: Int? = null,
    /** Stop acknowledging WRTE after this many chunks (null = always ack) — a stalled peer. */
    private val ackChunks: Int? = null,
    private val maxData: Int = 4096,
    /** Classic (non-TLS) AUTH instead of TLS: challenge unknown keys, accept after [authDelayMs] or deny. */
    private val classicAuth: ClassicAuth? = null,
    private val authDelayMs: Long = 0,
) : AutoCloseable {
    enum class ClassicAuth { ALLOW, DENY }

    private val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
    val port: Int get() = server.localPort

    /** The destination of every OPEN received ("exec:cmd package install ..."). */
    val destinations = CopyOnWriteArrayList<String>()

    @Volatile var received = ByteArray(0)

    @Volatile var clientPublicModulus: java.math.BigInteger? = null

    private val clientGone = CountDownLatch(1)
    private val thread = Thread({ serve() }, "fake-adbd").apply { isDaemon = true }

    init {
        thread.start()
    }

    /** True once the client's connection ended (closed by the client or dropped). */
    fun awaitClientGone(timeoutMs: Long): Boolean = clientGone.await(timeoutMs, TimeUnit.MILLISECONDS)

    override fun close() {
        runCatching { server.close() }
    }

    private fun serve() {
        try {
            val plain = server.accept()
            try {
                handle(plain)
            } finally {
                runCatching { plain.close() }
            }
        } catch (_: IOException) {
            // closed
        } finally {
            clientGone.countDown()
        }
    }

    private fun handle(plain: Socket) {
        if (silent) {
            while (plain.getInputStream().read() >= 0) { /* swallow until the client gives up */ }
            return
        }
        var input: InputStream = plain.getInputStream()
        var output: OutputStream = plain.getOutputStream()
        val connect = AdbProtocol.readMessage(input)
        check(connect.command == AdbProtocol.CMD_CNXN)
        if (tls) {
            output.write(AdbProtocol.generate(AdbProtocol.CMD_STLS, AdbProtocol.STLS_VERSION, 0))
            output.flush()
            val ack = AdbProtocol.readMessage(input)
            check(ack.command == AdbProtocol.CMD_STLS)
            val ssl = serverContext().socketFactory.let {
                val s = it.createSocket(plain, null, plain.port, true) as SSLSocket
                s.useClientMode = false
                s.needClientAuth = true
                s
            }
            ssl.startHandshake()
            input = ssl.inputStream
            output = ssl.outputStream
            clientPublicModulus = (ssl.session.peerCertificates.firstOrNull() as? X509Certificate)
                ?.publicKey?.let { (it as java.security.interfaces.RSAPublicKey).modulus }
        }
        if (classicAuth != null) {
            val token = ByteArray(20) { it.toByte() }
            output.write(AdbProtocol.auth(AdbProtocol.AUTH_TOKEN, token))
            output.flush()
            val signature = AdbProtocol.readMessage(input)
            check(signature.command == AdbProtocol.CMD_AUTH && signature.arg0 == AdbProtocol.AUTH_SIGNATURE)
            // Key not known yet: challenge again, expecting the public key.
            output.write(AdbProtocol.auth(AdbProtocol.AUTH_TOKEN, token))
            output.flush()
            val key = AdbProtocol.readMessage(input)
            check(key.command == AdbProtocol.CMD_AUTH && key.arg0 == AdbProtocol.AUTH_RSA_PUBLIC)
            Thread.sleep(authDelayMs)
            if (classicAuth == ClassicAuth.DENY) return
        }
        val banner = "device::ro.product.name=fake;features=$features".toByteArray()
        output.write(AdbProtocol.cnxn(maxData = maxData, payload = banner))
        output.flush()

        var expected = -1
        var chunks = 0
        var localId = 0
        val remoteId = 7
        val data = java.io.ByteArrayOutputStream()
        while (true) {
            val m = AdbProtocol.readMessage(input)
            when (m.command) {
                AdbProtocol.CMD_OPEN -> {
                    localId = m.arg0
                    val destination = String(m.payload, Charsets.UTF_8).trimEnd('\u0000')
                    destinations += destination
                    expected = Regex("-S\\D?(\\d+)").find(destination.replace('\u0000', ' '))?.groupValues?.get(1)?.toInt() ?: -1
                    output.write(AdbProtocol.okay(remoteId, localId))
                    output.flush()
                }
                AdbProtocol.CMD_WRTE -> {
                    data.write(m.payload)
                    received = data.toByteArray()
                    chunks++
                    if (dropAfterBytes != null && data.size() >= dropAfterBytes) return
                    if (ackChunks == null || chunks <= ackChunks) {
                        output.write(AdbProtocol.okay(remoteId, localId))
                        output.flush()
                    }
                    if (expected >= 0 && data.size() >= expected && report != null) {
                        if (reportDelayMs > 0) Thread.sleep(reportDelayMs)
                        output.write(AdbProtocol.wrte(remoteId, localId, report.toByteArray()))
                        output.flush()
                        // Wait for the client's OKAY of that WRTE, then end the stream like pm does.
                        output.write(AdbProtocol.clse(remoteId, localId))
                        output.flush()
                    }
                }
                AdbProtocol.CMD_CLSE -> return
                else -> Unit
            }
        }
    }

    private fun serverContext(): SSLContext {
        val identity = AdbKeyRing.generate()
        val km = object : X509ExtendedKeyManager() {
            override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal?>?, socket: Socket?) = "srv"
            override fun getServerAliases(keyType: String?, issuers: Array<out Principal?>?): Array<String> = arrayOf("srv")
            override fun getCertificateChain(alias: String?): Array<X509Certificate> = arrayOf(identity.certificate)
            override fun getPrivateKey(alias: String?): PrivateKey = identity.privateKey
            override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal?>?, socket: Socket?): String? = null
            override fun getClientAliases(keyType: String?, issuers: Array<out Principal?>?): Array<String>? = null
        }
        val tm = object : X509ExtendedTrustManager() {
            private fun check() {
                if (rejectClient) throw java.security.cert.CertificateException("unknown client key")
            }
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = check()
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = check()
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) {}
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: javax.net.ssl.SSLEngine?) = check()
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: javax.net.ssl.SSLEngine?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        return SSLContext.getInstance("TLSv1.3").apply { init(arrayOf(km), arrayOf(tm), SecureRandom()) }
    }
}
