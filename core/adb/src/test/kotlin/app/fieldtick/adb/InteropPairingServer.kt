package app.fieldtick.adb

import app.fieldtick.spake2.Spake2
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import javax.net.ssl.ExtendedSSLSession
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * Opt-in interop harness (NOT a unit test, never run by Gradle): plays adbd's pairing *server* with
 * our own [Spake2] so the real `adb pair` client (BoringSSL) can be pointed at it.
 *
 * Needs JDK 25+ (`ExtendedSSLSession.exportKeyingMaterialData`, RFC 5705/8446 exporter).
 * Run it with `core/adb/interop/run-interop.sh`; see core/adb/README.md.
 *
 * args: `<port> <code>`; prints `RESULT: PAIRED <peer-info>` or `RESULT: REJECTED <why>`.
 */
object InteropPairingServer {
    @JvmStatic
    fun main(args: Array<String>) {
        val port = args[0].toInt()
        val code = args[1]
        val identity = AdbKeyRing.generate()
        val context = SSLContext.getInstance("TLSv1.3").apply {
            init(arrayOf(serverKeyManager(identity)), arrayOf(trustAllClients()), SecureRandom())
        }
        ServerSocket(port, 1, InetAddress.getLoopbackAddress()).use { server ->
            println("LISTENING 127.0.0.1:${server.localPort}")
            System.out.flush()
            server.accept().use { plain ->
                val ssl = context.socketFactory.createSocket(plain, null, plain.port, true) as SSLSocket
                ssl.useClientMode = false
                ssl.needClientAuth = true
                ssl.soTimeout = 15_000
                ssl.startHandshake()
                // Reflective: the method is JDK 25+, the module compiles against 17/21.
                val export = ExtendedSSLSession::class.java.getMethod(
                    "exportKeyingMaterialData", String::class.java, ByteArray::class.java, Int::class.javaPrimitiveType,
                )
                val ekm = export.invoke(ssl.session, AdbPairing.EXPORT_LABEL, null, AdbPairing.EXPORT_LENGTH) as ByteArray
                println("TLS ${ssl.session.protocol} ekm=${ekm.hex()}")
                try {
                    run(ssl, code, ekm)
                } catch (e: Exception) {
                    println("RESULT: REJECTED ${e.javaClass.simpleName}: ${e.message}")
                }
            }
        }
    }

    private fun run(ssl: SSLSocket, code: String, ekm: ByteArray) {
        val input = DataInputStream(ssl.inputStream)
        val output = DataOutputStream(ssl.outputStream)
        val spake = Spake2(isAlice = false, AdbPairing.SERVER_NAME, AdbPairing.CLIENT_NAME)
        val ours = spake.generateMessage(code.toByteArray(Charsets.US_ASCII) + ekm)
        val (t0, theirs) = readPacket(input)
        check(t0 == 0) { "expected SPAKE2 packet, got $t0" }
        println("CLIENT SPAKE2 msg=${theirs.hex()}")
        println("SERVER SPAKE2 msg=${ours.hex()}")
        writePacket(output, 0, ours)
        val keyMaterial = checkNotNull(spake.processMessage(theirs)) { "SPAKE2 processMessage failed" }
        println("SPAKE2 key=${keyMaterial.hex()}")
        val aes = AdbPairing.hkdfSha256(keyMaterial, null, "adb pairing_auth aes-128-gcm key".toByteArray(), 16)
        val decryptor = AdbPairing.AesGcmBox(aes)
        val encryptor = AdbPairing.AesGcmBox(aes)
        val (t1, encrypted) = readPacket(input)
        check(t1 == 1) { "expected PEER_INFO packet, got $t1" }
        val plain = checkNotNull(decryptor.decrypt(encrypted)) { "peer info did not decrypt (wrong code or SPAKE2 mismatch)" }
        var end = 1
        while (end < plain.size && plain[end] != 0.toByte()) end++
        val key = String(plain, 1, end - 1, Charsets.US_ASCII)
        val reply = ByteArray(AdbPairing.PEER_INFO_SIZE)
        // adbd answers with PeerInfo type ADB_DEVICE_GUID (1) + its guid; the client's is ADB_RSA_PUB_KEY (0).
        reply[0] = 1
        "InteropServer".toByteArray().copyInto(reply, 1)
        writePacket(output, 1, encryptor.encrypt(reply))
        Thread.sleep(300)
        println("RESULT: PAIRED peer-info-type=${plain[0]} key=${key.take(40)}...${key.takeLast(24)}")
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private fun writePacket(out: DataOutputStream, type: Int, payload: ByteArray) {
        out.write(ByteBuffer.allocate(6).order(ByteOrder.BIG_ENDIAN).put(1).put(type.toByte()).putInt(payload.size).array())
        out.write(payload)
        out.flush()
    }

    private fun readPacket(input: DataInputStream): Pair<Int, ByteArray> {
        val h = ByteBuffer.wrap(AdbProtocol.readFully(input, 6)).order(ByteOrder.BIG_ENDIAN)
        val version = h.get()
        val type = h.get().toInt()
        val size = h.int
        println("PACKET version=$version type=$type size=$size")
        return type to AdbProtocol.readFully(input, size)
    }

    private fun serverKeyManager(identity: AdbKeyRing) = object : javax.net.ssl.X509ExtendedKeyManager() {
        override fun chooseServerAlias(keyType: String?, issuers: Array<out java.security.Principal?>?, socket: java.net.Socket?) = "s"
        override fun getServerAliases(keyType: String?, issuers: Array<out java.security.Principal?>?): Array<String> = arrayOf("s")
        override fun getCertificateChain(alias: String?) = arrayOf(identity.certificate)
        override fun getPrivateKey(alias: String?) = identity.privateKey
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out java.security.Principal?>?, socket: java.net.Socket?): String? = null
        override fun getClientAliases(keyType: String?, issuers: Array<out java.security.Principal?>?): Array<String>? = null
    }

    @Suppress("CustomX509TrustManager", "TrustAllX509TrustManager")
    private fun trustAllClients() = object : javax.net.ssl.X509ExtendedTrustManager() {
        override fun checkClientTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?) {}
        override fun checkClientTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?, socket: java.net.Socket?) {}
        override fun checkServerTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?, socket: java.net.Socket?) {}
        override fun checkClientTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?, engine: javax.net.ssl.SSLEngine?) {}
        override fun checkServerTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?, engine: javax.net.ssl.SSLEngine?) {}
        override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = emptyArray()
    }
}
