package app.fieldtick.group.transport.lan

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
 * UDP multicast beacon, the fallback discovery when mDNS is unreliable (design 3.3). While advertising it sends a
 * [LanBeacon] every [intervalMs]; while discovering it listens on the beacon group. [multicastLock] is acquired while
 * listening (Android drops multicast packets without a `WifiManager.MulticastLock`).
 */
class MulticastBeaconDiscovery(
    private val multicastLock: MulticastLockHandle = MulticastLockHandle.None,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val intervalMs: Long = 4_000,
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
    private var sender: Job? = null
    private var listener: Job? = null
    private var listenSocket: MulticastSocket? = null

    @Synchronized
    override fun startAdvertising(ad: LanBeacon) {
        sender?.cancel()
        val payload = ad.encode()
        // e2e E2E-3: one failed send (no route in airplane mode, a network change) used to end the beacon for good; each round now
        // opens what it needs and a failure only skips that round
        sender = scope.launch {
            val target = runCatching { InetSocketAddress(InetAddress.getByName(LanBeacon.GROUP_ADDRESS), LanBeacon.PORT) }.getOrNull() ?: return@launch
            while (isActive) {
                runCatching {
                    val iface = multicastInterface()
                    if (iface != null) MulticastSocket().apply { networkInterface = iface }.use { it.send(DatagramPacket(payload, payload.size, target)) }
                    else DatagramSocket().use { it.send(DatagramPacket(payload, payload.size, target)) }
                }
                delay(intervalMs)
            }
        }
    }

    @Synchronized
    override fun stopAdvertising() { sender?.cancel(); sender = null }

    @Synchronized
    override fun startDiscovery() {
        if (listener?.isActive == true) return
        multicastLock.acquire()
        listener = scope.launch {
            try {
                // e2e E2E-3: a socket error (the network went away) used to end listening for good while the transport thought it was
                // discovering; the socket is reopened (on the interface of the moment) until discovery stops
                while (isActive) {
                    var socket: MulticastSocket? = null
                    try {
                        socket = MulticastSocket(null).apply {
                            reuseAddress = true
                            bind(InetSocketAddress(LanBeacon.PORT))
                            soTimeout = 1_000
                            val group = InetSocketAddress(InetAddress.getByName(LanBeacon.GROUP_ADDRESS), LanBeacon.PORT)
                            val iface = multicastInterface()
                            if (iface != null) joinGroup(group, iface) else @Suppress("DEPRECATION") joinGroup(group.address)
                        }
                        synchronized(this@MulticastBeaconDiscovery) { listenSocket = socket }
                        val buf = ByteArray(64)
                        while (isActive) {
                            val packet = DatagramPacket(buf, buf.size)
                            try { socket.receive(packet) } catch (e: SocketTimeoutException) { continue }
                            val beacon = LanBeacon.parse(buf, packet.length) ?: continue
                            val host = packet.address?.hostAddress?.substringBefore('%') ?: continue
                            _peers.tryEmit(LanPeerAd(host, beacon.port, beacon.hint, beacon.memberHint))
                        }
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                    } finally {
                        runCatching { socket?.close() }
                    }
                    delay(LISTEN_RETRY_MS)
                }
            } finally {
                multicastLock.release()
            }
        }
    }

    @Synchronized
    override fun stopDiscovery() {
        listener?.cancel(); listener = null
        runCatching { listenSocket?.close() }; listenSocket = null
    }

    override fun close() { stopAdvertising(); stopDiscovery(); scope.cancel() }

    private companion object { const val LISTEN_RETRY_MS = 3_000L }

    private fun multicastInterface(): NetworkInterface? = runCatching {
        NetworkInterface.getNetworkInterfaces().asSequence().firstOrNull { ni ->
            ni.isUp && !ni.isLoopback && ni.supportsMulticast() && !ni.name.startsWith("rmnet") && !ni.name.startsWith("ccmni") &&
                ni.inetAddresses.asSequence().any { it is java.net.Inet4Address && it.isSiteLocalAddress }
        }
    }.getOrNull()
}

/** Fans one set of discovery controls out to several mechanisms and merges what they hear. */
class CompositeLanDiscovery(private val parts: List<LanDiscovery>) : LanDiscovery {
    override val peers: Flow<LanPeerAd> = kotlinx.coroutines.flow.merge(*parts.map { it.peers }.toTypedArray())
    override fun startAdvertising(ad: LanBeacon) = parts.forEach { it.startAdvertising(ad) }
    override fun stopAdvertising() = parts.forEach { it.stopAdvertising() }
    override fun startDiscovery() = parts.forEach { it.startDiscovery() }
    override fun stopDiscovery() = parts.forEach { it.stopDiscovery() }
    override fun close() = parts.forEach { it.close() }
}
