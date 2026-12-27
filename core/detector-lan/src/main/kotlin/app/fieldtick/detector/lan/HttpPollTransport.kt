package app.fieldtick.detector.lan

import app.fieldtick.detector.Channel
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorProtocolException
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.InboundPacket
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.TransportEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Periodic HTTP `GET` polling transport over LAN/Wi-Fi (for example uRADMonitor `/j` or DIY ESP32
 * JSON endpoints).
 *
 * Enforces [effectivePeriodMs] `= maxOf(link.periodMs, minPollPeriodMs)` between requests so units
 * sensitive to rapid polling (such as uRADMonitor, minimum 20 s) are never overloaded.
 *
 * Uses a dedicated [OkHttpClient] (with optional [socketFactory] for `WifiNetworkSpecifier` AP
 * binding or permission-denial test injection) so the app's base cleartext policy can remain off.
 */
class HttpPollTransport(
    val url: String,
    override val link: LinkProfile.HttpPoll,
    private val client: OkHttpClient = LanTransportSupport.newLanOkHttpClient(),
    val minPollPeriodMs: Long = DEFAULT_MIN_POLL_PERIOD_MS,
    private val clock: DetectorClock = DetectorClock.SYSTEM,
    private val permissionCheck: () -> Boolean = { true },
    private val maxConsecutiveFailures: Int = DEFAULT_MAX_CONSECUTIVE_FAILURES,
    override val peerName: String? = link.name,
    private val onStreamingChanged: (Boolean) -> Unit = {},
    private val log: (String) -> Unit = {},
) : DetectorTransport {

    constructor(
        url: String,
        link: LinkProfile.HttpPoll,
        socketFactory: SocketFactory,
        minPollPeriodMs: Long = DEFAULT_MIN_POLL_PERIOD_MS,
        clock: DetectorClock = DetectorClock.SYSTEM,
        permissionCheck: () -> Boolean = { true },
        maxConsecutiveFailures: Int = DEFAULT_MAX_CONSECUTIVE_FAILURES,
        peerName: String? = link.name,
        onStreamingChanged: (Boolean) -> Unit = {},
        log: (String) -> Unit = {},
    ) : this(
        url = url,
        link = link,
        client = LanTransportSupport.newLanOkHttpClient(socketFactory = socketFactory),
        minPollPeriodMs = minPollPeriodMs,
        clock = clock,
        permissionCheck = permissionCheck,
        maxConsecutiveFailures = maxConsecutiveFailures,
        peerName = peerName,
        onStreamingChanged = onStreamingChanged,
        log = log,
    )

    private val parsedUrl = url.toHttpUrl().also {
        require(it.scheme == "http" || it.scheme == "https") { "Unsupported HTTP poll scheme: ${it.scheme}" }
    }

    private val originalHost = parsedUrl.host.removePrefix("[").removeSuffix("]")
    private val requestAuthority = buildString {
        if (originalHost.contains(':')) append('[').append(originalHost).append(']') else append(originalHost)
        append(':').append(parsedUrl.port)
    }

    /*
     * Android's network-security XML can whitelist exact IPs, but not private-IP ranges. Use a
     * `.local` alias for cleartext LAN requests so the app-wide base-config can stay HTTPS-only.
     * The dedicated client's DNS maps the alias back to the user-entered host; the original
     * authority is retained in the Host header and in [peerAddress].
     */
    private val requestUrl = if (parsedUrl.scheme == "http") {
        parsedUrl.newBuilder().host(CLEARTEXT_ALIAS_HOST).build()
    } else {
        parsedUrl
    }
    private val httpClient = if (parsedUrl.scheme == "http") {
        client.newBuilder().dns(object : okhttp3.Dns {
            override fun lookup(hostname: String): List<java.net.InetAddress> = if (hostname == CLEARTEXT_ALIAS_HOST) {
                listOf(java.net.InetAddress.getByName(originalHost))
            } else {
                okhttp3.Dns.SYSTEM.lookup(hostname)
            }
        }).build()
    } else {
        client
    }

    /** Actual poll period enforced, clamped up to [minPollPeriodMs]. */
    val effectivePeriodMs: Long = maxOf(link.periodMs, minPollPeriodMs)

    override val peerAddress: String = parsedUrl.toString()
    override val maxWrite: Int = 0

    @Volatile private var inbound: (InboundPacket) -> Unit = {}
    @Volatile private var linkListener: (TransportEvent) -> Unit = {}
    @Volatile private var pollJob: Job? = null
    @Volatile private var terminalReason: String? = null
    private val terminalReported = AtomicBoolean(false)
    private val streamingActive = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val lastPollElapsed = AtomicLong(Long.MIN_VALUE)
    private val consecutiveFailures = AtomicInteger(0)

    /** Total HTTP GET requests dispatched by this transport. */
    val requestCount = AtomicInteger(0)

    override fun setInboundHandler(handler: (InboundPacket) -> Unit) { inbound = handler }
    override fun setLinkListener(listener: (TransportEvent) -> Unit) { linkListener = listener }

    /**
     * Checks local-network permission and launches the periodic HTTP GET loop in [scope].
     *
     * Throws [DetectorLinkLostException] immediately if permission is denied (after emitting
     * [TransportEvent.PermissionLost]).
     */
    fun open(scope: CoroutineScope) {
        check(!closed.get()) { "HttpPollTransport is already closed" }
        if (!permissionCheck()) {
            val reason = "ACCESS_LOCAL_NETWORK permission denied"
            reportTerminal(TransportEvent.PermissionLost(reason), reason)
            throw DetectorLinkLostException(reason)
        }
        setStreaming(true)
        pollJob = scope.launch(Dispatchers.IO) {
            try {
                while (isActive && !closed.get()) {
                    val waitMs = remainingCooldownMs()
                    if (waitMs > 0) delay(waitMs)
                    if (!isActive || closed.get()) break
                    try {
                        val body = fetchOnce()
                        // A throwing driver handler is a link error (counted, then terminal), not a crash of the process.
                        inbound(InboundPacket(Channel.Stream, body))
                        consecutiveFailures.set(0)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: DetectorLinkLostException) {
                        // Already reported terminal event (permission denied / closed).
                        return@launch
                    } catch (e: Throwable) {
                        val n = consecutiveFailures.incrementAndGet()
                        log("HTTP poll $peerAddress failed ($n/$maxConsecutiveFailures): ${e.message}")
                        if (n >= maxConsecutiveFailures) {
                            val reason = "HTTP poll failed $n times: ${e.message ?: e.javaClass.simpleName}"
                            reportTerminal(TransportEvent.Disconnected(reason), reason)
                            return@launch
                        }
                    }
                    delay(effectivePeriodMs)
                }
            } finally {
                setStreaming(false)
            }
        }
    }

    /** Executes one HTTP GET immediately (respecting permission check and updating cooldown). */
    override suspend fun read(channel: Channel): ByteArray {
        require(channel is Channel.Stream) { "HttpPollTransport requires Channel.Stream, got $channel" }
        terminalReason?.let { throw DetectorLinkLostException(it) }
        return fetchOnce()
    }

    override suspend fun write(data: ByteArray, channel: Channel) {
        throw UnsupportedOperationException("HttpPollTransport is read-only")
    }

    /** Performs a single GET request and returns the raw response body bytes. */
    suspend fun fetchOnce(): ByteArray {
        if (closed.get()) throw DetectorLinkLostException("HTTP poll transport closed")
        terminalReason?.let { throw DetectorLinkLostException(it) }
        if (!permissionCheck()) {
            val reason = "ACCESS_LOCAL_NETWORK permission denied"
            reportTerminal(TransportEvent.PermissionLost(reason), reason)
            throw DetectorLinkLostException(reason)
        }
        lastPollElapsed.set(clock.elapsedMs())
        requestCount.incrementAndGet()
        val req = Request.Builder()
            .url(requestUrl)
            .get()
            .header("Accept", "application/json")
            .apply {
                if (parsedUrl.scheme == "http") {
                    header("Host", requestAuthority)
                }
            }
            .build()
        return try {
            awaitCall(httpClient.newCall(req))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (LanTransportSupport.isPermissionError(e)) {
                val reason = e.message ?: "local network permission denied"
                reportTerminal(TransportEvent.PermissionLost(reason), reason)
                throw DetectorLinkLostException(reason, e)
            }
            if (e is DetectorProtocolException) throw e
            throw DetectorProtocolException("HTTP GET $peerAddress failed: ${e.message ?: e.javaClass.simpleName}", e)
        }
    }

    private suspend fun awaitCall(call: Call): ByteArray = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { r ->
                    if (!r.isSuccessful) {
                        if (cont.isActive) {
                            cont.resumeWithException(DetectorProtocolException("HTTP ${r.code} from $peerAddress"))
                        }
                        return
                    }
                    val bytes = try {
                        // Bounded read: a misbehaving/hostile LAN peer must not be able to exhaust memory.
                        r.peekBody(MAX_BODY_BYTES + 1).bytes().also {
                            if (it.size > MAX_BODY_BYTES) throw DetectorProtocolException("HTTP body from $peerAddress exceeds $MAX_BODY_BYTES bytes")
                        }
                    } catch (e: Exception) {
                        if (cont.isActive) cont.resumeWithException(e)
                        return
                    }
                    if (cont.isActive) cont.resume(bytes)
                }
            }
        })
    }

    private fun remainingCooldownMs(): Long {
        val last = lastPollElapsed.get()
        if (last == Long.MIN_VALUE) return 0L
        val elapsed = clock.elapsedMs() - last
        return (effectivePeriodMs - elapsed).coerceAtLeast(0L)
    }

    /** Stops polling and emits a terminal disconnected event if not already terminated. Idempotent. */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        pollJob?.cancel()
        pollJob = null
        setStreaming(false)
        // Idle keep-alive sockets would otherwise stay open (up to 5 min) across reconnects; small devices have few sockets.
        runCatching { httpClient.connectionPool.evictAll() }
        reportTerminal(TransportEvent.Disconnected("HTTP poll transport closed"), "HTTP poll transport closed")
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
        const val DEFAULT_MIN_POLL_PERIOD_MS = 1_000L
        const val DEFAULT_MAX_CONSECUTIVE_FAILURES = 3
        private const val MAX_BODY_BYTES = 1L * 1024 * 1024
        private const val CLEARTEXT_ALIAS_HOST = "fieldtick-lan.local"
    }
}
