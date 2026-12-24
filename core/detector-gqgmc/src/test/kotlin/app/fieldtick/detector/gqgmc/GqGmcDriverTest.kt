package app.fieldtick.detector.gqgmc

import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.Channel
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.DiscoveredEndpoint
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.InboundPacket
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.Parity
import app.fieldtick.detector.SerialPortConfigurable
import app.fieldtick.detector.TransportEvent
import app.fieldtick.detector.UsbId
import app.fieldtick.detector.testkit.DetectorConformanceSuite
import app.fieldtick.detector.testkit.LoopbackStreamTransport
import app.fieldtick.detector.testkit.SimulatedDetector
import app.fieldtick.detector.testkit.SimulatedStreamPeer
import app.fieldtick.detector.testkit.StreamPeerLink
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Decorator adding [SerialPortConfigurable] onto [LoopbackStreamTransport] to test baud probing. */
class ConfigurableLoopbackTransport(
    val inner: LoopbackStreamTransport,
    private val fake: FakeGqGmc,
) : DetectorTransport, SerialPortConfigurable {
    override val link: LinkProfile get() = inner.link
    override val maxWrite: Int get() = inner.maxWrite
    override val mtu: Int get() = inner.mtu
    override val peerAddress: String? get() = inner.peerAddress
    override val peerName: String? get() = inner.peerName
    override fun setInboundHandler(handler: (InboundPacket) -> Unit) = inner.setInboundHandler(handler)
    override fun setLinkListener(listener: (TransportEvent) -> Unit) = inner.setLinkListener(listener)
    override suspend fun write(data: ByteArray, channel: Channel) = inner.write(data, channel)
    override suspend fun read(channel: Channel): ByteArray = inner.read(channel)
    override suspend fun readRssi(): Int? = inner.readRssi()

    val configuredBauds = mutableListOf<Int>()

    override suspend fun configureSerial(baud: Int, dataBits: Int, parity: Parity, stopBits: Int) {
        configuredBauds += baud
        fake.hostBaud = baud
    }
}

class GqGmcSimulatedDetector(
    scope: CoroutineScope,
    versionString: String = "GMC-600+Re 1.14",
    deviceBaud: Int = 115_200,
    variant: GqGmcProtocol.Variant = GqGmcProtocol.Variant.RFC1801,
    cps: Long = 28L,
) : SimulatedDetector {
    val fake = FakeGqGmc(scope, versionString = versionString, deviceBaud = deviceBaud, variant = variant, trueCps = cps)
    val loopback = LoopbackStreamTransport(GqGmcDriver.USB_SERIAL_PROFILE, fake)
    override val transport = ConfigurableLoopbackTransport(loopback, fake)
    override val advertisement: Advertisement? = null
    override val trueCps: Double = cps.toDouble()
    override fun dropLink() = loopback.detach("USB unplugged")
    override fun injectGarbage(bytes: ByteArray) = loopback.injectGarbage(bytes)
    override fun truncateNextFrame(): Boolean = false
}

class GqGmcConformanceTest : DetectorConformanceSuite() {
    override val driver: DetectorDriver = GqGmcDriver()
    // CH340 1A86:7523 is ambiguous and never auto-claimed; dedicated tests verify DriverRegistry rejects it.
    override val discoveredByBleScan: Boolean = false
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope) = GqGmcSimulatedDetector(scope)
}

@OptIn(ExperimentalCoroutinesApi::class)
class GqGmcProtocolAndFaultTest {

