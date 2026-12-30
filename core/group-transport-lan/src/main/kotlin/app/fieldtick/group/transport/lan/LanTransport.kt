package app.fieldtick.group.transport.lan

import app.fieldtick.group.BandwidthClass
import app.fieldtick.group.DutyMode
import app.fieldtick.group.GroupHint
import app.fieldtick.group.GroupTransport
import app.fieldtick.group.LinkId
import app.fieldtick.group.LocalAdvert
import app.fieldtick.group.PeerRef
import app.fieldtick.group.TransportCaps
import app.fieldtick.group.TransportEvent
import app.fieldtick.group.TransportId
import app.fieldtick.group.TransportStatus
import app.fieldtick.model.backoff.ExponentialBackoff
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/**
 * Group transport over TCP on the local network (design 3.3): shared Wi-Fi, a phone hotspot, an emulator pair.
 *
 * Frames are [LanFraming]-delimited, with a [LanHello] exchange gating every link on the rotating group hint. There is
 * no TLS: the link layer authenticates and AES-GCMs everything, so the transport stays identical to Nearby/simulator.
 * Peers come from discovery ([LanDiscovery]: NSD plus a multicast beacon) or from [connect] with a `host:port` id,
 * which is also the manual debug connect (`10.0.2.2:<forwarded port>` from an emulator).
 *
 * A link that drops for any reason other than [close] is redialled with exponential backoff (2 s .. 60 s): discovered
 * peers for [LanConfig.redialWindowMs], manually connected peers until [stop].
 */
