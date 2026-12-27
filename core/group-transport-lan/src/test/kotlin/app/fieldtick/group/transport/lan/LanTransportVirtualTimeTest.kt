package app.fieldtick.group.transport.lan

import app.fieldtick.group.DutyMode
import app.fieldtick.group.PeerRef
import app.fieldtick.group.TransportEvent
import app.fieldtick.group.TransportId
import app.fieldtick.group.TransportStatus
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.random.Random

/** Redial/backoff, duty cycling and isolation detection under a fake clock (virtual time, no real sockets). */
@OptIn(ExperimentalCoroutinesApi::class)
class LanTransportVirtualTimeTest {
    private val hint = hintOf(1)
    private val created = mutableListOf<LanTransport>()

    /** runTest that always stops the transports: a failed assertion must not leave redial loops spinning in virtual time forever. */
    private fun runLan(body: suspend TestScope.() -> Unit) = runTest {
        try { body() } finally { created.forEach { it.stop() }; created.clear() }
    }

    private fun TestScope.transport(factory: FailingSocketFactory, discovery: FakeDiscovery = FakeDiscovery(), config: LanConfig = LanConfig()): LanTransport {
        discovery.clock = { currentTime }
        return LanTransport(
            config, discovery, FakeNetwork(factory), StandardTestDispatcher(testScheduler), nowMs = { currentTime }, random = Random(5),
            serverSocketFactory = deadServerSocket(),
        ).also { created += it }
    }

    @Test fun manualPeerIsRedialledWithGrowingBackoffUntilStopped() = runLan {
        val attempts = mutableListOf<Long>()
        val t = transport(FailingSocketFactory(timeout = false, attemptsAtMs = attempts, now = { currentTime }))
        t.start(advert(hint, 1), setOf(hint), DutyMode.FULL); runCurrent()
        t.connect(PeerRef(TransportId.LAN, "10.0.2.2:7001"))
        advanceTimeBy(10 * 60_000L)
        runCurrent()
        // 10 minutes of failures: many attempts, gaps grow then plateau at the 60 s cap (never below 1 s)
        assertThat(attempts.size).isAtLeast(8)
        val gaps = attempts.zipWithNext { x, y -> y - x }
        assertThat(gaps.first()).isIn(1_000L..2_600L)
        assertThat(gaps.max()).isAtMost(60_000L)
        assertThat(gaps.min()).isAtLeast(1_000L)
        assertThat(gaps.takeLast(3).all { it >= 40_000L }).isTrue()
        val before = attempts.size
        t.stop()
        advanceTimeBy(5 * 60_000L); runCurrent()
        assertThat(attempts.size).isEqualTo(before) // stop() ends the redial loop
    }

    @Test fun connectIsIdempotentPerPeer() = runLan {
        val attempts = mutableListOf<Long>()
        val t = transport(FailingSocketFactory(timeout = false, attemptsAtMs = attempts, now = { currentTime }))
        t.start(advert(hint, 1), setOf(hint), DutyMode.FULL); runCurrent()
        repeat(5) { t.connect(PeerRef(TransportId.LAN, "10.0.2.2:7001")) }
        runCurrent()
        assertThat(attempts).hasSize(1)
        t.stop()
    }

    @Test fun unparseablePeerIdIsIgnored() = runLan {
        val attempts = mutableListOf<Long>()
        val t = transport(FailingSocketFactory(timeout = false, attemptsAtMs = attempts))
        t.start(advert(hint, 1), setOf(hint), DutyMode.FULL); runCurrent()
        t.connect(PeerRef(TransportId.LAN, "garbage"))
        runCurrent()
        assertThat(attempts).isEmpty()
        t.stop()
    }

    @Test fun discoveredPeerRedialStopsAfterTheWindow() = runLan {
        val attempts = mutableListOf<Long>()
        val discovery = FakeDiscovery()
        val t = transport(FailingSocketFactory(timeout = false, attemptsAtMs = attempts, now = { currentTime }), discovery, LanConfig(redialWindowMs = 5 * 60_000))
        t.start(advert(hint, 1), setOf(hint), DutyMode.FULL); runCurrent()
        discovery.hear(LanPeerAd("192.168.1.20", 5555, hint, byteArrayOf(0, 0, 0, 2))); runCurrent()
        t.connect(PeerRef(TransportId.LAN, "192.168.1.20:5555"))
        advanceTimeBy(30 * 60_000L); runCurrent()
        assertThat(attempts.last()).isAtMost(5 * 60_000L + 60_000L)
        t.stop()
    }

    @Test fun discoveryAnnouncesOnlyAcceptedHintsAndNeverOurselves() = runLan {
        val discovery = FakeDiscovery()
        val t = transport(FailingSocketFactory(timeout = false), discovery)
        val probe = EventProbe(t, backgroundScope)
        t.start(advert(hint, 1), setOf(hint), DutyMode.FULL); runCurrent()
        discovery.hear(LanPeerAd("192.168.1.20", 5555, hintOf(77), byteArrayOf(0, 0, 0, 2))) // other group: invisible
        discovery.hear(LanPeerAd("192.168.1.9", 4242, hint, byteArrayOf(0, 0, 0, 1))) // our own advert
        discovery.hear(LanPeerAd("192.168.1.21", 5556, hint, byteArrayOf(0, 0, 0, 3)))
        runCurrent()
        val found = probe.channel.tryReceive().getOrNull() as TransportEvent.PeerFound
        assertThat(found.peer.id).isEqualTo("192.168.1.21:5556")
        assertThat(found.memberHint).isEqualTo(byteArrayOf(0, 0, 0, 3))
        assertThat(probe.channel.tryReceive().getOrNull()).isNull()
        // the same peer heard again soon is not announced again; after 20 s it is (so the core can retry)
        discovery.hear(LanPeerAd("192.168.1.21", 5556, hint, byteArrayOf(0, 0, 0, 3))); runCurrent()
        assertThat(probe.channel.tryReceive().getOrNull()).isNull()
        advanceTimeBy(21_000); discovery.hear(LanPeerAd("192.168.1.21", 5556, hint, byteArrayOf(0, 0, 0, 3))); runCurrent()
        assertThat(probe.channel.tryReceive().getOrNull()).isInstanceOf(TransportEvent.PeerFound::class.java)
        t.stop()
    }