    @Test
    fun goldenFramesFromRfc1201AndRfc1801() {
        val v600 = GqGmcProtocol.parseVersion("GMC-600+Re 1.14".toByteArray(Charsets.US_ASCII))
        assertThat(v600).isNotNull()
        assertThat(v600!!.model).isEqualTo("GMC-600+")
        assertThat(v600.variant).isEqualTo(GqGmcProtocol.Variant.RFC1801)
        assertThat(v600.cpsPerMicroSvH).isWithin(1e-3).of(334.0 / 60.0)

        val v320 = GqGmcProtocol.parseVersion("GMC-320Re 4.22".toByteArray(Charsets.US_ASCII))
        assertThat(v320).isNotNull()
        assertThat(v320!!.model).isEqualTo("GMC-320")
        assertThat(v320.variant).isEqualTo(GqGmcProtocol.Variant.RFC1201)

        // RFC1801 example: 00 00 00 1C = 28
        assertThat(GqGmcProtocol.decodeCount(byteArrayOf(0x00, 0x00, 0x00, 0x1C))).isEqualTo(28L)
        // RFC1201 2-byte with reserved top 2 bits set: 0xC0 0x1C -> 28
        assertThat(GqGmcProtocol.decodeCount(byteArrayOf(0xC0.toByte(), 0x1C))).isEqualTo(28L)

        // RFC1801 5-byte ASCII voltage: "3.97v"
        assertThat(GqGmcProtocol.parseVoltage("3.97v".toByteArray(Charsets.US_ASCII))).isWithin(1e-3).of(3.97)
        // RFC1201 1-byte voltage: 0x28 = 4.0 V
        assertThat(GqGmcProtocol.parseVoltage(byteArrayOf(0x28))).isWithin(1e-3).of(4.0)

        // 7-byte serial hex
        assertThat(
            GqGmcProtocol.formatSerial(byteArrayOf(0x01, 0x23, 0x45, 0x67, 0x89.toByte(), 0xAB.toByte(), 0xCD.toByte())),
        ).isEqualTo("0123456789ABCD")

        // Garbage version rejected
        assertThat(GqGmcProtocol.parseVersion("NOT_A_COUNTER".toByteArray(Charsets.US_ASCII))).isNull()
    }

    @Test
    fun registryNeverAutoClaimsCh340() {
        val registry = DriverRegistry(listOf(GqGmcDriver()))
        val ch340 = DiscoveredEndpoint.Usb("ch340", 0x1A86, 0x7523, setOf(UsbId.CLASS_VENDOR))
        assertThat(registry.match(ch340)).isNull()
    }

    @Test
    fun baudProbingFallsBackFrom115200To57600ForRfc1201() = runTest {
        val clock = object : DetectorClock {
            override fun elapsedMs() = testScheduler.currentTime
            override fun wallMs() = DetectorConformanceSuite.WALL_BASE + testScheduler.currentTime
        }
        val dev = GqGmcSimulatedDetector(
            scope = backgroundScope,
            versionString = "GMC-320Re 4.22",
            deviceBaud = 57_600,
            variant = GqGmcProtocol.Variant.RFC1201,
            cps = 12L,
        )
        val conn = GqGmcDriver().create(dev.transport, DriverEnvironment(clock))
        val hs = conn.handshake()

        assertThat(dev.transport.configuredBauds).containsExactly(115_200, 57_600).inOrder()
        assertThat(hs.identity.model).isEqualTo("GMC-320")
        assertThat(hs.identity.extra["gqgmc.baud"]).isEqualTo("57600")
        assertThat(hs.identity.extra["gqgmc.variant"]).isEqualTo("RFC1201")

        val events = mutableListOf<DetectorEvent>()
        val job = backgroundScope.launch { conn.events().collect { events += it } }
        advanceTimeBy(3_500)
        runCurrent()
        job.cancel()
        val readings = events.filterIsInstance<DetectorEvent.Reading>()
        assertThat(readings.size).isAtLeast(2)
        assertThat(readings.first().cps).isEqualTo(12.0)

        conn.close()
        assertThat(dev.fake.heartbeatStopped).isTrue()
    }

