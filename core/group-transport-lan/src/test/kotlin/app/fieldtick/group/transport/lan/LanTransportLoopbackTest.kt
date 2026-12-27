package app.fieldtick.group.transport.lan

import app.fieldtick.group.DutyMode
import app.fieldtick.group.PeerRef
import app.fieldtick.group.TransportEvent
import app.fieldtick.group.TransportId
import app.fieldtick.group.TransportStatus
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket

/** Two in-process LanTransports over real localhost sockets: the whole stack below the link layer, no Android. */
class LanTransportLoopbackTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val fastConfig = LanConfig(keepaliveMs = 200, readTimeoutMs = 1_500, helloTimeoutMs = 1_000, connectTimeoutMs = 1_000)
    private lateinit var a: LanTransport
    private lateinit var b: LanTransport
    private lateinit var pa: EventProbe
    private lateinit var pb: EventProbe
    private val hint = hintOf(1)

    @Before fun setUp() {
        a = LanTransport(fastConfig, FakeDiscovery())
        b = LanTransport(fastConfig, FakeDiscovery())
        pa = EventProbe(a, scope)
        pb = EventProbe(b, scope)
    }

    @After fun tearDown() = runBlocking { a.stop(); b.stop(); scope.cancel() }

    private fun peerOf(t: LanTransport) = PeerRef(TransportId.LAN, "127.0.0.1:${t.listeningPort}")

    private fun connected(): Pair<TransportEvent.LinkUp, TransportEvent.LinkUp> = runBlocking {
        a.start(advert(hint, 1), setOf(hint), DutyMode.FULL)
        b.start(advert(hint, 2), setOf(hint), DutyMode.FULL)
        assertThat(a.listeningPort).isGreaterThan(0)
        b.connect(peerOf(a))
        pb.next<TransportEvent.LinkUp>() to pa.next<TransportEvent.LinkUp>()
    }

    @Test fun linkComesUpOnBothSidesWithCorrectDirection() {
        val (up, accepted) = connected()
        assertThat(up.incoming).isFalse()
        assertThat(accepted.incoming).isTrue()
        assertThat(a.status.value).isEqualTo(TransportStatus.Ready)
        assertThat(a.listeningPort).isNotEqualTo(0)
    }

    @Test fun framesFlowBothWaysInOrderIncludingLargeOnes() = runBlocking {
        val (up, accepted) = connected()
        val big = ByteArray(32_000) { (it % 251).toByte() }
        assertThat(b.send(up.link, byteArrayOf(1, 2, 3))).isTrue()
        assertThat(b.send(up.link, big)).isTrue()
        assertThat(a.send(accepted.link, byteArrayOf(9))).isTrue()
        assertThat(pa.next<TransportEvent.Frame>().bytes).isEqualTo(byteArrayOf(1, 2, 3))
        assertThat(pa.next<TransportEvent.Frame>().bytes).isEqualTo(big)
        assertThat(pb.next<TransportEvent.Frame>().bytes).isEqualTo(byteArrayOf(9))
        // many small frames keep their order
        repeat(200) { b.send(up.link, byteArrayOf((it % 256).toByte(), (it / 256).toByte())) }
        repeat(200) { i -> assertThat(pa.next<TransportEvent.Frame>().bytes).isEqualTo(byteArrayOf((i % 256).toByte(), (i / 256).toByte())) }
    }

    @Test fun oversizeFrameIsRefusedNotSent() = runBlocking {
        val (up, _) = connected()
        assertThat(b.send(up.link, ByteArray(LanFraming.DEFAULT_MAX_FRAME + 1))).isFalse()
    }

    @Test fun unknownGroupHintIsRejectedOnBothEnds() = runBlocking {
        a.start(advert(hint, 1), setOf(hint), DutyMode.FULL)
        val other = hintOf(50)
        b.start(advert(other, 2), setOf(other), DutyMode.FULL)
        b.connect(peerOf(a))
        // neither side may report a link; a LinkUp within a second would mean a stranger got through
        val got = kotlinx.coroutines.withTimeoutOrNull(1_200) { pa.next<TransportEvent.LinkUp>() }
        assertThat(got).isNull()
        assertThat(kotlinx.coroutines.withTimeoutOrNull(100) { pb.next<TransportEvent.LinkUp>() }).isNull()
    }

    @Test fun closeTearsDownTheOtherEnd() = runBlocking {
        val (up, accepted) = connected()
        b.close(up.link)
        assertThat(pa.next<TransportEvent.LinkDown>().link).isEqualTo(accepted.link)
        assertThat(b.send(up.link, byteArrayOf(1))).isFalse()
    }

    @Test fun closedLinkIsNotRedialled() = runBlocking {
        val (up, _) = connected()
        b.close(up.link)
        assertThat(kotlinx.coroutines.withTimeoutOrNull(2_500) { pb.next<TransportEvent.LinkUp>() }).isNull()
    }

    @Test fun droppedPeerIsRedialledAndTheLinkComesBack() = runBlocking {
        val (up, accepted) = connected()
        val port = a.listeningPort
        // the acceptor drops the connection (a crash or a network blip), not b's own close()
        a.close(accepted.link)
        assertThat(pb.next<TransportEvent.LinkDown>().link).isEqualTo(up.link)
        // b redials with backoff (2 s +- jitter) and a is still listening on the same socket
        val again = pb.next<TransportEvent.LinkUp>(timeoutMs = 8_000)
        assertThat(again.link).isNotEqualTo(up.link)
        assertThat(a.listeningPort).isEqualTo(port)
    }

    @Test fun silentHalfOpenPeerIsDetectedByReadTimeout() = runBlocking {
        a.start(advert(hint, 1), setOf(hint), DutyMode.FULL)
        // a raw socket that completes the hello and then goes silent forever: no keepalives
        val raw = Socket("127.0.0.1", a.listeningPort)
        raw.getOutputStream().let { LanFraming.write(it, LanHello(hint, byteArrayOf(0, 0, 0, 5)).encode()) }
        val up = pa.next<TransportEvent.LinkUp>()
        assertThat(up.incoming).isTrue()
        val down = withTimeout(5_000) { pa.next<TransportEvent.LinkDown>() }
        assertThat(down.reason).isEqualTo("timeout")
        raw.close()
    }

    @Test fun oversizedFrameFromPeerClosesTheLink() = runBlocking {
        a.start(advert(hint, 1), setOf(hint), DutyMode.FULL)
        val raw = Socket("127.0.0.1", a.listeningPort)
        val out = raw.getOutputStream()
        LanFraming.write(out, LanHello(hint, byteArrayOf(0, 0, 0, 5)).encode())
        pa.next<TransportEvent.LinkUp>()
        out.write(byteArrayOf(0x00, 0x10, 0x00, 0x00)) // announces 1 MiB
        out.flush()
        assertThat(pa.next<TransportEvent.LinkDown>().reason).startsWith("bad frame")
        raw.close()
    }

    @Test fun garbageInsteadOfHelloIsRejected() = runBlocking {
        a.start(advert(hint, 1), setOf(hint), DutyMode.FULL)
        Socket("127.0.0.1", a.listeningPort).use { raw ->
            LanFraming.write(raw.getOutputStream(), "GET / HTTP/1.1".toByteArray())
            assertThat(kotlinx.coroutines.withTimeoutOrNull(800) { pa.next<TransportEvent.LinkUp>() }).isNull()
            // the acceptor hangs up: reading yields EOF (or reset), never data
            val n = try { raw.getInputStream().let { LanFraming.Reader(it).read() } } catch (e: IOException) { null }
            assertThat(n?.let { LanHello.parse(it) }?.let { true } ?: false).isTrue() // it still sent its own hello first
        }
    }

    @Test fun manyPeersConnectToOneListener() = runBlocking {
        a.start(advert(hint, 1), setOf(hint), DutyMode.FULL)
        val others = List(4) { LanTransport(fastConfig, FakeDiscovery()) }
        try {
            others.forEachIndexed { i, t -> t.start(advert(hint, 10 + i), setOf(hint), DutyMode.FULL); t.connect(peerOf(a)) }
            repeat(4) { pa.next<TransportEvent.LinkUp>() }
        } finally { others.forEach { it.stop() } }
    }

    @Test fun debugPeersFileDialsListedPeersAndRedialsAfterTheyAppear() = runBlocking {
        val file = java.io.File.createTempFile("group-debug-peers", ".txt")
        val dialer = LanTransport(fastConfig.copy(debugPeersFile = file, debugPeersPollMs = 100), FakeDiscovery())
        val probe = EventProbe(dialer, scope)
        try {
            a.start(advert(hint, 1), setOf(hint), DutyMode.FULL)
            dialer.start(advert(hint, 2), setOf(hint), DutyMode.FULL)
            file.writeText("# comment\nnot a peer\n127.0.0.1:${a.listeningPort}\n")
            val up = probe.next<TransportEvent.LinkUp>()
            assertThat(up.incoming).isFalse()
            pa.next<TransportEvent.LinkUp>()
            Unit
        } finally { dialer.stop(); file.delete() }
    }

    @Test fun stopClosesLinksAndReportsStopped() = runBlocking {
        val (_, accepted) = connected()
        a.stop()
        assertThat(a.status.value).isEqualTo(TransportStatus.Stopped)
        assertThat(a.send(accepted.link, byteArrayOf(1))).isFalse()
        assertThat(pb.next<TransportEvent.LinkDown>()).isNotNull()
    }

    @Test fun fixedDebugPortIsUsedAndConflictsAreReportedNotThrown() = runBlocking {
        val probe = ServerSocket(0)
        val taken = probe.localPort
        val t = LanTransport(LanConfig(fixedPort = taken), FakeDiscovery())
        try {
            t.start(advert(hint, 3), setOf(hint), DutyMode.FULL)
            val s = t.status.value
            assertThat(s).isInstanceOf(TransportStatus.Unavailable::class.java)
        } finally { probe.close(); t.stop() }
    }

    @Test fun aPeerTricklingTheHelloOneByteAtATimeIsCutOffAndDoesNotBlockRealPeers() = runBlocking {
        a.start(advert(hint, 1), setOf(hint), DutyMode.FULL)
        b.start(advert(hint, 2), setOf(hint), DutyMode.FULL)
        // soTimeout (1 s here) only bounds one read; these feed a byte every 300 ms and used to hold their I/O thread for as long as they liked
        val slow = List(20) { Socket("127.0.0.1", a.listeningPort) }
        val hello = LanFraming.encode(LanHello(hint, byteArrayOf(0, 0, 0, 7)).encode())
        val closedAfterMs = slow.map<Socket, kotlinx.coroutines.Deferred<Long>> { sock ->
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).async {
                val t0 = System.nanoTime()
                try {
                    sock.soTimeout = 6_000
                    for (i in 0 until hello.size - 1) { sock.getOutputStream().write(hello[i].toInt()); sock.getOutputStream().flush(); Thread.sleep(300); if (sock.getInputStream().available() < 0) break }
                    sock.getInputStream().read()   // -1 once the server closed it
                } catch (_: IOException) {}
                (System.nanoTime() - t0) / 1_000_000
            }
        }
        // meanwhile a real peer gets through
        b.connect(peerOf(a))
        assertThat(pa.next<TransportEvent.LinkUp>(timeoutMs = 4_000).incoming).isTrue()
        for (d in closedAfterMs) assertThat(d.await()).isLessThan(2_500L)
        slow.forEach { runCatching { it.close() } }
    }
}