    @Test fun silentConnectTimeoutsToSeveralDiscoveredPeersSuggestClientIsolation() = runLan {
        val discovery = FakeDiscovery()
        val t = transport(FailingSocketFactory(timeout = true), discovery)
        t.start(advert(hint, 1), setOf(hint), DutyMode.FULL); runCurrent()
        assertThat(t.status.value).isEqualTo(TransportStatus.Ready)
        for (i in 1..3) {
            discovery.hear(LanPeerAd("192.168.1.2$i", 5555, hint, byteArrayOf(0, 0, 0, (10 + i).toByte()))); runCurrent()
            t.connect(PeerRef(TransportId.LAN, "192.168.1.2$i:5555")); runCurrent()
        }
        val s = t.status.value as TransportStatus.Unavailable
        assertThat(s.reason).isEqualTo(TransportStatus.Unavailable.Reason.CLIENT_ISOLATION_SUSPECTED)
        t.stop()
    }

    @Test fun refusedConnectionsAreNotMistakenForIsolation() = runLan {
        val discovery = FakeDiscovery()
        val t = transport(FailingSocketFactory(timeout = false), discovery)
        t.start(advert(hint, 1), setOf(hint), DutyMode.FULL); runCurrent()
        for (i in 1..5) {
            discovery.hear(LanPeerAd("192.168.1.2$i", 5555, hint, byteArrayOf(0, 0, 0, (10 + i).toByte()))); runCurrent()
            t.connect(PeerRef(TransportId.LAN, "192.168.1.2$i:5555")); runCurrent()
        }
        assertThat(t.status.value).isEqualTo(TransportStatus.Ready)
        t.stop()
    }

    @Test fun noPrivateAddressMeansNoNetworkStatus() = runLan {
        val t = LanTransport(LanConfig(), FakeDiscovery(), FakeNetwork(FailingSocketFactory(false), local = false), StandardTestDispatcher(testScheduler), serverSocketFactory = deadServerSocket()).also { created += it }
        t.start(advert(hint, 1), setOf(hint), DutyMode.FULL); runCurrent()
        assertThat((t.status.value as TransportStatus.Unavailable).reason).isEqualTo(TransportStatus.Unavailable.Reason.NO_NETWORK)
        t.stop()
    }

    @Test fun dutyModesDriveAdvertisingAndDiscoveryOnTheDesignSchedule() = runLan {
        val discovery = FakeDiscovery()
        val t = transport(FailingSocketFactory(timeout = false), discovery)
        t.start(advert(hint, 1), setOf(hint), DutyMode.DISCOVER_DUTY)
        runCurrent()
        assertThat(discovery.advertised).isNotNull()
        assertThat(discovery.advertised!!.port).isEqualTo(4242)
        advanceTimeBy(61_000); runCurrent()
        val disc = discovery.log.filter { it.first.startsWith("disc") }
        // 8 s on / 22 s off: starts at 0, 30, 60; stops at 8, 38
        assertThat(disc.filter { it.first == "disc+" }.map { it.second }.take(3)).containsExactly(0L, 30_000L, 60_000L).inOrder()
        assertThat(disc.filter { it.first == "disc-" }.map { it.second }.take(2)).containsExactly(8_000L, 38_000L).inOrder()

        discovery.log.clear()
        t.setDutyMode(DutyMode.DISCOVER_BURST); runCurrent()
        val t0 = currentTime
        advanceTimeBy(31_000); runCurrent()
        // 8 s on / 7 s off
        assertThat(discovery.log.filter { it.first == "disc+" }.map { it.second - t0 }.take(3)).containsExactly(0L, 15_000L, 30_000L).inOrder()

        // alone: 8 s on / 52 s off (it must keep looking: two LAN-only phones apart for 10 minutes are both ALONE)
        discovery.log.clear()
        t.setDutyMode(DutyMode.ALONE); runCurrent()
        val t1 = currentTime
        advanceTimeBy(121_000); runCurrent()
        assertThat(discovery.log.filter { it.first == "disc+" }.map { it.second - t1 }.take(3)).containsExactly(0L, 60_000L, 120_000L).inOrder()

        discovery.log.clear()
        t.setDutyMode(DutyMode.LOW_POWER_ADVERTISE); runCurrent()
        advanceTimeBy(60_000); runCurrent()
        assertThat(discovery.log.none { it.first == "disc+" && it.second > t1 + 122_000 }).isTrue()

        t.setDutyMode(DutyMode.IDLE); runCurrent()
        assertThat(discovery.advertised).isNull()
        t.stop()
    }
}