    @Test
    fun implausibleHeartbeatCountEmitsDiagnosticAndBlockedWhileLockedFailsFast() = runTest {
        val clock = object : DetectorClock {
            override fun elapsedMs() = testScheduler.currentTime
            override fun wallMs() = DetectorConformanceSuite.WALL_BASE + testScheduler.currentTime
        }
        val dev = GqGmcSimulatedDetector(backgroundScope, cps = 5L)
        val conn = GqGmcDriver().create(dev.transport, DriverEnvironment(clock))
        conn.handshake()

        val events = mutableListOf<DetectorEvent>()
        var failure: Throwable? = null
        val job = backgroundScope.launch {
            try { conn.events().collect { events += it } } catch (e: Throwable) { failure = e }
        }
        // Inject an implausible 4-byte heartbeat (> 1_000_000 cps)
        dev.loopback.injectGarbage(byteArrayOf(0x7F, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()))
        advanceTimeBy(2_500)
        runCurrent()
        assertThat(events.filterIsInstance<DetectorEvent.LinkDiagnostic>()).isNotEmpty()
        assertThat(events.filterIsInstance<DetectorEvent.Reading>()).isNotEmpty()

        dev.loopback.blockedWhileLocked("Unlock phone to reconnect USB")
        advanceTimeBy(1_500)
        runCurrent()
        job.cancel()
        assertThat(failure).isInstanceOf(DetectorLinkLostException::class.java)
    }

    @Test
    fun coalescedResponsesRemainBufferedForFollowingReadsAndHeartbeat() = runTest {
        val clock = object : DetectorClock {
            override fun elapsedMs() = testScheduler.currentTime
            override fun wallMs() = DetectorConformanceSuite.WALL_BASE + testScheduler.currentTime
        }
        val serial = byteArrayOf(0x01, 0x23, 0x45, 0x67, 0x89.toByte(), 0xAB.toByte(), 0xCD.toByte())
        val voltage = "3.97v".toByteArray(Charsets.US_ASCII)
        val cpm = GqGmcProtocol.encodeCount(1_680L, 4)
        val heartbeat = GqGmcProtocol.encodeCount(28L, 4)
        lateinit var peerLink: StreamPeerLink
        val peer = object : SimulatedStreamPeer {
            override fun attach(link: StreamPeerLink) { peerLink = link }
            override suspend fun onWrite(data: ByteArray) {
                when (data.toString(Charsets.US_ASCII)) {
                    "<GETVER>>" -> peerLink.send("GMC-600+Re 1.14".toByteArray(Charsets.US_ASCII))
                    "<GETSERIAL>>" -> peerLink.send(serial + voltage + cpm + heartbeat)
                    // Voltage, CPM and the first heartbeat were coalesced with the serial response.
                }
            }
        }
        val loopback = LoopbackStreamTransport(GqGmcDriver.USB_SERIAL_PROFILE, peer)
        val fake = FakeGqGmc(backgroundScope)
        val transport = ConfigurableLoopbackTransport(loopback, fake)
        val conn = GqGmcDriver().create(transport, DriverEnvironment(clock))
        val hs = conn.handshake()

        assertThat(hs.identity.serial).isEqualTo("0123456789ABCD")
        assertThat(hs.identity.extra["gqgmc.baud"]).isEqualTo("115200")
        val events = mutableListOf<DetectorEvent>()
        val job = backgroundScope.launch { conn.events().collect { events += it } }
        advanceTimeBy(100)
        runCurrent()
        assertThat(events.filterIsInstance<DetectorEvent.Reading>().map { it.cps }).contains(28.0)
        job.cancel()
        conn.close()
    }

    @Test
    fun heartbeatSlidingWindowResynchronizesAfterGarbage() = runTest {
        val clock = object : DetectorClock {
            override fun elapsedMs() = testScheduler.currentTime
            override fun wallMs() = DetectorConformanceSuite.WALL_BASE + testScheduler.currentTime
        }
        val dev = GqGmcSimulatedDetector(backgroundScope, cps = 5L)
        val conn = GqGmcDriver().create(dev.transport, DriverEnvironment(clock))
        conn.handshake()
        val events = mutableListOf<DetectorEvent>()
        val job = backgroundScope.launch { conn.events().collect { events += it } }
        dev.loopback.deliverBurst(byteArrayOf(0x7F) + GqGmcProtocol.encodeCount(9L, 4))
        advanceTimeBy(100)
        runCurrent()
        assertThat(events.filterIsInstance<DetectorEvent.Reading>().map { it.cps }).contains(9.0)
        job.cancel()
        conn.close()
    }
}
