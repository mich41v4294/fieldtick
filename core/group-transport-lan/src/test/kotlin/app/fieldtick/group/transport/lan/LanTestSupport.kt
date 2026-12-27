package app.fieldtick.group.transport.lan

import app.fieldtick.group.GroupHint
import app.fieldtick.group.GroupTransport
import app.fieldtick.group.LocalAdvert
import app.fieldtick.group.TransportEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import javax.net.SocketFactory

fun hintOf(n: Int) = GroupHint(ByteArray(8) { (n + it).toByte() })
fun advert(hint: GroupHint, mh: Int) = LocalAdvert(hint, byteArrayOf(0, 0, 0, mh.toByte()))

/** Discovery that does nothing but record what the transport asks of it, and lets a test inject peers. */
class FakeDiscovery : LanDiscovery {
    private val _peers = MutableSharedFlow<LanPeerAd>(extraBufferCapacity = 64)
    override val peers: SharedFlow<LanPeerAd> = _peers.asSharedFlow()
    val log = java.util.concurrent.CopyOnWriteArrayList<Pair<String, Long>>()
    @Volatile var clock: () -> Long = { 0L }
    var advertised: LanBeacon? = null
    override fun startAdvertising(ad: LanBeacon) { advertised = ad; log += "adv+" to clock() }
    override fun stopAdvertising() { advertised = null; log += "adv-" to clock() }
    override fun startDiscovery() { log += "disc+" to clock() }
    override fun stopDiscovery() { log += "disc-" to clock() }
    override fun close() {}
    suspend fun hear(ad: LanPeerAd) = _peers.emit(ad)
}

/** Collects a transport's events into a channel so tests can await specific ones with a timeout. */
class EventProbe(transport: GroupTransport, scope: CoroutineScope) {
    val channel = Channel<TransportEvent>(Channel.UNLIMITED)
    init { scope.launch(Dispatchers.Unconfined) { transport.events.collect { channel.trySend(it) } } }

    suspend inline fun <reified T : TransportEvent> next(timeoutMs: Long = 5_000): T = withTimeout(timeoutMs) {
        while (true) { val e = channel.receive(); if (e is T) return@withTimeout e }
        @Suppress("UNREACHABLE_CODE") error("unreachable")
    }
}

/** A socket factory whose connections fail the way a network does: a timeout (SYN dropped) or a refusal. */
class FailingSocketFactory(private val timeout: Boolean, val attemptsAtMs: MutableList<Long> = mutableListOf(), private val now: () -> Long = { 0L }) : SocketFactory() {
    override fun createSocket(): Socket = object : Socket() {
        override fun connect(endpoint: java.net.SocketAddress?, timeout2: Int) {
            attemptsAtMs += now()
            throw if (timeout) java.net.SocketTimeoutException("connect timed out") else java.net.ConnectException("refused")
        }
    }
    override fun createSocket(host: String?, port: Int): Socket = createSocket()
    override fun createSocket(host: String?, port: Int, localHost: java.net.InetAddress?, localPort: Int): Socket = createSocket()
    override fun createSocket(host: java.net.InetAddress?, port: Int): Socket = createSocket()
    override fun createSocket(address: java.net.InetAddress?, port: Int, localAddress: java.net.InetAddress?, localPort: Int): Socket = createSocket()
}

class FakeNetwork(private val factory: SocketFactory, private val local: Boolean = true) : LanNetwork {
    override fun socketFactory(): SocketFactory = factory
    override fun hasLocalNetwork() = local
}

/** A ServerSocket stand-in whose accept() fails at once, so a virtual-time test never blocks on a real accept. */
fun deadServerSocket(port: Int = 4242): (Int) -> ServerSocket = {
    object : ServerSocket() {
        override fun accept(): Socket = throw IOException("fake")
        override fun getLocalPort() = port
    }
}
