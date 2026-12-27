package app.fieldtick.detector.lan

import app.fieldtick.detector.Channel
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.InboundPacket
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.TransportEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.SocketFactory

/**
 * Raw TCP byte-stream transport over LAN/Wi-Fi (for example KC761 wired RJ45 port 7601).
 *
 * Uses an injectable [socketFactory] so callers can bind sockets directly to a
 * `WifiNetworkSpecifier` network (`network.socketFactory`, never `bindProcessToNetwork`) and tests
 * can simulate permission denial or faults without touching global JVM networking.
 *
 * Call [open] after installing the driver's inbound handler and link listener (i.e. after
 * `driver.create(transport, env)`). Always call [close] when done.
 */
class TcpTransport(
    val host: String,
    val port: Int,
    override val link: LinkProfile.Tcp,
    private val socketFactory: SocketFactory = SocketFactory.getDefault(),
    private val permissionCheck: () -> Boolean = { true },
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = 0,
    private val readBufferSize: Int = DEFAULT_READ_BUFFER_SIZE,
    override val peerName: String? = link.name,
    private val onStreamingChanged: (Boolean) -> Unit = {},
    private val log: (String) -> Unit = {},
) : DetectorTransport {

    init {
        require(host.isNotBlank()) { "TCP host must not be blank" }
        require(port in 1..65535) { "TCP port out of range: $port" }
        require(connectTimeoutMs >= 0) { "connectTimeoutMs must be >= 0" }
        require(readTimeoutMs >= 0) { "readTimeoutMs must be >= 0" }
        require(readBufferSize > 0) { "readBufferSize must be > 0" }
    }

    override val peerAddress: String = "$host:$port"
    override val maxWrite: Int = Int.MAX_VALUE

    @Volatile private var inbound: (InboundPacket) -> Unit = {}
    @Volatile private var linkListener: (TransportEvent) -> Unit = {}
    @Volatile private var socket: Socket? = null
    @Volatile private var readerJob: Job? = null
    @Volatile private var terminalReason: String? = null
    private val terminalReported = AtomicBoolean(false)
    private val streamingActive = AtomicBoolean(false)
    private val writeLock = Mutex()
    private val closed = AtomicBoolean(false)

    override fun setInboundHandler(handler: (InboundPacket) -> Unit) { inbound = handler }
    override fun setLinkListener(listener: (TransportEvent) -> Unit) { linkListener = listener }

    /**
     * Checks local-network permission, connects the TCP socket via [socketFactory], and launches
     * the background reader loop in [scope].
     *
     * Throws [DetectorLinkLostException] immediately if permission is denied (after emitting
     * [TransportEvent.PermissionLost]) or if the TCP connect fails.
     */
    suspend fun open(scope: CoroutineScope) {
        check(!closed.get()) { "TcpTransport is already closed" }
        if (!permissionCheck()) {
            val reason = "ACCESS_LOCAL_NETWORK permission denied"
            reportTerminal(TransportEvent.PermissionLost(reason), reason)
            throw DetectorLinkLostException(reason)
        }
        // Keep the socket reachable from the cancellation path: a NonCancellable withContext can
        // throw at its boundary before the assignment to [sock] completes.
        var pendingSocket: Socket? = null
        val sock = try {
            withContext(Dispatchers.IO + NonCancellable) {
                val s = socketFactory.createSocket().also { pendingSocket = it }
                try {
                    s.tcpNoDelay = true
                    s.keepAlive = true // detect half-open links (Wi-Fi dropped) when no read timeout is set
                    if (readTimeoutMs > 0) s.soTimeout = readTimeoutMs
                    s.connect(InetSocketAddress(host, port), connectTimeoutMs)
                    s
                } catch (e: Throwable) {
                    runCatching { s.close() }
                    throw e
                }
            }
        } catch (e: CancellationException) {
            runCatching { pendingSocket?.close() }
            throw e
        } catch (e: Throwable) {
            runCatching { pendingSocket?.close() }
            if (!currentCoroutineContext().isActive) throw CancellationException("TCP connect cancelled")
            if (LanTransportSupport.isPermissionError(e)) {
                val reason = e.message ?: "local network permission denied"
                reportTerminal(TransportEvent.PermissionLost(reason), reason)
                throw DetectorLinkLostException(reason, e)
            }
            val reason = "TCP connect to $host:$port failed: ${e.message ?: e.javaClass.simpleName}"
            reportTerminal(TransportEvent.Disconnected(reason), reason)
            throw DetectorLinkLostException(reason, e)
        }
        pendingSocket = null
        if (closed.get() || !currentCoroutineContext().isActive) {
            runCatching { sock.close() }
            if (!currentCoroutineContext().isActive) throw CancellationException("TCP connect cancelled")
            throw DetectorLinkLostException("TCP transport closed during connect")
        }
        socket = sock
        setStreaming(true)
        log("TCP connected to $host:$port")
        readerJob = scope.launch(Dispatchers.IO) { readLoop(sock) }
    }

    private suspend fun readLoop(sock: Socket) {
        val buf = ByteArray(readBufferSize)
        try {
            val input = sock.getInputStream()
            while (kotlinx.coroutines.currentCoroutineContext().isActive && !closed.get()) {
                val n = input.read(buf)
                if (n < 0) {
                    reportTerminal(TransportEvent.Disconnected("TCP peer closed connection"), "TCP peer closed connection")
                    return
                }
                if (n > 0) {
                    try {
                        inbound(InboundPacket(Channel.Stream, buf.copyOf(n)))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        // A driver parser bug is a link error, not a socket read failure (and not a process crash).
                        val reason = "inbound handler failed: ${e.message ?: e.javaClass.simpleName}"
                        reportTerminal(TransportEvent.Disconnected(reason), reason)
                        return
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (closed.get()) return
            if (LanTransportSupport.isPermissionError(e)) {
                val reason = e.message ?: "local network permission denied"
                reportTerminal(TransportEvent.PermissionLost(reason), reason)
            } else {
                val reason = e.message ?: e.javaClass.simpleName
                reportTerminal(TransportEvent.Disconnected("TCP read failed: $reason"), reason)
            }
        } finally {
            setStreaming(false)
        }
    }

    override suspend fun write(data: ByteArray, channel: Channel) {
        require(channel is Channel.Stream) { "TcpTransport requires Channel.Stream, got $channel" }
        terminalReason?.let { throw DetectorLinkLostException(it) }
        val sock = socket ?: throw DetectorLinkLostException("TCP socket not open")
        writeLock.withLock {
            terminalReason?.let { throw DetectorLinkLostException(it) }
            if (closed.get() || sock.isClosed) throw DetectorLinkLostException("TCP socket closed")
            try {
                withContext(Dispatchers.IO) {
                    val out = sock.getOutputStream()
                    out.write(data)
                    out.flush()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (LanTransportSupport.isPermissionError(e)) {
                    val reason = e.message ?: "local network permission denied"
                    reportTerminal(TransportEvent.PermissionLost(reason), reason)
                    throw DetectorLinkLostException(reason, e)
                }
                val reason = "TCP write failed: ${e.message ?: e.javaClass.simpleName}"
                reportTerminal(TransportEvent.Disconnected(reason), reason)
                throw DetectorLinkLostException(reason, e)
            }
        }
    }

    /** Closes the socket and stops the reader loop. Idempotent. */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        readerJob?.cancel()
        readerJob = null
        val s = socket
        socket = null
        if (s != null) {
            runCatching { s.close() }
        }
        setStreaming(false)
        reportTerminal(TransportEvent.Disconnected("TCP transport closed"), "TCP transport closed")
    }

    private fun setStreaming(active: Boolean) {
        if (streamingActive.compareAndSet(!active, active)) {
            runCatching { onStreamingChanged(active) }
        }
    }

    private fun reportTerminal(event: TransportEvent, reason: String) {
        if (terminalReason == null) terminalReason = reason
        setStreaming(false)
        if (terminalReported.compareAndSet(false, true)) {
            runCatching { linkListener(event) }
        }
    }

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 5_000
        const val DEFAULT_READ_BUFFER_SIZE = 4_096
    }
}
