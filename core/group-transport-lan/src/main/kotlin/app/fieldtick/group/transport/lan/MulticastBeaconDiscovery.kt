package app.fieldtick.group.transport.lan

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/**
 * UDP discovery that does not depend on mDNS (design 3.3), three ways at once:
 *
 * 1. **Multicast beacon**: a [LanBeacon] to 239.255.70.71:47771 every [intervalMs], on EVERY eligible interface
 *    ([LanInterfaces.eligible]: Wi-Fi, the phone's own hotspot interface, Ethernet; never cellular or VPN). It used to go out on
 *    the first interface with a private address only, which on a phone sharing a hotspot could be the wrong one (a VPN `tun`,
 *    the Wi-Fi), and the listener joined the group on that one interface only.
 * 2. **Directed broadcast** of the same beacon (x.y.z.255) on each interface: some hotspots and drivers pass broadcast where
 *    they drop multicast.
 * 3. **Unicast probe** ([LanProbe]) while discovering: to the default gateway (on a phone hotspot the gateway is the sharing
 *    phone) every round and, every [sweepEveryMs], to every host of each /24-or-narrower local subnet. A phone that is
 *    advertising answers a probe from its own subnet with its beacon, unicast; both learn of each other from one exchange.
 *
 * One UDP socket on [port] is open while advertising OR discovering (a duty-cycled phone must still answer probes between its
 * discovery windows); the multicast lock is held only while discovering (Android drops multicast to the app without a
 * `WifiManager.MulticastLock`). Everything heard goes to [peers]; the transport filters by hint.
 */
