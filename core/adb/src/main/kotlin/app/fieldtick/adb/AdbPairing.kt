package app.fieldtick.adb

import app.fieldtick.spake2.Spake2
import app.fieldtick.spake2.Spake2Session
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLSocket

/**
 * Android 11+ wireless-debugging *pairing*: prove possession of the 6-digit code shown on the
 * watch, and hand adbd the public key of [AdbKeyRing]'s certificate as an authorized key.
 *
 * The flow (mirrors adbd's `pairing_connection.cpp` / `pairing_auth.cpp`, and the shipping
 * AppManager/Shizuku clients):
 *
 * 1. TCP to the pairing port, TLS 1.3 handshake presenting our certificate (server certificate
 *    trusted wholesale — adbd's is ephemeral, see [AdbSsl]).
 * 2. Export 64 bytes of TLS keying material (`Conscrypt.exportKeyingMaterial`, label
 *    "adb-label\0") and append them to the pairing code. This binds the SPAKE2 password to *this*
 *    TLS connection, so a man-in-the-middle cannot relay the code.
 * 3. SPAKE2 (Alice = phone, curve25519, BoringSSL-compatible, see [Spake2]) with the names
 *    "adb pair client\0" / "adb pair server\0"; the derived key material is expanded with
 *    HKDF-SHA256 (info "adb pairing_auth aes-128-gcm key") into an AES-128-GCM key.
 * 4. Over that encrypted channel each side sends its [PeerInfo] (8192 bytes: type + NUL-terminated
 *    base64 adb public key). The watch now authorizes our certificate's public key.
 *
 * Packet framing on the (already TLS-encrypted) socket: a 6-byte **big-endian** header —
 * version (1), type (0 = SPAKE2 message, 1 = peer info), u32 payload length.
 */
object AdbPairing {
    const val EXPORT_LABEL = "adb-label\u0000"
    const val EXPORT_LENGTH = 64

    val CLIENT_NAME: ByteArray = "adb pair client\u0000".toByteArray(Charsets.UTF_8)
    val SERVER_NAME: ByteArray = "adb pair server\u0000".toByteArray(Charsets.UTF_8)

    private val HKDF_INFO = "adb pairing_auth aes-128-gcm key".toByteArray(Charsets.UTF_8)
    private const val AES_KEY_LENGTH = 16

    /** PeerInfo buffer size (1 << 13), fixed by the protocol. */
    const val PEER_INFO_SIZE = 8192

    private const val MAX_PACKET_PAYLOAD = 2 * PEER_INFO_SIZE
    private const val HEADER_VERSION = 1
    private const val TYPE_SPAKE2_MSG = 0
    private const val TYPE_PEER_INFO = 1
    private const val PEER_INFO_TYPE_RSA_PUB_KEY = 0
    private const val PEER_INFO_TYPE_DEVICE_GUID = 1

    /** Exports TLS keying material (RFC 5705) from a finished handshake. */
    fun interface KeyMaterialExporter {
        fun export(socket: SSLSocket, length: Int): ByteArray?
    }

    /**
     * The platform implementation: `com.android.org.conscrypt.Conscrypt.exportKeyingMaterial`
     * (a hidden platform API, reachable from regular apps — it is how every wireless-debugging
     * client on Android does it). Reached reflectively so this module stays pure JVM; returns
     * null wherever the API is absent (JVM unit tests, or a device that blocks it), which the
     * caller surfaces as a clear "pair from a computer" error.
     */
    val androidExporter = KeyMaterialExporter { socket, length ->
        // API 36+: the public `android.net.ssl.SSLSockets.exportKeyingMaterial`; older releases:
        // the hidden Conscrypt method it wraps. Same signature (socket, label, context, length).
        exportReflectively("android.net.ssl.SSLSockets", socket, length)
            ?: exportReflectively("com.android.org.conscrypt.Conscrypt", socket, length)
    }

    private fun exportReflectively(className: String, socket: SSLSocket, length: Int): ByteArray? =
        try {
            val cls = Class.forName(className)
            val method = cls.getMethod(
                "exportKeyingMaterial",
                SSLSocket::class.java,
                String::class.java,
                ByteArray::class.java,
                Int::class.javaPrimitiveType,
            )
            method.invoke(null, socket, EXPORT_LABEL, null, length) as ByteArray?
        } catch (@Suppress("SwallowedException") t: Throwable) {
            null
        }

    fun interface Spake2Factory {
        fun create(clientName: ByteArray, serverName: ByteArray): Spake2Session
    }

    /** Our own BoringSSL-compatible SPAKE2 ([Spake2]); the client is Alice. */
    object DefaultSpake2 : Spake2Factory {
        override fun create(clientName: ByteArray, serverName: ByteArray): Spake2Session =
            Spake2(isAlice = true, myName = clientName, theirName = serverName)
    }