class LanTransport(
    private val config: LanConfig = LanConfig(),
    private val discovery: LanDiscovery,
    private val network: LanNetwork = SystemLanNetwork,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val random: Random = Random.Default,
    private val serverSocketFactory: (Int) -> ServerSocket = { port -> ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(port)) } },
    /** What the transport did, for reports from real phones (Group settings > Developer options, logcat `FtGroupLan`). */
    val diagnostics: LanDiagnostics = LanDiagnostics(),
    /** How often a missing local network permission is checked again (granted in the system settings, or by the group's request). */
    private val permissionPollMs: Long = 2_000,
) : GroupTransport {

    override val id: TransportId = TransportId.LAN
    override val capabilities = TransportCaps(maxFrameBytes = MAX_FRAME_ADVERTISED, lowPowerCapable = false, bandwidthClass = BandwidthClass.HIGH)

    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 512)
    override val events: Flow<TransportEvent> = _events.asSharedFlow()

    private val _status = MutableStateFlow<TransportStatus>(TransportStatus.Stopped)
    override val status: StateFlow<TransportStatus> = _status.asStateFlow()

    /** The port peers should dial; valid after [start]. Published through NSD/beacon and in invites. */
    @Volatile var listeningPort: Int = 0
        private set

    private val lock = Mutex()
    private var scope: CoroutineScope? = null
    private var server: ServerSocket? = null
    private var local: LocalAdvert? = null
    @Volatile private var hints: Set<GroupHint> = emptySet()
    private var mode: DutyMode = DutyMode.IDLE
    private var dutyJob: Job? = null

    private val links = ConcurrentHashMap<String, LanLink>()
    private val linkCounter = AtomicLong()
    private val pendingHellos = java.util.concurrent.atomic.AtomicInteger()
    /** Peer ids with an outgoing link or dial in progress (connect() is idempotent per peer). */
    private val dialing = ConcurrentHashMap<String, Job>()
    /** Last time each dial loop did something (an attempt, a frame): a loop silent for [STALE_DIAL_MS] is replaced by connect(). */
    private val dialProgress = ConcurrentHashMap<String, Long>()
    /** Bumped on every network change: dial loops waiting out a back-off retry at once. */
    private val networkEpoch = MutableStateFlow(0L)
    private val discoveredAt = ConcurrentHashMap<String, Long>()
    /** The hint each discovered peer advertised: presented in our hello when dialling it (the [GroupTransport.connect] contract). */
    private val discoveredHint = ConcurrentHashMap<String, GroupHint>()
    private val announcedAt = ConcurrentHashMap<String, Long>()
    private val manualPeers = ConcurrentHashMap.newKeySet<String>()
    private val isolationTimeouts = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var everLinked = false

    override suspend fun start(local: LocalAdvert, hints: Set<GroupHint>, mode: DutyMode) = lock.withLock {
        this.local = local
        this.hints = hints
        this.mode = mode
        if (scope == null) {
            val s = CoroutineScope(SupervisorJob() + io)
            scope = s
            if (!openServer(s)) return@withLock
            s.launch { discovery.peers.collect { onDiscovered(it) } }
            s.launch { network.changes.collect { onNetworkChange() } }
            s.launch { permissionWatch() }
            config.debugPeersFile?.let { file -> s.launch { debugPeersLoop(file) } }
            val missing = network.missingPermissions()
            diagnostics.log(
                "started: listening on port $listeningPort, local network ${if (network.hasLocalNetwork()) "yes" else "no"}" +
                    (if (missing.isEmpty()) "" else ", permission missing: ${missing.joinToString { it.substringAfterLast('.') }}"),
            )
        }
        val st = _status.value
        if (st is TransportStatus.Stopped || st is TransportStatus.Unavailable || st is TransportStatus.PermissionsMissing) _status.value = baseStatus()
        applyMode()
    }

    /**
     * Android 17: without `ACCESS_LOCAL_NETWORK` nothing on the LAN works and nothing says why. The transport reports
     * [TransportStatus.PermissionsMissing] (the group screens offer "Allow") and starts as soon as the permission is there, also
     * when it is granted in the system settings, without a restart (a restart would end an open invitation).
     */
    private suspend fun permissionWatch() {
        while (currentCoroutineContext().isActive) {
            delay(permissionPollMs)
            if (_status.value is TransportStatus.PermissionsMissing && network.missingPermissions().isEmpty()) {
                diagnostics.log("local network permission granted: starting discovery")
                onNetworkChange()
            }
        }
    }

    /**
     * e2e E2E-3: after airplane mode the advert, the discovery and a dial loop deep in its back-off stayed as they were (NSD and the
     * beacon socket belong to the network that went away). Now everything is restarted and every dial loop retries at once.
     */
    private suspend fun onNetworkChange() {
        networkEpoch.value = networkEpoch.value + 1
        announcedAt.clear()
        lock.withLock {
            if (scope == null) return@withLock
            diagnostics.throttled("net-change", 2_000) { "network changed: re-advertising, rediscovering, redialling" }
            val st = _status.value
            if (st is TransportStatus.Unavailable || st == TransportStatus.Ready || st is TransportStatus.PermissionsMissing) _status.value = baseStatus()
            runCatching { discovery.stopDiscovery(); discovery.stopAdvertising() }
            applyMode()
        }
    }

    private fun baseStatus(): TransportStatus {
        val missing = network.missingPermissions()
        if (missing.isNotEmpty()) return TransportStatus.PermissionsMissing(missing)
        return if (network.hasLocalNetwork()) TransportStatus.Ready else TransportStatus.Unavailable(TransportStatus.Unavailable.Reason.NO_NETWORK)
    }

    private fun openServer(s: CoroutineScope): Boolean {
        val ss = try {
            serverSocketFactory(config.fixedPort)
        } catch (e: IOException) {
            _status.value = TransportStatus.Unavailable(TransportStatus.Unavailable.Reason.FAILED, "cannot listen on port ${config.fixedPort}: ${e.message}")
            scope?.cancel(); scope = null
            return false
        }
        server = ss
        listeningPort = ss.localPort
        s.launch { acceptLoop(ss) }
        return true
    }

    override suspend fun setDutyMode(mode: DutyMode) = lock.withLock {
        this.mode = mode
        if (scope != null) applyMode()
    }

    /** Advertising on in every mode but IDLE; discovery duty-cycled like Nearby (design 3.6). */
    private fun applyMode() {
        dutyJob?.cancel()
        val s = scope ?: return
        val l = local ?: return
        if (mode == DutyMode.IDLE || _status.value is TransportStatus.PermissionsMissing) {
            // without the local network permission every send fails (EPERM) and NSD refuses; started by permissionWatch()
            discovery.stopAdvertising(); discovery.stopDiscovery()
            return
        }
        discovery.startAdvertising(LanBeacon(l.hint, l.memberHint, listeningPort))
        val cycle = when (mode) {
            DutyMode.FULL -> null
            DutyMode.DISCOVER_BURST -> DISCOVER_ON_MS to 7_000L
            DutyMode.DISCOVER_DUTY -> DISCOVER_ON_MS to 22_000L
            // alone for over 10 minutes (and the engine's slow cycle): still looking, 8 s on / 52 s off like Nearby. It used to stop
            // discovery here, so two LAN-only phones that had been apart for 10 minutes never found each other again.
            DutyMode.ALONE -> DISCOVER_ON_MS to 52_000L
            else -> {
                discovery.stopDiscovery()
                return
            }
        }
        if (cycle == null) {
            discovery.startDiscovery()
        } else {
            dutyJob = s.launch {
                while (isActive) {
                    discovery.startDiscovery(); delay(cycle.first)
                    discovery.stopDiscovery(); delay(cycle.second)
                }
            }
        }
    }

    /** Debug-only manual connect: dials every `host:port` line of [file] (see [LanConfig.debugPeersFile]). */
    private suspend fun debugPeersLoop(file: java.io.File) {
        while (currentCoroutineContext().isActive) {
            val lines = withContext(io) { runCatching { file.readLines() }.getOrDefault(emptyList()) }
            for (line in lines) {
                val (host, port) = parsePeerId(line.trim()) ?: continue
                connect(PeerRef(TransportId.LAN, formatPeerId(host, port)))
            }
            delay(config.debugPeersPollMs)
        }
    }

    // --- discovery -------------------------------------------------------------------------------------------

    private suspend fun onDiscovered(ad: LanPeerAd) {
        val l = local ?: return
        if (ad.hint !in hints) return
        if (ad.port == listeningPort && ad.memberHint.contentEquals(l.memberHint) && ad.hint == l.hint) return // ourselves
        diagnostics.throttled("found:${ad.dialId}") { "peer of this group found at ${ad.dialId}" }
        val peerId = ad.dialId
        val now = nowMs()
        discoveredAt[peerId] = now
        discoveredHint[peerId] = ad.hint
        val last = announcedAt[peerId]
        if (last != null && now - last < REANNOUNCE_MS) return
        announcedAt[peerId] = now
        _events.emit(TransportEvent.PeerFound(PeerRef(TransportId.LAN, peerId, ad.host), ad.hint, ad.memberHint))
    }

    // --- links ---------------------------------------------------------------------------------------------------

    override suspend fun connect(peer: PeerRef) {
        val s = scope ?: return
        val (host, port) = parsePeerId(peer.id) ?: return
        val peerId = formatPeerId(host, port)
        if (!discoveredAt.containsKey(peerId)) manualPeers += peerId
        if (links.values.any { it.peerId == peerId && it.outgoing }) return
        // e2e E2E-3: a map entry left behind (a loop started on a scope stop() was cancelling, or a loop that ended before its entry
        // was written) made every later connect() a no-op for that peer: no dial, no SYN, for good. A loop must be alive and have done
        // something recently to count; the entry is written before the loop runs and removed only by that same loop.
        val running = dialing[peerId]
        if (running != null && running.isActive && nowMs() - (dialProgress[peerId] ?: Long.MIN_VALUE / 2) < STALE_DIAL_MS) return
        running?.cancel()
        val job = s.launch(start = CoroutineStart.LAZY) { dialLoop(host, port, peerId) }
        dialing[peerId] = job; dialProgress[peerId] = nowMs()
        job.start()
    }

    /** Test hook: a dial entry whose loop never ran (the race of a connect() with stop(), see [connect]). */
    internal fun injectStaleDialForTest(peerId: String) { dialing[peerId] = Job().also { it.cancel() } }

    private suspend fun dialLoop(host: String, port: Int, peerId: String) {
        val self = currentCoroutineContext()[Job]
        val backoff = ExponentialBackoff(random = random)
        val firstFailureAt = nowMs()
        try {
            while (currentCoroutineContext().isActive) {
                dialProgress[peerId] = nowMs()
                val ended = try {
                    tryDial(host, port, peerId)?.let { runLink(it, peerId, outgoing = true) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null // anything unexpected counts as one failed attempt; the loop goes on
                }
                if (ended != null) {
                    if (ended.closedByUs) return
                    if (ended.wasHealthy) backoff.reset()
                }
                if (scope?.isActive != true) return
                if (!manualPeers.contains(peerId) && nowMs() - firstFailureAt > config.redialWindowMs) return
                // a network change (airplane mode off, Wi-Fi back) ends the wait at once
                val epoch = networkEpoch.value
                val woke = withTimeoutOrNull(backoff.next()) { networkEpoch.first { it != epoch } } != null
                if (woke) backoff.reset()
            }
        } finally {
            if (self != null) dialing.remove(peerId, self)
        }
    }

    private suspend fun tryDial(host: String, port: Int, peerId: String): Socket? = withContext(io) {
        // e2e E2E-3: on Android the socket is bound to the Wi-Fi `Network` when it is created, and that throws once the network is
        // gone; it used to be outside the try, so the exception ended the dial loop
        val socket = try {
            network.socketFactoryFor(host).createSocket()
        } catch (e: IOException) {
            dialFailed(peerId, e); return@withContext null
        } catch (e: RuntimeException) {
            dialFailed(peerId, e); return@withContext null
        }
        try {
            socket.connect(InetSocketAddress(host, port), config.connectTimeoutMs.toInt())
            isolationTimeouts.clear()
            socket
        } catch (e: SocketTimeoutException) {
            dialFailed(peerId, e)
            noteConnectTimeout(peerId)
            runCatching { socket.close() }
            null
        } catch (e: IOException) {
            // Refused / unreachable: the host answered or the route is missing; not isolation.
            dialFailed(peerId, e)
            runCatching { socket.close() }
            null
        } catch (e: RuntimeException) {
            dialFailed(peerId, e)
            runCatching { socket.close() }
            null
        }
    }

    /**
     * Hands an event to the core, or gives up after [LanConfig.readTimeoutMs]: a consumer that takes nothing for that long must not
     * keep a link's reader (and its dial loop) suspended for good (e2e E2E-3: a dial loop stuck in `emit` never redialled).
     */
    private suspend fun emitBounded(ev: TransportEvent) {
        if (_events.tryEmit(ev)) return
        withTimeoutOrNull(config.readTimeoutMs) { _events.emit(ev) } ?: throw IOException("events not taken")
    }

    private fun dialFailed(peerId: String, e: Throwable) =
        diagnostics.throttled("dial-fail:$peerId", 30_000) { "dial $peerId failed: ${LanDiagnostics.describe(e)}" }

    /** Heuristic: several distinct discovered peers whose SYN is silently dropped, and no link ever worked. */
    private fun noteConnectTimeout(peerId: String) {
        if (everLinked || manualPeers.contains(peerId)) return
        isolationTimeouts += peerId
        if (isolationTimeouts.size >= config.isolationSuspectAfter) {
            diagnostics.throttled("isolation") { "client isolation suspected: ${isolationTimeouts.size} peers time out" }
            _status.value = TransportStatus.Unavailable(
                TransportStatus.Unavailable.Reason.CLIENT_ISOLATION_SUSPECTED,
                "${isolationTimeouts.size} phones were found on this network but none accepted a connection",
            )
        }
    }

    private suspend fun acceptLoop(ss: ServerSocket) {
        while (currentCoroutineContext().isActive) {
            val socket = try {
                withContext(io) { ss.accept() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                return // server closed by stop()
            }
            val full = links.size >= config.maxLinks
            if (full || pendingHellos.incrementAndGet() > config.maxPendingHellos) {
                if (!full) pendingHellos.decrementAndGet()
                runCatching { socket.close() }; continue
            }
            val s = scope ?: run { pendingHellos.decrementAndGet(); socket.close(); return }
            s.launch {
                runLink(socket, "${socket.inetAddress?.hostAddress}:${socket.port}", outgoing = false, pending = true)
            }
        }
    }

    private class LinkEnd(val closedByUs: Boolean, val wasHealthy: Boolean)

    /** Runs one connected socket to its end: hello gate, LinkUp, read loop; always emits LinkDown if LinkUp was sent. */
    private suspend fun runLink(socket: Socket, peerId: String, outgoing: Boolean, pending: Boolean = false): LinkEnd {
        val l = local
        val s = scope ?: run { runCatching { socket.close() }; return LinkEnd(true, false) }
        val startedAt = nowMs()
        socket.tcpNoDelay = true
        runCatching { socket.keepAlive = true }
        socket.soTimeout = config.helloTimeoutMs.toInt()
        val linkId = LinkId("lan:${linkCounter.incrementAndGet()}:${random.nextInt().toUInt().toString(16)}")
        val link = LanLink(linkId, socket, peerId, outgoing, config, io)
        var up = false
        var reason = "closed"
        var pendingHeld = pending
        fun releasePending() { if (pendingHeld) { pendingHeld = false; pendingHellos.decrementAndGet() } }
        // soTimeout only bounds one read: a peer trickling a byte at a time would hold the I/O thread, so the whole hello has a deadline
        val helloDeadline = s.launch { delay(config.helloTimeoutMs); link.closeSocket() }
        try {
            if (l == null) return LinkEnd(false, false)
            val out = socket.getOutputStream()
            val reader = LanFraming.Reader(socket.getInputStream(), config.maxFrameBytes)
            // Dialling: present the hint the peer was discovered with (it accepts that one, it advertises it); our own advert only
            // for a peer never discovered (manual host:port). Answering: our advert, which the dialer discovered us with.
            val myHint = if (outgoing) discoveredHint[peerId] ?: l.hint else l.hint
            val hello = withContext(io) {
                LanFraming.write(out, LanHello(myHint, l.memberHint).encode())
                reader.read()
            }?.let { LanHello.parse(it) }
            if (hello == null) { reason = "bad hello"; return LinkEnd(false, false) }
            if (hello.hint !in hints) { reason = "unknown group"; return LinkEnd(false, false) }
            helloDeadline.cancel(); releasePending()
            socket.soTimeout = config.readTimeoutMs.toInt()
            links[linkId.value] = link
            everLinked = true
            isolationTimeouts.clear()
            if (_status.value is TransportStatus.Unavailable) _status.value = baseStatus()
            up = true
            // A manually dialled peer (debug host:port, developer options) was never announced by discovery, so the core
            // never learned its hint: a join attempt only takes over a link to a peer it saw with the join hint. Announce
            // it now, from its hello, before the link comes up (connect() is idempotent while this dial runs).
            if (outgoing && peerId in manualPeers) {
                discoveredHint.putIfAbsent(peerId, hello.hint) // its redials present the peer's own hint from now on
                emitBounded(TransportEvent.PeerFound(PeerRef(TransportId.LAN, peerId, parsePeerId(peerId)?.first), hello.hint, hello.memberHint))
            }
            val peer = PeerRef(TransportId.LAN, peerId, null)
            diagnostics.log("link up ${if (outgoing) "to" else "from"} $peerId")
            emitBounded(TransportEvent.LinkUp(linkId, peer, incoming = !outgoing, authDigits = null))
            val writer = s.launch { link.writeLoop() }
            try {
                withContext(io) {
                    while (true) {
                        val body = reader.read() ?: break
                        if (outgoing) dialProgress[peerId] = nowMs()
                        emitBounded(TransportEvent.Frame(linkId, body))
                    }
                }
                reason = "peer closed"
            } finally {
                writer.cancel()
            }
        } catch (e: CancellationException) {
            reason = "stopped"; throw e
        } catch (e: SocketTimeoutException) {
            reason = "timeout"
        } catch (e: FrameException) {
            reason = "bad frame: ${e.message}"
        } catch (e: IOException) {
            reason = if (link.closedByUs) "closed" else "io: ${e.message}"
        } finally {
            helloDeadline.cancel(); releasePending()
            link.closeSocket()
            links.remove(linkId.value)
            if (!up && reason != "closed" && reason != "stopped") diagnostics.throttled("hello:$peerId", 30_000) { "link with $peerId refused before it came up: $reason" }
            if (up) {
                diagnostics.log("link down with $peerId: $reason")
                val down = TransportEvent.LinkDown(linkId, reason)
                // a lost LinkDown leaves the core with a dead link until its heartbeat timeout (up to a minute)
                if (!_events.tryEmit(down)) withContext(kotlinx.coroutines.NonCancellable) { withTimeoutOrNull(2_000) { _events.emit(down) } }
            }
        }
        return LinkEnd(link.closedByUs, up && nowMs() - startedAt > HEALTHY_MS)
    }

    override suspend fun send(link: LinkId, frame: ByteArray): Boolean {
        val l = links[link.value] ?: return false
        if (frame.size > config.maxFrameBytes) return false
        val ok = withTimeoutOrNull(config.sendTimeoutMs) { l.queue.send(frame); true } ?: false
        if (!ok) l.closeSocket() // a peer that does not drain for the whole send timeout is dead
        return ok
    }

    override suspend fun close(link: LinkId) {
        links.remove(link.value)?.let { it.closedByUs = true; it.closeSocket() }
    }

    override suspend fun stop() {
        val s: CoroutineScope?
        lock.withLock {
            s = scope; scope = null
            dutyJob?.cancel(); dutyJob = null
            runCatching { server?.close() }; server = null
            runCatching { discovery.stopAdvertising(); discovery.stopDiscovery() }
            local = null; listeningPort = 0
        }
        // Forget the links at once: the readers remove them only when their coroutines unwind, and a send()
        // racing that window would still queue a frame on a dead link and report success.
        // ArrayList(values), not values.toList(): toList() on a one-element concurrent collection does size() then iterator().next(), and a
        // reader unwinding in between (it removes its own link) made stop() throw NoSuchElementException.
        ArrayList(links.values).also { links.clear() }.forEach { it.closedByUs = true; it.closeSocket() }
        s?.cancel()
        dialing.clear(); dialProgress.clear(); manualPeers.clear(); discoveredAt.clear(); discoveredHint.clear(); announcedAt.clear(); isolationTimeouts.clear()
        everLinked = false
        _status.value = TransportStatus.Stopped
    }

    /** One TCP connection with a bounded write queue; the writer coroutine also emits keepalives and enforces the stall timeout. */
    private class LanLink(val id: LinkId, val socket: Socket, val peerId: String, val outgoing: Boolean, val config: LanConfig, val io: CoroutineDispatcher) {
        val queue = Channel<ByteArray>(capacity = 64)
        @Volatile var closedByUs = false

        fun closeSocket() { runCatching { socket.close() } }

        suspend fun writeLoop() {
            try {
                // inside the try: a link closed before its writer starts throws here, and that used to escape as an uncaught exception
                val out = socket.getOutputStream()
                while (true) {
                    val next = withTimeoutOrNull(config.keepaliveMs) { queue.receive() }
                    val bytes = if (next == null) LanFraming.KEEPALIVE else LanFraming.encode(next, config.maxFrameBytes)
                    withContext(io) { writeWithWatchdog(out, bytes) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                closeSocket()
            }
        }

        private suspend fun writeWithWatchdog(out: java.io.OutputStream, bytes: ByteArray) = kotlinx.coroutines.coroutineScope {
            val wd = launch { delay(config.writeStallMs); closeSocket() }
            try { out.write(bytes); out.flush() } finally { wd.cancel() }
        }
    }

    companion object {
        /** Design 3.1: the sync layer's frames are at most 32 000 bytes. */
        const val MAX_FRAME_ADVERTISED = 32_000
        private const val DISCOVER_ON_MS = 8_000L
        private const val REANNOUNCE_MS = 20_000L
        private const val HEALTHY_MS = 10_000L
        /** A dial loop that made no attempt and read no frame for this long is considered stuck (backoff 60 s + connect + read timeout). */
        private const val STALE_DIAL_MS = 3 * 60_000L
    }
}