class MulticastBeaconDiscovery(
    private val multicastLock: MulticastLockHandle = MulticastLockHandle.None,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val intervalMs: Long = 4_000,
    private val port: Int = LanBeacon.PORT,
    /** The interfaces to use, re-read every round (hotspot switched on, Wi-Fi roamed). */
    private val interfaces: () -> List<LanIface> = LanInterfaces::eligibleNow,
    /** Default gateways of the Wi-Fi/Ethernet networks this phone is a client of (Android: `LinkProperties` routes). */
    private val gateways: () -> List<InetAddress> = { emptyList() },
    /** Binds a socket to the platform network of the named interface (Android: `Network.bindSocket`); a no-op elsewhere. */
    private val bindToInterface: (DatagramSocket, String) -> Unit = { _, _ -> },
    private val diagnostics: LanDiagnostics? = null,
    private val sweepEveryMs: Long = 60_000,
    /** Extra unicast probe targets (tests: a peer on loopback). */
    private val extraProbeTargets: () -> List<InetSocketAddress> = { emptyList() },
    private val nowMs: () -> Long = System::currentTimeMillis,
    /** Every interface the kernel reports, eligible or not: logged on each change, so a report shows why one was left out. */
    private val allInterfaces: () -> List<LanIface> = LanInterfaces::system,
) : LanDiscovery {
    /** Acquire/release of the platform multicast lock, injected so this class has no Android dependency. */
    interface MulticastLockHandle {
        fun acquire()
        fun release()
        object None : MulticastLockHandle { override fun acquire() {}; override fun release() {} }
    }

    private val scope = CoroutineScope(SupervisorJob() + io)
    private val _peers = MutableSharedFlow<LanPeerAd>(extraBufferCapacity = 128)
    override val peers: Flow<LanPeerAd> = _peers.asSharedFlow()

    private var advert: LanBeacon? = null
    private var discovering = false
    private var sender: Job? = null
    private var receiver: Job? = null
    private var socket: MulticastSocket? = null
    private var lockHeld = false
    private var lastSweepMs = Long.MIN_VALUE / 2
    /** Last answer per prober address: at most one per [REPLY_EVERY_MS], so a flood of probes cannot make this phone a sender. */
    private val repliedAt = HashMap<InetAddress, Long>()

    @Synchronized
    override fun startAdvertising(ad: LanBeacon) {
        advert = ad
        sender?.cancel()
        sender = scope.launch { sendLoop() }
        ensureReceiver()
    }

    @Synchronized
    override fun stopAdvertising() {
        advert = null
        sender?.cancel(); sender = null
        ensureReceiver()
    }

    @Synchronized
    override fun startDiscovery() {
        if (discovering) return
        discovering = true
        if (!lockHeld) { multicastLock.acquire(); lockHeld = true }
        ensureReceiver()
        // probe at once instead of waiting for the next beacon round (a discovery window is only 8 s)
        scope.launch { runCatching { probeRound() } }
    }

    @Synchronized
    override fun stopDiscovery() {
        discovering = false
        if (lockHeld) { multicastLock.release(); lockHeld = false }
        ensureReceiver()
    }

    override fun close() {
        synchronized(this) { advert = null; discovering = false }
        stopAdvertising(); stopDiscovery(); scope.cancel()
    }

    /** The socket is open while advertising or discovering, and closed when neither. */
    @Synchronized
    private fun ensureReceiver() {
        val wanted = advert != null || discovering
        if (wanted && receiver?.isActive != true) receiver = scope.launch { receiveLoop() }
        if (!wanted) {
            receiver?.cancel(); receiver = null
            runCatching { socket?.close() }; socket = null
        }
    }

    // --- sending -------------------------------------------------------------------------------------------------

    private suspend fun sendLoop() {
        val group = runCatching { InetAddress.getByName(LanBeacon.GROUP_ADDRESS) }.getOrNull() ?: return
        // e2e E2E-3: one failed send (no route in airplane mode, a network change) used to end the beacon for good; each round
        // opens what it needs and a failure only skips that round
        while (currentCoroutineContext().isActive) {
            val ad = synchronized(this) { advert } ?: return
            val payload = ad.encode()
            for (iface in interfaces()) sendBeacon(iface, payload, group)
            if (synchronized(this) { discovering }) runCatching { probeRound() }
            delay(intervalMs)
        }
    }

    private fun sendBeacon(iface: LanIface, payload: ByteArray, group: InetAddress) {
        val ni = runCatching { NetworkInterface.getByName(iface.name) }.getOrNull()
        try {
            MulticastSocket().use { s ->
                runCatching { bindToInterface(s, iface.name) }
                s.broadcast = true
                // a failed multicast send must not cost the broadcast below (some hotspots pass only one of them)
                if (ni != null) runCatching {
                    s.networkInterface = ni
                    s.timeToLive = 1
                    s.send(DatagramPacket(payload, payload.size, group, port))
                }.onFailure { e -> diagnostics?.throttled("mc-fail:${iface.name}") { "multicast on ${iface.name} failed: ${LanDiagnostics.describe(e)}" } }
                for (a in iface.ipv4) {
                    val bc = LanInterfaces.broadcastOf(a) ?: continue
                    runCatching { s.send(DatagramPacket(payload, payload.size, bc, port)) }
                        .onFailure { e -> diagnostics?.throttled("bc-fail:${iface.name}") { "broadcast on ${iface.name} failed: ${LanDiagnostics.describe(e)}" } }
                }
            }
            diagnostics?.throttled("beacon:${iface.name}", 5 * 60_000) { "beacon sent on ${iface.name} ${iface.ipv4.joinToString { "${it.address.hostAddress}/${it.prefix}" }}" }
        } catch (e: Exception) {
            diagnostics?.throttled("beacon-fail:${iface.name}") { "beacon socket on ${iface.name} failed: ${LanDiagnostics.describe(e)}" }
        }
    }

    /** Sends one [LanProbe] to the gateway(s) and, at most every [sweepEveryMs], to the whole local subnet(s). */
    private fun probeRound() {
        val ad = synchronized(this) { advert } ?: return
        val now = nowMs()
        val eligible = interfaces()
        val sweep = synchronized(this) { (now - lastSweepMs >= sweepEveryMs).also { if (it) lastSweepMs = now } }
        val gws = runCatching { gateways() }.getOrDefault(emptyList())
        val targets = LanInterfaces.probeTargets(eligible, gws, sweep, port) + extraProbeTargets()
        if (targets.isEmpty()) return
        val payload = LanProbe(ad, port).encode()
        if (gws.isNotEmpty()) diagnostics?.throttled("probe-gw", 5 * 60_000) { "probing gateway ${gws.joinToString { it.hostAddress ?: "?" }}" + if (sweep) " and subnet sweep (${targets.size} targets)" else "" }
        sendUnicast(targets, payload, eligible)
    }

    /** Unicast [payload] to every target, one socket per interface, bound to that interface's network. */
    private fun sendUnicast(targets: List<InetSocketAddress>, payload: ByteArray, eligible: List<LanIface>) {
        for ((ifaceName, group) in targets.groupBy { t -> LanInterfaces.interfaceFor(t.address, eligible)?.name }) {
            try {
                DatagramSocket().use { s ->
                    if (ifaceName != null) runCatching { bindToInterface(s, ifaceName) }
                    for (t in group) runCatching { s.send(DatagramPacket(payload, payload.size, t)) }
                        .onFailure { e -> diagnostics?.throttled("uc-fail:$ifaceName") { "unicast on ${ifaceName ?: "default"} failed: ${LanDiagnostics.describe(e)}" } }
                }
            } catch (e: Exception) {
                diagnostics?.throttled("uc-sock:$ifaceName") { "unicast socket on ${ifaceName ?: "default"} failed: ${LanDiagnostics.describe(e)}" }
            }
        }
    }

    // --- receiving -----------------------------------------------------------------------------------------------

    private suspend fun receiveLoop() {
        val group = runCatching { InetAddress.getByName(LanBeacon.GROUP_ADDRESS) }.getOrNull()
        // e2e E2E-3: a socket error (the network went away) used to end listening for good while the transport thought it was
        // discovering; the socket is reopened until neither advertising nor discovering
        val self = currentCoroutineContext()[Job]
        while (self?.isActive != false) {
            var s: MulticastSocket? = null
            try {
                val listenPort = port // not `port` inside apply: that is MulticastSocket.getPort() (-1, unconnected)
                s = MulticastSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(listenPort))
                    soTimeout = 1_000
                }
                synchronized(this) { socket = s }
                var joined = join(s, group, emptyMap())
                var lastCheck = nowMs()
                val buf = ByteArray(64)
                while (self?.isActive != false) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        s.receive(packet)
                        handle(buf, packet)
                    } catch (e: SocketTimeoutException) {
                        // fall through to the interface check
                    }
                    if (nowMs() - lastCheck >= IFACE_CHECK_MS) {
                        lastCheck = nowMs()
                        joined = join(s, group, joined)
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (synchronized(this) { advert != null || discovering }) {
                    diagnostics?.throttled("rx-fail") { "beacon socket on :$port failed: ${LanDiagnostics.describe(e)}" }
                }
            } finally {
                runCatching { s?.close() }
            }
            if (!synchronized(this) { advert != null || discovering }) return
            delay(LISTEN_RETRY_MS)
        }
    }

    /**
     * Joins the beacon group on every eligible interface that is not joined yet and leaves the ones that went away (hotspot
     * switched off). Returns the joined set (interface name to the address key it was joined with).
     */
    private fun join(s: MulticastSocket, group: InetAddress?, joined: Map<String, String>): Map<String, String> {
        if (group == null) return joined
        val now = interfaces().associate { it.name to LanInterfaces.key(listOf(it)) }
        if (now == joined) return joined
        val out = HashMap<String, String>()
        val target = InetSocketAddress(group, port)
        for ((name, _) in joined) if (name !in now) runCatching { s.leaveGroup(target, NetworkInterface.getByName(name)) }
        for ((name, key) in now) {
            if (joined[name] == key) { out[name] = key; continue }
            val ni = runCatching { NetworkInterface.getByName(name) }.getOrNull() ?: continue
            if (name in joined) runCatching { s.leaveGroup(target, ni) }
            runCatching { s.joinGroup(target, ni) }
                .onSuccess { out[name] = key }
                .onFailure { e -> diagnostics?.throttled("join-fail:$name") { "multicast join on $name failed: ${LanDiagnostics.describe(e)}" } }
        }
        diagnostics?.let { d ->
            val all = runCatching { allInterfaces() }.getOrDefault(emptyList())
            d.log("interfaces: " + all.joinToString("; ") { i ->
                "${i.name} ${if (i.up) "up" else "down"}${if (i.multicast) " mc" else ""}${if (i.loopback) " lo" else ""} " +
                    i.addrs.joinToString(",") { "${it.address.hostAddress}/${it.prefix}" }.ifEmpty { "-" }
            })
        }
        diagnostics?.log("listening on :$port, multicast joined on ${out.keys.sorted().ifEmpty { listOf("none") }.joinToString()} (${now.values.joinToString(" ")})")
        return out
    }

    @Volatile private var ifaceCache: Pair<Long, List<LanIface>>? = null

    /** [interfaces] at most every [IFACE_CHECK_MS]: enumerating the kernel's interfaces for every received packet is wasteful. */
    private fun cachedInterfaces(): List<LanIface> {
        val now = nowMs()
        ifaceCache?.let { (at, list) -> if (now - at < IFACE_CHECK_MS) return list }
        return interfaces().also { ifaceCache = now to it }
    }

    private fun handle(buf: ByteArray, packet: DatagramPacket) {
        val src = packet.address ?: return
        if (!src.isLoopbackAddress && LanInterfaces.isOwnAddress(src, cachedInterfaces())) return // our own beacon, looped back
        val host = src.hostAddress ?: return
        LanBeacon.parse(buf, packet.length)?.let { b ->
            diagnostics?.throttled("heard:$host") { "beacon from $host:${b.port} group ${LanDiagnostics.shortHint(b.hint.bytes)}" }
            _peers.tryEmit(LanPeerAd(host, b.port, b.hint, b.memberHint))
            return
        }
        val probe = LanProbe.parse(buf, packet.length) ?: return
        diagnostics?.throttled("probe:$host") { "probe from $host:${probe.beacon.port} group ${LanDiagnostics.shortHint(probe.beacon.hint.bytes)}" }
        _peers.tryEmit(LanPeerAd(host, probe.beacon.port, probe.beacon.hint, probe.beacon.memberHint))
        reply(src, probe.replyPort)
    }

    /** Answers a probe with this phone's beacon: only while advertising, only to a sender on one of our subnets, rate-limited. */
    private fun reply(src: InetAddress, replyPort: Int) {
        val ad = synchronized(this) { advert } ?: return
        val eligible = cachedInterfaces()
        if (!src.isLoopbackAddress && LanInterfaces.interfaceFor(src, eligible) == null) return
        val now = nowMs()
        synchronized(repliedAt) {
            val last = repliedAt[src]
            if (last != null && now - last < REPLY_EVERY_MS) return
            if (repliedAt.size > 1_024) repliedAt.clear()
            repliedAt[src] = now
        }
        sendUnicast(listOf(InetSocketAddress(src, replyPort)), ad.encode(), eligible)
    }

    private companion object {
        const val LISTEN_RETRY_MS = 3_000L
        const val IFACE_CHECK_MS = 3_000L
        const val REPLY_EVERY_MS = 1_000L
    }
}

/** Fans one set of discovery controls out to several mechanisms and merges what they hear. */
class CompositeLanDiscovery(private val parts: List<LanDiscovery>) : LanDiscovery {
    override val peers: Flow<LanPeerAd> = kotlinx.coroutines.flow.merge(*parts.map { it.peers }.toTypedArray())
    override fun startAdvertising(ad: LanBeacon) = parts.forEach { runCatching { it.startAdvertising(ad) } }
    override fun stopAdvertising() = parts.forEach { runCatching { it.stopAdvertising() } }
    override fun startDiscovery() = parts.forEach { runCatching { it.startDiscovery() } }
    override fun stopDiscovery() = parts.forEach { runCatching { it.stopDiscovery() } }
    override fun close() = parts.forEach { runCatching { it.close() } }
}
