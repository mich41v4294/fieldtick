package app.fieldtick.group.transport.lan

import app.fieldtick.group.DutyMode
import app.fieldtick.group.PeerRef
import app.fieldtick.group.TransportEvent
import app.fieldtick.group.TransportId
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.io.IOException
import java.net.Socket
import javax.net.SocketFactory
import kotlin.random.Random

/**
 * e2e E2E-3 (group-orgs): after airplane mode the LAN link was never dialled again (no SYN for minutes, no thread in a dial or a read).
 * Each way a dial loop could end or wedge for good is reproduced here.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LanRelinkTest {
    private val hint = hintOf(3)

    /** Like Android's `Network.getSocketFactory()` after the network went away: creating the socket itself throws. */
    private class GoneNetworkFactory(val goneUntilMs: Long, val now: () -> Long, val attempts: MutableList<Long>) : SocketFactory() {
        private val inner = FailingSocketFactory(timeout = false, attemptsAtMs = attempts, now = now)
        override fun createSocket(): Socket = if (now() < goneUntilMs) throw IOException("Binding socket to network failed: ENONET") else inner.createSocket()
        override fun createSocket(host: String?, port: Int): Socket = createSocket()
        override fun createSocket(host: String?, port: Int, localHost: java.net.InetAddress?, localPort: Int): Socket = createSocket()
        override fun createSocket(host: java.net.InetAddress?, port: Int): Socket = createSocket()
        override fun createSocket(address: java.net.InetAddress?, port: Int, localAddress: java.net.InetAddress?, localPort: Int): Socket = createSocket()
    }

    private class ChangingNetwork(private val factory: SocketFactory) : LanNetwork {
        val events = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
        override fun socketFactory(): SocketFactory = factory
        override fun hasLocalNetwork() = true
        override val changes get() = events
    }

    private fun TestScope.lan(network: LanNetwork): LanTransport =
        LanTransport(LanConfig(), FakeDiscovery(), network, StandardTestDispatcher(testScheduler), nowMs = { currentTime }, random = Random(9),
            serverSocketFactory = deadServerSocket())

    @Test fun aDialWhoseSocketCannotEvenBeCreatedKeepsRetrying() = runTest {
        val attempts = mutableListOf<Long>()
        val t = lan(FakeNetwork(GoneNetworkFactory(goneUntilMs = 30_000, now = { currentTime }, attempts = attempts)))
        try {
            t.start(advert(hint, 1), setOf(hint), DutyMode.FULL); runCurrent()
            t.connect(PeerRef(TransportId.LAN, "10.0.2.2:7001"))
            advanceTimeBy(3 * 60_000L); runCurrent()
            // the network came back after 30 s: the loop is still there and dials
            assertThat(attempts).isNotEmpty()
            assertThat(attempts.first()).isAtLeast(30_000L)
        } finally { t.stop() }
    }

    @Test fun aNetworkChangeEndsTheBackOffAtOnce() = runTest {
        val attempts = mutableListOf<Long>()
        val net = ChangingNetwork(FailingSocketFactory(timeout = false, attemptsAtMs = attempts, now = { currentTime }))
        val t = lan(net)
        try {
            t.start(advert(hint, 1), setOf(hint), DutyMode.FULL); runCurrent()
            t.connect(PeerRef(TransportId.LAN, "10.0.2.2:7001"))
            advanceTimeBy(5 * 60_000L); runCurrent() // deep in the back-off: one try a minute
            val before = attempts.size
            net.events.emit(Unit); runCurrent()
            advanceTimeBy(500); runCurrent()
            assertThat(attempts.size).isGreaterThan(before)
            assertThat(attempts.last()).isAtLeast(5 * 60_000L)
            assertThat(attempts.last()).isAtMost(5 * 60_000L + 500)
        } finally { t.stop() }
    }

    @Test fun aConnectAfterAStopThatRacedADialStillDials() = runTest {
        // stop() and a connect() from another thread (the debug peers loop) used to race: the loop was launched on the scope stop() was
        // cancelling, never ran, and its map entry made every later connect() to that peer do nothing
        val attempts = mutableListOf<Long>()
        val t = lan(FakeNetwork(FailingSocketFactory(timeout = false, attemptsAtMs = attempts, now = { currentTime })))
        try {
            t.start(advert(hint, 1), setOf(hint), DutyMode.FULL); runCurrent()
            t.connect(PeerRef(TransportId.LAN, "10.0.2.2:7001")) // launched, not run yet
            t.injectStaleDialForTest("10.0.2.2:7001")
            runCurrent()
            t.stop(); runCurrent()
            t.start(advert(hint, 1), setOf(hint), DutyMode.FULL); runCurrent()
            t.injectStaleDialForTest("10.0.2.2:7001")
            val before = attempts.size
            t.connect(PeerRef(TransportId.LAN, "10.0.2.2:7001"))
            advanceTimeBy(1_000); runCurrent()
            assertThat(attempts.size).isGreaterThan(before)
        } finally { t.stop() }
    }

    @Test fun aConsumerThatStopsTakingEventsDoesNotWedgeTheDialLoop() = runBlocking<Unit> {
        val cfg = LanConfig(keepaliveMs = 200, readTimeoutMs = 1_500, helloTimeoutMs = 1_000, connectTimeoutMs = 1_000)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val a = LanTransport(cfg, FakeDiscovery())
        val b = LanTransport(cfg, FakeDiscovery())
        try {
            val pa = EventProbe(a, scope)
            // B's consumer takes the first frame and then never returns (a wedged engine)
            scope.launch { b.events.collect { if (it is TransportEvent.Frame) awaitCancellation() } }
            a.start(advert(hint, 1), setOf(hint), DutyMode.FULL)
            b.start(advert(hint, 2), setOf(hint), DutyMode.FULL)
            b.connect(PeerRef(TransportId.LAN, "127.0.0.1:${a.listeningPort}"))
            val up = pa.next<TransportEvent.LinkUp>()
            // far more frames than the event buffer holds
            repeat(2_000) { a.send(up.link, byteArrayOf(1, 2, 3)) }
            // B gives up on the wedged link and dials again: A sees the link drop and a new one come up
            withTimeout(20_000) { pa.next<TransportEvent.LinkDown>(20_000) }
            withTimeout(20_000) { pa.next<TransportEvent.LinkUp>(20_000) }
        } finally { a.stop(); b.stop(); scope.cancel() }
    }
}
