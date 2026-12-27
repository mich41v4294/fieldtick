package app.fieldtick.adb

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.SSLSocket
import kotlin.concurrent.withLock

/**
 * A connected ADB client: the CNXN/STLS/TLS/AUTH handshake, one shell stream at a time and the
 * `pm install -S` streaming install built on top.
 *
 * Connect sequence (what adbd does for a wireless-debugging TCP port):
 * 1. client sends CNXN("host::\0", version, maxdata);
 * 2. watch answers STLS → client answers with an empty STLS and upgrades the same socket to
 *    TLS 1.3 presenting [AdbKeyRing]'s certificate (adbd checks that certificate against the
 *    keys authorized during pairing — an unpaired phone fails the handshake here);
 * 3. watch sends CNXN again (its maxdata in arg1);
 * 4. (classic non-TLS transports instead send AUTH token challenges — answered with a SHA1withRSA
 *    signature, then the public key; kept for completeness.)
 *
 * Streams: OPEN(destination) → OKAY; then WRTE/OKAY credit-based flow control in both directions
 * (one credit per OKAY, as the protocol defines), CLSE ends a stream.
 */
class AdbClient(
    private val host: String,
    private val port: Int,
    private val keyRing: AdbKeyRing,
    private val connectTimeoutMs: Int = 10_000,
    private val ioTimeoutMs: Int = 60_000,
) : Closeable {
    sealed interface ConnectResult {
        /** Connected (TLS upgraded if the peer asked for STLS). */
        data class Connected(val serverMaxData: Int) : ConnectResult

        /** The watch would not accept this phone's key: pair first. */
        data class NotPaired(val detail: String) : ConnectResult

        data class Failed(val reason: AdbFailure, val detail: String, val cause: Throwable? = null) : ConnectResult
    }

    private val socketLock = ReentrantLock()
    private val socketChanged = socketLock.newCondition()
    @Volatile private var plainSocket: Socket? = null
    @Volatile private var tlsSocket: SSLSocket? = null

    @Volatile private var useTls = false
    @Volatile private var connected = false
    @Volatile private var tlsAttempted = false
    @Volatile private var readerAlive = false
    @Volatile private var handshakeFailure: Throwable? = null
    private var serverMaxData = AdbProtocol.CONNECT_MAXDATA

    /** Features the peer advertised in its CNXN banner ("shell_v2", "cmd", "abb_exec", ...). */
    @Volatile var serverFeatures: Set<String> = emptySet()
        private set
    private var sentSignature = false

    /** Classic AUTH only: our public key was offered and the wearer must now tap "Allow" on the watch. */
    @Volatile private var awaitingUserConfirm = false
    private val localIdGenerator = AtomicInteger(0)
    private val streams = ConcurrentHashMap<Int, AdbStream>()
    private var readerThread: Thread? = null

    /** Write flow control: credits granted by the peer's OKAYs, guarded by [creditLock]. */
    private val creditLock = ReentrantLock()
    private val creditGranted = creditLock.newCondition()
    private var writeCredits = 0

    // close() nulls the sockets from another thread: read each field once and report a closed link as an IOException
    // (the reader loop and callers handle those) instead of a NullPointerException.
    private fun outputStream(): java.io.OutputStream =
        (if (useTls) tlsSocket else plainSocket)?.outputStream ?: throw IOException("socket closed")

    private fun inputStream(): java.io.InputStream =
        (if (useTls) tlsSocket else plainSocket)?.inputStream ?: throw IOException("socket closed")

    /**
     * Connects, runs the handshake and waits for the peer's CNXN. Blocking.
     */
    fun connect(timeoutMs: Int = connectTimeoutMs): ConnectResult {
        require(!connected) { "already connected" }
        val socket = Socket()
        try {
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            socket.soTimeout = timeoutMs
            plainSocket = socket
            // CNXN first, then let the reader thread answer whatever comes (STLS / AUTH / CNXN).
            writeMessage(AdbProtocol.cnxn())
            val thread = Thread({ readLoop() }, "fieldtick-adb-$host-$port").apply { isDaemon = true }
            readerThread = thread
            readerAlive = true
            thread.start()

            var deadline = System.currentTimeMillis() + timeoutMs
            var extended = false
            socketLock.withLock {
                while (!connected && handshakeFailure == null && readerAlive) {
                    if (awaitingUserConfirm && !extended) {
                        // The wearer needs time to read the watch's "Allow debugging?" prompt.
                        deadline = System.currentTimeMillis() + USER_CONFIRM_TIMEOUT_MS
                        extended = true
                    }
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining <= 0) break
                    socketChanged.awaitNanos(remaining * 1_000_000)
                }
            }
            return when {
                connected -> {
                    // Past the handshake the link may sit idle for as long as `pm` takes to verify and
                    // dexopt; per-operation deadlines (and close()) bound everything instead of soTimeout.
                    runCatching { plainSocket?.soTimeout = 0 }
                    runCatching { tlsSocket?.soTimeout = 0 }
                    ConnectResult.Connected(serverMaxData)
                }
                awaitingUserConfirm -> ConnectResult.NotPaired(
                    "The watch did not allow this phone's ADB key (the prompt was declined or not answered in time).",
                )
                // A TLS-stage failure of any kind (alert, reset, broken pipe) is how adbd rejects an unknown key.
                handshakeFailure is javax.net.ssl.SSLException || (tlsAttempted && handshakeFailure != null) -> ConnectResult.NotPaired(describeIoFailure(handshakeFailure!!))
                handshakeFailure != null -> ConnectResult.Failed(failureOf(handshakeFailure!!), describeIoFailure(handshakeFailure!!), handshakeFailure)
                !readerAlive -> ConnectResult.Failed(AdbFailure.CONNECTION_LOST, "The connection to the watch dropped during the handshake.")
                else -> ConnectResult.Failed(AdbFailure.TIMEOUT, "The watch did not finish the ADB handshake in time.")
            }
        } catch (e: IOException) {
            closeQuietly()
            return ConnectResult.Failed(failureOf(e), describeIoFailure(e), e)
        }
    }

    private fun failureOf(e: Throwable): AdbFailure = when (e) {
        is java.net.SocketTimeoutException, is InterruptedIOException -> AdbFailure.TIMEOUT
        is java.net.ConnectException, is java.net.NoRouteToHostException, is java.net.UnknownHostException -> AdbFailure.UNREACHABLE
        else -> AdbFailure.CONNECTION_LOST
    }

    private fun describeIoFailure(e: Throwable): String = when {
        e is javax.net.ssl.SSLException ->
            "The watch refused the secure connection — this phone is probably not paired with it. " +
                "Pair first: Wireless debugging → Pair device with pairing code."
        e is InterruptedIOException -> "The watch did not answer in time."
        e is java.net.ConnectException -> "Could not reach the watch (${e.message ?: "connection refused"})."
        else -> "Connection to the watch failed: ${e.message ?: e.javaClass.simpleName}"
    }

    private fun readLoop() {
        try {
            while (!Thread.currentThread().isInterrupted) {
                val message = AdbProtocol.readMessage(inputStream())
                when (message.command) {
                    AdbProtocol.CMD_STLS -> if (!useTls) upgradeToTls()
                    AdbProtocol.CMD_AUTH -> if (message.arg0 == AdbProtocol.AUTH_TOKEN) handleAuthChallenge(message.payload)
                    AdbProtocol.CMD_CNXN -> {
                        serverFeatures = parseFeatures(message.payload)
                        // The handshake deadline is over; an idle link is normal while `pm` works.
                        runCatching { plainSocket?.soTimeout = 0 }
                        runCatching { tlsSocket?.soTimeout = 0 }
                        serverMaxData = if (message.arg1 in 1..AdbProtocol.MAX_PAYLOAD) message.arg1 else AdbProtocol.CONNECT_MAXDATA
                        socketLock.withLock {
                            connected = true
                            socketChanged.signalAll()
                        }
                    }
                    AdbProtocol.CMD_OKAY, AdbProtocol.CMD_WRTE, AdbProtocol.CMD_CLSE -> {
                        // For messages the peer sends us, arg1 is *our* stream id.
                        streams[message.arg1]?.let { stream ->
                            when (message.command) {
                                AdbProtocol.CMD_OKAY -> stream.onOkay(message.arg0)
                                AdbProtocol.CMD_WRTE -> {
                                    stream.onPayload(message.payload)
                                    stream.sendOkay()
                                }
                                else -> {
                                    streams.remove(message.arg1)
                                    stream.onPeerClosed()
                                }
                            }
                        }
                    }
                    // SYNC/OPEN from the peer are not expected here; ignore rather than break the stream.
                }
            }
        } catch (e: IOException) {
            // Socket closed or corrupt message — remember why, if it happened before TLS came up.
            if (!connected) handshakeFailure = e
        } catch (e: RuntimeException) {
            // A malformed message or a racing close must end the link, not crash the process from this thread.
            if (!connected) handshakeFailure = IOException("ADB reader failed: ${e.message ?: e.javaClass.simpleName}", e)
        } finally {
            readerAlive = false
            streams.values.forEach { it.onPeerClosed() }
            creditLock.withLock { creditGranted.signalAll() }
            socketLock.withLock {
                connected = false
                socketChanged.signalAll()
            }
        }
    }

    private fun upgradeToTls() {
        val socket = plainSocket ?: throw IOException("no plain socket to upgrade")
        tlsAttempted = true
        // Acknowledge the STLS request, then handshake on the same connection.
        writeMessage(AdbProtocol.stls())
        val ssl = AdbSsl.upgrade(socket, host, port, keyRing, ioTimeoutMs)
        tlsSocket = ssl
        useTls = true
    }

    private fun handleAuthChallenge(token: ByteArray) {
        val packet = if (!sentSignature) {
            sentSignature = true
            AdbProtocol.auth(AdbProtocol.AUTH_SIGNATURE, AdbCrypto.signToken(keyRing.privateKey, token))
        } else {
            // Signature unknown to the peer: offer the key itself; the watch asks its wearer to allow it
            // and answers with CNXN (or closes the connection when declined).
            awaitingUserConfirm = true
            runCatching { plainSocket?.soTimeout = USER_CONFIRM_TIMEOUT_MS.toInt() }
            AdbProtocol.auth(AdbProtocol.AUTH_RSA_PUBLIC, keyRing.adbPublicKey)
        }
        writeMessage(packet)
        socketLock.withLock { socketChanged.signalAll() }
    }

    private fun writeMessage(bytes: ByteArray) {
        socketLock.withLock {
            val stream = outputStream()
            stream.write(bytes)
            stream.flush()
        }
    }

    /**
     * Opens a shell stream and waits for its OKAY. [destination] is e.g. "shell:pm install ...".
     */
    @Throws(IOException::class)
    fun openShell(destination: String, timeoutMs: Int = ioTimeoutMs): AdbStream {
        if (!connected) throw IOException("not connected")
        val localId = localIdGenerator.incrementAndGet()
        val stream = AdbStream(this, localId)
        streams[localId] = stream
        writeMessage(AdbProtocol.open(localId, destination))
        if (!stream.awaitOpenOrClose(timeoutMs)) {
            streams.remove(localId)
            throw IOException("The watch did not accept the stream ($destination).")
        }
        if (stream.isClosed && !stream.isOpened) {
            streams.remove(localId)
            throw IOException("The watch rejected the stream ($destination).")
        }
        return stream
    }

    internal fun sendWrte(localId: Int, remoteId: Int, payload: ByteArray) = writeMessage(AdbProtocol.wrte(localId, remoteId, payload))

    internal fun sendOkay(localId: Int, remoteId: Int) = writeMessage(AdbProtocol.okay(localId, remoteId))

    internal fun sendClse(localId: Int, remoteId: Int) = writeMessage(AdbProtocol.clse(localId, remoteId))

    /** One WRTE was granted by the peer (its OKAY). */
    internal fun grantWriteCredit() {
        creditLock.withLock {
            writeCredits++
            creditGranted.signalAll()
        }
    }

    /** Consumes one write credit, waiting up to [timeoutMs]; false on stall/timeout or a dead reader. */
    internal fun takeWriteCredit(timeoutMs: Int): Boolean {
        val deadlineNanos = System.nanoTime() + timeoutMs * 1_000_000L
        creditLock.withLock {
            while (true) {
                if (writeCredits > 0) {
                    writeCredits--
                    return true
                }
                if (!readerAlive) return false
                val remaining = deadlineNanos - System.nanoTime()
                if (remaining <= 0) return false
                try {
                    creditGranted.awaitNanos(remaining)
                } catch (@Suppress("SwallowedException") e: InterruptedException) {
                    return false
                }
            }
        }
    }

    internal fun chunkSize(): Int = minOf(serverMaxData, MAX_WRTE_PAYLOAD).coerceAtLeast(1024)

    override fun close() {
        runCatching { readerThread?.interrupt() }
        closeQuietly()
        streams.values.forEach { runCatching { it.onPeerClosed() } }
        streams.clear()
    }

    /** `device::ro.product.name=x;features=a,b,c` → {a,b,c}. */
    internal fun parseFeatures(banner: ByteArray): Set<String> {
        val text = String(banner, Charsets.UTF_8).trimEnd('\u0000')
        val marker = "features="
        val start = text.indexOf(marker)
        if (start < 0) return emptySet()
        return text.substring(start + marker.length).substringBefore(';').split(',').filter { it.isNotBlank() }.toSet()
    }

    private fun closeQuietly() {
        runCatching { tlsSocket?.close() }
        runCatching { plainSocket?.close() }
        tlsSocket = null
        plainSocket = null
        useTls = false
    }

    companion object {
        /** WRTE payloads are capped well below the header limit; the peer's maxdata caps further. */
        const val MAX_WRTE_PAYLOAD = 64 * 1024

        /** How long the classic AUTH flow waits for the wearer to tap "Allow" on the watch. */
        const val USER_CONFIRM_TIMEOUT_MS = 45_000L
    }
}