    sealed interface Result {
        /** Paired: the watch authorized [AdbKeyRing]'s public key. [peerKey] is the watch's own adb key, if it sent one. */
        data class Success(val peerKey: String?) : Result

        /** The 6-digit code did not match (SPAKE2 authentication failed). The watch's pairing screen is usually gone now. */
        data class WrongCode(val detail: String) : Result

        /** Nothing worked: unreachable, TLS failure, no key-material export, protocol violation, ... */
        data class Failed(val reason: AdbFailure, val detail: String, val cause: Throwable? = null) : Result
    }

    /**
     * Pairs with the watch at [host]:[port] using the 6-digit [code]. Blocking; run off the main
     * thread. [exporter] is injectable for tests (defaults to the platform Conscrypt export).
     * Never throws for expected failures — everything comes back as a [Result].
     */
    @JvmOverloads
    fun pair(
        host: String,
        port: Int,
        code: String,
        keyRing: AdbKeyRing,
        exporter: KeyMaterialExporter = androidExporter,
        spake2: Spake2Factory = DefaultSpake2,
        connectTimeoutMs: Int = 10_000,
        ioTimeoutMs: Int = 30_000,
    ): Result {
        if (code.isEmpty() || code.any { it !in '0'..'9' }) {
            return Result.WrongCode("The pairing code is the 6 digits shown on the watch.")
        }
        val socket = Socket()
        try {
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
            val tls = AdbSsl.upgrade(socket, host, port, keyRing, ioTimeoutMs)
            tls.use { secure ->
                val ekm = exporter.export(secure, EXPORT_LENGTH)
                    ?: return Result.Failed(
                        AdbFailure.PAIRING_UNSUPPORTED,
                        "This device cannot export TLS keying material (Conscrypt's exportKeyingMaterial is unavailable), " +
                            "so wireless pairing cannot be proven here. Pair from a computer instead.",
                    )
                val password = code.toByteArray(Charsets.US_ASCII) + ekm
                val out = DataOutputStream(secure.outputStream)
                val input = DataInputStream(secure.inputStream)

                val spake = try {
                    spake2.create(CLIENT_NAME, SERVER_NAME)
                } catch (e: Exception) {
                    return Result.Failed(AdbFailure.PAIRING_FAILED, "SPAKE2 context could not be created", e)
                }
                try {
                    val ourMessage = spake.generateMessage(password)
                    writePacket(out, TYPE_SPAKE2_MSG, ourMessage)

                    val (theirType, theirMessage) = readPacket(input)
                    if (theirType != TYPE_SPAKE2_MSG) {
                        return Result.Failed(AdbFailure.PAIRING_FAILED, "Expected a SPAKE2 message from the watch, got packet type $theirType")
                    }
                    val keyMaterial = spake.processMessage(theirMessage)
                    if (keyMaterial == null) {
                        return Result.WrongCode("The watch rejected the pairing code (SPAKE2 authentication failed). Open the pairing screen on the watch again for a fresh code.")
                    }

                    val aesKey = hkdfSha256(keyMaterial, null, HKDF_INFO, AES_KEY_LENGTH)
                    keyMaterial.fill(0)
                    val encryptor = AesGcmBox(aesKey)
                    val decryptor = AesGcmBox(aesKey)

                    val peerInfo = ByteArray(PEER_INFO_SIZE)
                    peerInfo[0] = PEER_INFO_TYPE_RSA_PUB_KEY.toByte()
                    val keyData = keyRing.adbPublicKey
                    keyData.copyInto(peerInfo, 1, 0, minOf(keyData.size, PEER_INFO_SIZE - 1))
                    writePacket(out, TYPE_PEER_INFO, encryptor.encrypt(peerInfo))

                    // SPAKE2 itself cannot tell a wrong code: both sides derive *some* key. The mismatch
                    // shows only here — adbd fails to decrypt our peer info and drops the connection, or
                    // its answer does not decrypt for us. Both are reported as a wrong code.
                    val wrongCode = Result.WrongCode(
                        "The watch did not accept the pairing code. Open the pairing screen on the watch again for a fresh code.",
                    )
                    val (peerInfoType, encryptedPeerInfo) = try {
                        readPacket(input)
                    } catch (@Suppress("SwallowedException") e: IOException) {
                        return wrongCode
                    }
                    if (peerInfoType != TYPE_PEER_INFO) {
                        return Result.Failed(AdbFailure.PAIRING_FAILED, "Expected the watch's peer info, got packet type $peerInfoType")
                    }
                    val plainPeerInfo = decryptor.decrypt(encryptedPeerInfo) ?: return wrongCode
                    return Result.Success(decodePeerKey(plainPeerInfo))
                } finally {
                    spake.destroy()
                }
            }
        } catch (e: Exception) {
            return Result.Failed(failureOf(e), describeFailure(e), e)
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun failureOf(e: Throwable): AdbFailure = when (e) {
        is java.net.ConnectException, is java.net.NoRouteToHostException, is java.net.UnknownHostException -> AdbFailure.UNREACHABLE
        is java.net.SocketTimeoutException -> AdbFailure.TIMEOUT
        else -> AdbFailure.PAIRING_FAILED
    }

    private fun describeFailure(e: Throwable): String = when {
        e is java.net.ConnectException -> "Could not reach the watch at the pairing address (${e.message ?: "connection refused"}). Is the pairing screen still open?"
        e is javax.net.ssl.SSLException -> "The TLS handshake with the watch failed (${e.message ?: e.javaClass.simpleName})."
        e is java.net.SocketTimeoutException -> "The watch did not answer in time."
        else -> "Pairing failed: ${e.message ?: e.javaClass.simpleName}"
    }

    /**
     * The peer's PeerInfo: type byte + NUL-terminated string (informational). Real adbd answers with
     * type 1 (ADB_DEVICE_GUID, its guid); an adb host sends type 0 (RSA public key).
     */
    fun decodePeerKey(plain: ByteArray): String? {
        if (plain.isEmpty() || plain[0] != PEER_INFO_TYPE_RSA_PUB_KEY.toByte() && plain[0] != PEER_INFO_TYPE_DEVICE_GUID.toByte()) return null
        var end = 1
        while (end < plain.size && plain[end] != 0.toByte()) end++
        return String(plain, 1, end - 1, Charsets.US_ASCII).ifEmpty { null }
    }

    /** Public (with [readPacket] and [decodePeerKey]) so the pairing message parsing can be fuzzed without TLS. */
    fun writePacket(out: DataOutputStream, type: Int, payload: ByteArray) {
        val header = ByteBuffer.allocate(6).order(ByteOrder.BIG_ENDIAN)
            .put(HEADER_VERSION.toByte())
            .put(type.toByte())
            .putInt(payload.size)
            .array()
        out.write(header)
        out.write(payload)
        out.flush()
    }

    fun readPacket(input: DataInputStream): Pair<Int, ByteArray> {
        val header = ByteBuffer.wrap(AdbProtocol.readFully(input, 6)).order(ByteOrder.BIG_ENDIAN)
        val version = header.get()
        val type = header.get().toInt() and 0xFF
        val size = header.int
        if (version != HEADER_VERSION.toByte()) throw IOException("Unsupported pairing header version $version")
        if (size <= 0 || size > MAX_PACKET_PAYLOAD) throw IOException("Pairing payload size out of range: $size")
        return type to AdbProtocol.readFully(input, size)
    }

    /**
     * HKDF-SHA256 (RFC 5869): extract with [salt] (zeros when null), expand with [info].
     * Internal + package-visible for the RFC test vector.
     */
    internal fun hkdfSha256(ikm: ByteArray, salt: ByteArray?, info: ByteArray, length: Int): ByteArray {
        require(length in 1..(255 * 32)) { "HKDF output length out of range: $length" }
        val mac = Mac.getInstance("HmacSHA256")
        // RFC 5869: a missing (or empty) salt is treated as HashLen zero bytes.
        val extractSalt = if (salt == null || salt.isEmpty()) ByteArray(32) else salt
        mac.init(SecretKeySpec(extractSalt, "HmacSHA256"))
        val prk = mac.doFinal(ikm)
        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        val okm = ByteArray(length)
        var offset = 0
        var previous = ByteArray(0)
        var counter = 1
        while (offset < length) {
            mac.update(previous)
            mac.update(info)
            mac.update(counter.toByte())
            previous = mac.doFinal()
            val n = minOf(previous.size, length - offset)
            previous.copyInto(okm, offset, 0, n)
            offset += n
            counter++
        }
        prk.fill(0)
        return okm
    }

    /**
     * The pairing channel cipher: AES-128-GCM, 12-byte nonce = little-endian u64 message counter
     * followed by four zero bytes, 128-bit tag, separate counters per direction (both start at 0)
     * — exactly adbd's `aes_128_gcm.cpp`.
     */
    class AesGcmBox internal constructor(private val key: ByteArray) {
        private var counter = 0L

        fun encrypt(plain: ByteArray): ByteArray = transform(Cipher.ENCRYPT_MODE, plain)

        fun decrypt(cipherText: ByteArray): ByteArray? =
            try {
                transform(Cipher.DECRYPT_MODE, cipherText)
            } catch (@Suppress("SwallowedException") e: GeneralSecurityException) {
                null
            }

        private fun transform(mode: Int, data: ByteArray): ByteArray {
            val nonce = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putLong(counter).array()
            counter++
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            return cipher.doFinal(data)
        }
    }
}