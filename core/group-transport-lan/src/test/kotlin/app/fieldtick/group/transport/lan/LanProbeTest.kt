package app.fieldtick.group.transport.lan

import app.fieldtick.group.DutyMode
import app.fieldtick.group.PeerRef
import app.fieldtick.group.TransportEvent
import app.fieldtick.group.TransportStatus
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Test
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import javax.net.SocketFactory

/**
 * The unicast probe that finds a phone without mDNS or multicast (a hotspot client probing its gateway), on loopback: wire
 * format, the answer, both directions of discovery, and two whole [LanTransport]s linking from it.
 */
class LanProbeTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val closeables = mutableListOf<() -> Unit>()
    private val loop = InetAddress.getLoopbackAddress()

    @After fun tearDown() { closeables.forEach { runCatching { it() } }; scope.cancel() }

    private fun freeUdpPort(): Int = DatagramSocket(0, loop).use { it.localPort }

    /** A beacon discovery on [port] that probes [peerPort] on loopback (standing in for "the gateway"); no interfaces, so no multicast. */
    private val diag = LanDiagnostics()

    private fun discovery(port: Int, peerPort: Int?) = MulticastBeaconDiscovery(
        intervalMs = 200, port = port, interfaces = { emptyList() }, diagnostics = diag,
        extraProbeTargets = { listOfNotNull(peerPort?.let { InetSocketAddress(loop, it) }) },
    ).also { d -> closeables += { d.close() } }

    private fun collect(d: LanDiscovery): Channel<LanPeerAd> {
        val ch = Channel<LanPeerAd>(Channel.UNLIMITED)
        scope.launch { d.peers.collect { ch.trySend(it) } }
        return ch
    }

    @Test fun probeWireFormat() {
        val b = LanBeacon(hintOf(3), byteArrayOf(1, 2, 3, 4), 40_001)
        val bytes = LanProbe(b, 47_771).encode()
        assertThat(bytes).hasLength(LanProbe.SIZE)
        assertThat(bytes.size).isGreaterThan(LanBeacon.SIZE) // the answer (a beacon) is never larger than the probe
        val p = LanProbe.parse(bytes)!!
        assertThat(p.beacon.hint).isEqualTo(b.hint)
        assertThat(p.beacon.memberHint).isEqualTo(b.memberHint)
        assertThat(p.beacon.port).isEqualTo(40_001)
        assertThat(p.replyPort).isEqualTo(47_771)
        // a beacon is not a probe and the other way round; truncated, padded or zero ports are rejected
        assertThat(LanProbe.parse(b.encode())).isNull()
        assertThat(LanBeacon.parse(bytes)).isNull()
        assertThat(LanProbe.parse(bytes, bytes.size - 1)).isNull()
        assertThat(LanProbe.parse(bytes + 0)).isNull()
        assertThat(LanProbe.parse(LanProbe(b, 1).encode().also { it[it.size - 1] = 0; it[it.size - 2] = 0 })).isNull()
        assertThat(LanBeacon.parse(ByteArray(64), LanBeacon.SIZE)).isNull()
    }

    @Test fun oneProbeTellsBothPhonesAboutEachOther() = runBlocking {
        val portA = freeUdpPort(); val portB = freeUdpPort()
        val a = discovery(portA, peerPort = portB) // the hotspot client: probes its gateway
        val b = discovery(portB, peerPort = null) // the hotspot host: only answers
        val heardByA = collect(a); val heardByB = collect(b)
        b.startAdvertising(LanBeacon(hintOf(1), byteArrayOf(0, 0, 0, 2), 5002))
        delay(300) // B's socket is open
        a.startAdvertising(LanBeacon(hintOf(1), byteArrayOf(0, 0, 0, 1), 5001))
        a.startDiscovery()
        val bSawA = withTimeout(5_000) { heardByB.receive() }
        assertThat(bSawA.port).isEqualTo(5001)
        assertThat(bSawA.memberHint).isEqualTo(byteArrayOf(0, 0, 0, 1))
        assertThat(bSawA.host).isEqualTo(loop.hostAddress)
        val aSawB = withTimeout(5_000) { heardByA.receive() }
        assertThat(aSawB.port).isEqualTo(5002)
        assertThat(aSawB.hint).isEqualTo(hintOf(1))
    }

    @Test fun aPhoneThatIsNotAdvertisingDoesNotAnswer() = runBlocking {
        val portA = freeUdpPort(); val portB = freeUdpPort()
        val a = discovery(portA, peerPort = portB)
        val b = discovery(portB, peerPort = null)
        val heardByA = collect(a); val heardByB = collect(b)
        b.startDiscovery() // listening, but no advert
        delay(300)
        a.startAdvertising(LanBeacon(hintOf(1), byteArrayOf(0, 0, 0, 1), 5001))
        a.startDiscovery()
        withTimeout(5_000) { heardByB.receive() } // the probe arrived
        assertThat(withTimeoutOrNull(1_000) { heardByA.receive() }).isNull()
    }

    @Test fun twoTransportsLinkUpFromAProbeAlone() = runBlocking {
        val portA = freeUdpPort(); val portB = freeUdpPort()
        val cfg = LanConfig(keepaliveMs = 200, readTimeoutMs = 2_000, helloTimeoutMs = 1_000, connectTimeoutMs = 1_000)
        val hint = hintOf(7)
        val a = LanTransport(cfg, discovery(portA, peerPort = portB), FakeNetwork(SocketFactory.getDefault()))
        val b = LanTransport(cfg, discovery(portB, peerPort = null), FakeNetwork(SocketFactory.getDefault()))
        closeables += { runBlocking { a.stop(); b.stop() } }
        val pa = EventProbe(a, scope); val pb = EventProbe(b, scope)
        b.start(advert(hint, 2), setOf(hint), DutyMode.FULL)
        a.start(advert(hint, 1), setOf(hint), DutyMode.FULL)
        // both learn of the other: B from A's probe, A from B's answer
        val foundByA = pa.next<TransportEvent.PeerFound>(5_000)
        val foundByB = pb.next<TransportEvent.PeerFound>(5_000)
        assertThat(foundByA.peer.id).isEqualTo("${loop.hostAddress}:${b.listeningPort}")
        assertThat(foundByB.peer.id).isEqualTo("${loop.hostAddress}:${a.listeningPort}")
        // the core would dial now; either side may (here the client)
        a.connect(PeerRef(foundByA.peer.transport, foundByA.peer.id))
        assertThat(pa.next<TransportEvent.LinkUp>().incoming).isFalse()
        assertThat(pb.next<TransportEvent.LinkUp>().incoming).isTrue()
        assertThat(a.diagnostics.snapshot().joinToString("\n")).contains("link up to")
    }

    @Test fun withoutTheLocalNetworkPermissionNothingStartsUntilItIsGranted() = runBlocking {
        val net = object : LanNetwork {
            @Volatile var missing = listOf("android.permission.ACCESS_LOCAL_NETWORK")
            override fun socketFactory(): SocketFactory = SocketFactory.getDefault()
            override fun hasLocalNetwork() = true
            override fun missingPermissions() = missing
        }
        val d = FakeDiscovery()
        val t = LanTransport(LanConfig(), d, net, permissionPollMs = 50)
        closeables += { runBlocking { t.stop() } }
        val hint = hintOf(1)
        t.start(advert(hint, 1), setOf(hint), DutyMode.FULL)
        assertThat(t.status.value).isEqualTo(TransportStatus.PermissionsMissing(listOf("android.permission.ACCESS_LOCAL_NETWORK")))
        assertThat(d.log.map { it.first }).doesNotContain("adv+")
        assertThat(d.log.map { it.first }).doesNotContain("disc+")
        net.missing = emptyList() // granted (the group's request, or the system settings)
        withTimeout(3_000) { while (t.status.value != TransportStatus.Ready) delay(20) }
        withTimeout(3_000) { while ("disc+" !in d.log.map { it.first }) delay(20) }
        assertThat(d.advertised?.port).isEqualTo(t.listeningPort)
        assertThat(t.diagnostics.snapshot().joinToString("\n")).contains("permission missing: ACCESS_LOCAL_NETWORK")
    }

    @Test fun eachDialUsesTheSocketsForItsDestination() = runBlocking {
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        val net = object : LanNetwork {
            override fun socketFactory(): SocketFactory = error("the destination-less factory must not be used for a dial")
            override fun socketFactoryFor(host: String): SocketFactory { asked += host; return FailingSocketFactory(timeout = false) }
            override fun hasLocalNetwork() = true
        }
        val t = LanTransport(LanConfig(), FakeDiscovery(), net)
        closeables += { runBlocking { t.stop() } }
        t.start(advert(hintOf(1), 1), setOf(hintOf(1)), DutyMode.FULL)
        t.connect(PeerRef(app.fieldtick.group.TransportId.LAN, "10.42.17.55:4000"))
        withTimeout(3_000) { while (asked.isEmpty()) delay(20) }
        assertThat(asked.first()).isEqualTo("10.42.17.55")
    }
}
