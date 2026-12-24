package app.fieldtick.detector.linegeiger

import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.LoopbackGattTransport
import app.fieldtick.detector.PeripheralLink
import app.fieldtick.detector.SimulatedPeripheral
import app.fieldtick.detector.testkit.DetectorConformanceSuite
import app.fieldtick.detector.testkit.LoopbackStreamTransport
import app.fieldtick.detector.testkit.SimulatedDetector
import app.fieldtick.detector.testkit.SimulatedStreamPeer
import app.fieldtick.detector.testkit.StreamPeerLink
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.util.UUID

class FakeLineGeigerStreamPeer(
    scope: CoroutineScope,
    private val lineProvider: () -> String,
    private val intervalMs: Long = 1_000L,
    private val autoStream: Boolean = true,
) : SimulatedStreamPeer {
    private var link: StreamPeerLink? = null
    @Volatile var truncateNext: Boolean = false
    val receivedCommands = mutableListOf<String>()
    private var job = if (autoStream) {
        scope.launch {
            while (isActive) {
                delay(intervalMs)
                sendOne()
            }
        }
    } else null

    override fun attach(link: StreamPeerLink) {
        this.link = link
    }

    override suspend fun onWrite(data: ByteArray) {
        val text = String(data, Charsets.UTF_8)
        receivedCommands += text
        if (!autoStream) {
            sendOne()
        }
    }

    fun sendOne() {
        val full = lineProvider() + "\r\n"
        if (truncateNext) {
            truncateNext = false
            link?.send(full.take(full.length / 2).toByteArray(Charsets.UTF_8))
        } else {
            link?.send(full.toByteArray(Charsets.UTF_8))
        }
    }

    fun stop() {
        job?.cancel()
    }
}

class LineGeigerSimulatedDetector(
    scope: CoroutineScope,
    config: LineGeigerConfig = LineGeigerConfig(preset = LineGeigerPreset.MIGHTY_OHM),
    private val lineProvider: () -> String = { "CPS, 5, CPM, 300, uSv/hr, 1.71, FAST" },
) : SimulatedDetector {
    private val peer = FakeLineGeigerStreamPeer(scope, lineProvider, config.nominalIntervalMs)
    override val transport = LoopbackStreamTransport(
        link = LinkProfile.BtSpp("Bluetooth SPP"),
        peer = peer,
        peerAddress = "00:11:22:33:44:55",
        peerName = "HC-05 Geiger",
    )
    override val advertisement: Advertisement? = null
    override val trueCps: Double = 5.0
    override fun dropLink() {
        peer.stop()
        transport.drop("simulated SPP disconnect")
    }
    override fun injectGarbage(bytes: ByteArray) = transport.injectGarbage(bytes)
    override fun truncateNextFrame(): Boolean {
        peer.truncateNext = true
        return true
    }
}

class LineGeigerConformanceTest : DetectorConformanceSuite() {
    override val driver: DetectorDriver = LineGeigerDriver(
        config = LineGeigerConfig(preset = LineGeigerPreset.MIGHTY_OHM),
    )
    override val discoveredByBleScan: Boolean = false
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope): SimulatedDetector =
        LineGeigerSimulatedDetector(scope)
}

class LineGeigerTransportIntegrationTest {

    @Test
    fun worksOverBleNusAndHm10AndSendsInitAndPollCommands() = runTest {
        val cfg = LineGeigerConfig(
            preset = LineGeigerPreset.POCKET_GEIGER,
            initCommand = "INIT\\r\\n",
            pollCommand = "S\\n",
            pollIntervalMs = 1_000L,
        )
        val driver = LineGeigerDriver(cfg, configId = "pg-1", configDisplayName = "Pocket Geiger")
        val bleProfiles = driver.links.filterIsInstance<LinkProfile.BleGatt>()
        assertThat(bleProfiles).hasSize(2)

        for (bleProfile in bleProfiles) {
            val gatt = bleProfile.gatt
            val written = mutableListOf<String>()
            val peripheral = object : SimulatedPeripheral {
                private lateinit var link: PeripheralLink
                override fun attach(link: PeripheralLink) { this.link = link }
                override suspend fun onWrite(characteristic: UUID, chunk: ByteArray) {
                    val s = String(chunk, Charsets.UTF_8)
                    written += s
                    if (s == "S\n") {
                        link.notify(gatt.inboundCharacteristics.first().uuid, ">4,0\r\n".toByteArray(Charsets.UTF_8))
                    }
                }
            }
            val transport = LoopbackGattTransport(gatt, peripheral, peerAddress = "AA:BB:CC:DD:EE:01")
            val clock = object : DetectorClock {
                override fun elapsedMs() = testScheduler.currentTime
                override fun wallMs() = 1_798_027_200_000L + testScheduler.currentTime
            }
            val conn = driver.create(transport, DriverEnvironment(clock))
            val hs = conn.handshake()
            assertThat(hs.identity.model).isEqualTo("Pocket Geiger")
            assertThat(Capability.INTERVAL_COUNTS in hs.capabilities).isTrue()
            assertThat(Capability.DOSE_RATE in hs.capabilities).isFalse()

            val events = mutableListOf<DetectorEvent>()
            val job = backgroundScope.launch { conn.events().collect { events += it } }
            advanceTimeBy(3_500L)
            runCurrent()
            job.cancel()
            conn.close()

            assertThat(written.first()).isEqualTo("INIT\r\n")
            assertThat(written.count { it == "S\n" }).isAtLeast(3)
            val readings = events.filterIsInstance<DetectorEvent.Reading>()
            assertThat(readings).hasSize(4) // t=0, 1000, 2000, 3000 ms
            assertThat(readings.first().cps).isWithin(1e-6).of(4.0)
            assertThat(readings.first().counts).isEqualTo(4L)
        }
    }

    @Test
    fun byteAtATimeStreamReassemblyWorks() = runTest {
        val cfg = LineGeigerConfig(preset = LineGeigerPreset.CURIE_BT)
        val driver = LineGeigerDriver(cfg)
        val peer = FakeLineGeigerStreamPeer(
            scope = backgroundScope,
            lineProvider = { "CPS=3.2 VBAT=4010mV RATE=0.182 DEVICE=ESP32" },
            intervalMs = 1_000L,
        )
        val transport = LoopbackStreamTransport(
            link = LinkProfile.UsbSerial("USB Serial", emptyList(), 115_200),
            peer = peer,
            peerAddress = "usb-0",
        ).apply { byteAtATime = true }

        val clock = object : DetectorClock {
            override fun elapsedMs() = testScheduler.currentTime
            override fun wallMs() = 1_798_027_200_000L + testScheduler.currentTime
        }
        val conn = driver.create(transport, DriverEnvironment(clock))
        conn.handshake()
        val events = mutableListOf<DetectorEvent>()
        val job = backgroundScope.launch { conn.events().collect { events += it } }
        advanceTimeBy(3_500L)
        runCurrent()
        job.cancel()
        conn.close()

        val readings = events.filterIsInstance<DetectorEvent.Reading>()
        assertThat(readings).hasSize(3)
        assertThat(readings.first().cps).isWithin(1e-6).of(3.2)
        assertThat(readings.first().doseRateMicroSvH).isWithin(1e-6).of(0.182)
    }
}
