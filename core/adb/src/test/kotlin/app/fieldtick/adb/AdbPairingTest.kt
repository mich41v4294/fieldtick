package app.fieldtick.adb

import app.fieldtick.spake2.Spake2
import com.google.common.truth.Truth.assertThat
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager
import org.junit.Test

/**
 * The pairing client against a loopback re-implementation of adbd's pairing server (real SPAKE2 as Bob,
 * same HKDF / AES-128-GCM / packet framing). The platform's TLS keying-material export does not
 * exist on a JVM, so both sides use the same fixed "exported" bytes.
 */
class AdbPairingTest {
    private val keyRing = AdbKeyRing.generate()
    private val ekm = ByteArray(AdbPairing.EXPORT_LENGTH) { (it * 3 + 1).toByte() }
    private val exporter = AdbPairing.KeyMaterialExporter { _, length -> ekm.copyOf(length) }

    /** What the fake watch learned: the peer info (our adb key) it decrypted, or null if decryption failed. */
    private class ServerSeen {
        val authorizedKey = AtomicReference<String?>(null)
        val spakeDone = AtomicReference(false)
    }

    private fun serve(code: String, seen: ServerSeen, tamperPeerInfo: Boolean = false): ServerSocket {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        Thread {
            try {
                server.accept().use { plain ->
                    val identity = AdbKeyRing.generate()
                    val km = object : X509ExtendedKeyManager() {
                        override fun chooseServerAlias(keyType: String?, issuers: Array<out java.security.Principal?>?, socket: java.net.Socket?) = "s"
                        override fun getServerAliases(keyType: String?, issuers: Array<out java.security.Principal?>?): Array<String> = arrayOf("s")
                        override fun getCertificateChain(alias: String?): Array<X509Certificate> = arrayOf(identity.certificate)
                        override fun getPrivateKey(alias: String?): PrivateKey = identity.privateKey
                        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out java.security.Principal?>?, socket: java.net.Socket?): String? = null
                        override fun getClientAliases(keyType: String?, issuers: Array<out java.security.Principal?>?): Array<String>? = null
                    }
                    val tm = object : X509ExtendedTrustManager() {
                        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: java.net.Socket?) {}
                        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: java.net.Socket?) {}
                        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: javax.net.ssl.SSLEngine?) {}
                        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: javax.net.ssl.SSLEngine?) {}
                        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                    }
                    val context = SSLContext.getInstance("TLSv1.3").apply { init(arrayOf(km), arrayOf(tm), SecureRandom()) }
                    val ssl = context.socketFactory.createSocket(plain, null, plain.port, true) as SSLSocket
                    ssl.useClientMode = false
                    ssl.needClientAuth = true
                    ssl.startHandshake()
                    val input = DataInputStream(ssl.inputStream)
                    val output = DataOutputStream(ssl.outputStream)

                    val spake = Spake2(isAlice = false, AdbPairing.SERVER_NAME, AdbPairing.CLIENT_NAME)
                    val password = code.toByteArray(Charsets.US_ASCII) + ekm
                    val ours = spake.generateMessage(password)
                    val (type0, theirs) = readPacket(input)
                    check(type0 == 0)
                    writePacket(output, 0, ours)
                    val keyMaterial = spake.processMessage(theirs)!!
                    seen.spakeDone.set(true)
                    val aes = AdbPairing.hkdfSha256(keyMaterial, null, "adb pairing_auth aes-128-gcm key".toByteArray(), 16)
                    val decryptor = AdbPairing.AesGcmBox(aes)
                    val encryptor = AdbPairing.AesGcmBox(aes)

                    val (type1, encrypted) = readPacket(input)
                    check(type1 == 1)
                    val plain1 = decryptor.decrypt(encrypted) ?: return@use // wrong code: adbd just drops the connection
                    var end = 1
                    while (end < plain1.size && plain1[end] != 0.toByte()) end++
                    seen.authorizedKey.set(String(plain1, 1, end - 1, Charsets.US_ASCII))

                    val peerInfo = ByteArray(AdbPairing.PEER_INFO_SIZE)
                    val watchKey = "WATCHKEY FakeWatch".toByteArray()
                    watchKey.copyInto(peerInfo, 1)
                    val reply = encryptor.encrypt(peerInfo)
                    if (tamperPeerInfo) reply[reply.size - 1] = (reply[reply.size - 1].toInt() xor 1).toByte()
                    writePacket(output, 1, reply)
                    // Let the client read before the socket goes away.
                    Thread.sleep(200)
                }
            } catch (_: IOException) {
                // client went away
            } finally {
                runCatching { server.close() }
            }
        }.apply { isDaemon = true }.start()
        return server
    }

    private fun writePacket(out: DataOutputStream, type: Int, payload: ByteArray) {
        out.write(ByteBuffer.allocate(6).order(ByteOrder.BIG_ENDIAN).put(1).put(type.toByte()).putInt(payload.size).array())
        out.write(payload)
        out.flush()
    }

    private fun readPacket(input: DataInputStream): Pair<Int, ByteArray> {
        val h = ByteBuffer.wrap(AdbProtocol.readFully(input, 6)).order(ByteOrder.BIG_ENDIAN)
        h.get()
        val type = h.get().toInt()
        return type to AdbProtocol.readFully(input, h.int)
    }

    private fun pair(server: ServerSocket, code: String, exporter: AdbPairing.KeyMaterialExporter = this.exporter) =
        AdbPairing.pair(
            "127.0.0.1", server.localPort, code, keyRing, exporter,
            connectTimeoutMs = 3_000, ioTimeoutMs = 5_000,
        )

    @Test fun correctCodePairsAndTheWatchReceivesOurKey() {
        val seen = ServerSeen()
        val server = serve("123456", seen)
        val result = pair(server, "123456")
        assertThat(result).isInstanceOf(AdbPairing.Result.Success::class.java)
        assertThat((result as AdbPairing.Result.Success).peerKey).isEqualTo("WATCHKEY FakeWatch")
        // The watch received exactly the adb-formatted public key of the key ring (base64 + " FieldTick").
        val expected = String(keyRing.adbPublicKey, Charsets.US_ASCII).trimEnd('\u0000')
        assertThat(seen.authorizedKey.get()).isEqualTo(expected)
    }

    @Test fun wrongCodeIsReportedAsWrongCode() {
        val seen = ServerSeen()
        val server = serve("654321", seen)
        val result = pair(server, "123456")
        assertThat(result).isInstanceOf(AdbPairing.Result.WrongCode::class.java)
        assertThat(seen.authorizedKey.get()).isNull()
    }

    @Test fun aReplyThatDoesNotDecryptIsAWrongCode() {
        val server = serve("123456", ServerSeen(), tamperPeerInfo = true)
        assertThat(pair(server, "123456")).isInstanceOf(AdbPairing.Result.WrongCode::class.java)
    }

    @Test fun malformedCodesNeverReachTheNetwork() {
        // Port 1 is not listening: reaching the network would be a Failed, not a WrongCode.
        for (code in listOf("", "12345a", "12 456")) {
            val result = AdbPairing.pair("127.0.0.1", 1, code, keyRing, exporter, connectTimeoutMs = 200)
            assertThat(result).isInstanceOf(AdbPairing.Result.WrongCode::class.java)
        }
    }

    @Test fun missingKeyMaterialExportIsReportedAsUnsupported() {
        val server = serve("123456", ServerSeen())
        val result = pair(server, "123456", exporter = { _, _ -> null })
        assertThat((result as AdbPairing.Result.Failed).reason).isEqualTo(AdbFailure.PAIRING_UNSUPPORTED)
    }

    @Test fun unreachablePairingPortIsUnreachable() {
        val port = ServerSocket(0).use { it.localPort }
        val result = AdbPairing.pair("127.0.0.1", port, "123456", keyRing, exporter, connectTimeoutMs = 1_000)
        assertThat((result as AdbPairing.Result.Failed).reason).isEqualTo(AdbFailure.UNREACHABLE)
    }

    @Test fun hkdfMatchesRfc5869TestCase1() {
        val ikm = ByteArray(22) { 0x0b }
        val salt = ByteArray(13) { it.toByte() }
        val info = ByteArray(10) { (0xf0 + it).toByte() }
        val okm = AdbPairing.hkdfSha256(ikm, salt, info, 42)
        val expected = "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"
        assertThat(okm.joinToString("") { "%02x".format(it) }).isEqualTo(expected)
    }

    @Test fun aesGcmBoxUsesIndependentCountersPerDirectionAndRejectsTampering() {
        val key = ByteArray(16) { it.toByte() }
        val a = AdbPairing.AesGcmBox(key)
        val b = AdbPairing.AesGcmBox(key)
        val first = a.encrypt("hello".toByteArray())
        val second = a.encrypt("hello".toByteArray())
        assertThat(first).isNotEqualTo(second) // counter advances: different nonce
        assertThat(b.decrypt(first)).isEqualTo("hello".toByteArray())
        assertThat(b.decrypt(second)).isEqualTo("hello".toByteArray())
        val c = AdbPairing.AesGcmBox(key)
        first[0] = (first[0].toInt() xor 1).toByte()
        assertThat(c.decrypt(first)).isNull()
    }

    @Test fun defaultSpake2ProducesA32ByteMessageAndRejectsGarbage() {
        val session = AdbPairing.DefaultSpake2.create(AdbPairing.CLIENT_NAME, AdbPairing.SERVER_NAME)
        assertThat(session.generateMessage("123456".toByteArray() + ekm)).hasLength(32)
        // A garbage peer message is rejected (null), never thrown.
        assertThat(session.processMessage(ByteArray(7))).isNull()
        session.destroy()
    }
}