/**
 * One ADB stream (an `exec:`/`shell:` connection in practice): credit-based writes, a payload queue
 * for whatever the peer writes back, and CLSE handling. All state is guarded by the stream lock.
 *
 * ADB v1 has no half-close: a CLSE from *us* ends the whole stream, so a client that wants the
 * command's output must not close first — it writes, then reads until the *peer* closes
 * ([readUntilClosed]). [close] is for abandoning a stream.
 */
class AdbStream internal constructor(
    private val client: AdbClient,
    val localId: Int,
) {
    private val lock = ReentrantLock()
    private val stateChanged = lock.newCondition()

    @Volatile
    var remoteId: Int = 0
        private set

    /** The peer closed the stream (or the connection died). */
    @Volatile
    var isClosed: Boolean = false
        private set

    /** The peer's OKAY to our OPEN arrived. */
    @Volatile
    var isOpened: Boolean = false
        private set

    private var localClosed = false
    private val readQueue = ArrayDeque<ByteArray>()

    /** Waits until the peer's OKAY (opened) or CLSE (closed) arrives. */
    internal fun awaitOpenOrClose(timeoutMs: Int): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        lock.withLock {
            while (!isOpened && !isClosed) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) return false
                try {
                    stateChanged.awaitNanos(remaining)
                } catch (@Suppress("SwallowedException") e: InterruptedException) {
                    return false
                }
            }
            return true
        }
    }

    internal fun onOkay(peerRemoteId: Int) {
        lock.withLock {
            remoteId = peerRemoteId
            isOpened = true
            stateChanged.signalAll()
        }
        // Every OKAY (the one answering OPEN included) is one more WRTE the peer is ready for.
        client.grantWriteCredit()
    }

    internal fun onPayload(payload: ByteArray) {
        lock.withLock {
            readQueue.addLast(payload)
            stateChanged.signalAll()
        }
    }

    internal fun onPeerClosed() {
        lock.withLock {
            isClosed = true
            stateChanged.signalAll()
        }
    }

    internal fun sendOkay() {
        client.sendOkay(localId, remoteId)
    }

    /**
     * Writes [data] in peer-sized chunks, one write credit per chunk (the protocol's flow control:
     * each OKAY from the peer grants one WRTE). Waits up to [timeoutMs] for each credit.
     */
    @Throws(IOException::class)
    fun write(data: ByteArray, timeoutMs: Int = 60_000, onChunkSent: ((bytesSent: Int, totalBytes: Int) -> Unit)? = null) {
        val chunkSize = client.chunkSize()
        var offset = 0
        while (offset < data.size) {
            if (isClosed) throw IOException("The watch closed the stream mid-transfer (at $offset/${data.size} bytes).")
            val end = minOf(offset + chunkSize, data.size)
            if (!client.takeWriteCredit(timeoutMs)) {
                throw IOException(
                    if (isClosed) {
                        "The watch closed the stream mid-transfer (at $offset/${data.size} bytes)."
                    } else {
                        "The watch stopped acknowledging the transfer (write stall at $offset/${data.size} bytes)."
                    },
                )
            }
            client.sendWrte(localId, remoteId, data.copyOfRange(offset, end))
            offset = end
            onChunkSent?.invoke(offset, data.size)
        }
    }

    /** Abandons the stream (sends CLSE). Idempotent; remaining queued data stays readable. */
    fun close() {
        val send = lock.withLock {
            if (localClosed) return
            localClosed = true
            !isClosed
        }
        if (send) runCatching { client.sendClse(localId, remoteId) }
    }

    /**
     * Collects everything the peer writes back until *it* closes the stream (or [timeoutMs] pass —
     * then whatever arrived so far is returned). For `pm install` that is the "Success" /
     * "Failure [CODE]" line.
     */
    fun readUntilClosed(timeoutMs: Int = 120_000): ByteArray {
        val out = ByteArrayOutputStream()
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (true) {
            val chunk: ByteArray? = lock.withLock {
                while (readQueue.isEmpty() && !isClosed) {
                    val remaining = deadline - System.nanoTime()
                    if (remaining <= 0) return out.toByteArray()
                    try {
                        stateChanged.awaitNanos(remaining)
                    } catch (@Suppress("SwallowedException") e: InterruptedException) {
                        return out.toByteArray()
                    }
                }
                if (readQueue.isNotEmpty()) readQueue.removeFirst() else null
            } ?: return out.toByteArray()
            out.write(chunk)
        }
    }
}
