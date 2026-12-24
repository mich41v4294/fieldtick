package app.fieldtick.detector.radiacode

import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DiscoveredEndpoint
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.LoopbackGattTransport
import app.fieldtick.detector.MatchConfidence
import app.fieldtick.detector.UsbId
import app.fieldtick.detector.UsbInterfaceInfo
import app.fieldtick.detector.testkit.DetectorConformanceSuite
import app.fieldtick.detector.testkit.LoopbackStreamTransport
import app.fieldtick.detector.testkit.SimulatedDetector
import app.fieldtick.detector.testkit.SimulatedStreamPeer
import app.fieldtick.detector.testkit.StreamPeerLink
import app.fieldtick.protocol.RadiacodeGatt
import app.fieldtick.protocol.sim.Scenarios
import app.fieldtick.protocol.sim.SimulatedRadiacode
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.random.Random

/** A SimulatedRadiacode behind a loopback GATT link with the real RadiaCode profile. */
class RadiacodeSimulatedDetector(clock: DetectorClock, cps: Double = 60.0) : SimulatedDetector {
    val sim = SimulatedRadiacode(Scenarios.constant(cps), { clock.elapsedMs() + 1_000_000 }, Random(11))
    override val transport = LoopbackGattTransport(RadiacodeGattProfile, SimulatedRadiacodePeripheral(sim))
    override val advertisement = Advertisement("CC:11:22:33:44:55", "RC-110-000001", listOf(RadiacodeGatt.SERVICE), rssi = -60)
    override val trueCps: Double = cps
    override fun dropLink() = transport.drop()
    override fun injectGarbage(bytes: ByteArray) = transport.inject(bytes)
    override fun truncateNextFrame(): Boolean { sim.holdTailAfter = 1; return true }
}

/** Adapts [SimulatedRadiacode] to a [LoopbackStreamTransport] mimicking USB vendor bulk (0483:F123). */
class SimulatedRadiacodeBulkPeer(val sim: SimulatedRadiacode) : SimulatedStreamPeer {
    override fun attach(link: StreamPeerLink) {
        sim.setNotificationHandler { link.send(it) }
        sim.onPowerOff = { link.disconnect("detector switched off") }
    }

    override suspend fun onWrite(data: ByteArray) = sim.write(data)
}

/** A SimulatedRadiacode behind a loopback USB vendor bulk stream transport. */
class RadiacodeUsbSimulatedDetector(clock: DetectorClock, cps: Double = 60.0) : SimulatedDetector {
    val sim = SimulatedRadiacode(Scenarios.constant(cps), { clock.elapsedMs() + 1_000_000 }, Random(17))
    override val transport = LoopbackStreamTransport(RadiacodeUsbBulkProfile, SimulatedRadiacodeBulkPeer(sim))
    override val advertisement: Advertisement? = null
    override val endpoint = DiscoveredEndpoint.Usb(
        deviceId = "usb-rc110",
        vendorId = 0x0483,
        productId = 0xF123,
        interfaceClasses = setOf(UsbId.CLASS_VENDOR),
        interfaces = listOf(UsbInterfaceInfo(id = 0, interfaceClass = UsbId.CLASS_VENDOR)),
        manufacturer = "RadiaCode",
        product = "RC-110",
    )
    override val trueCps: Double = cps
    override fun dropLink() = transport.detach("USB cable unplugged")
    override fun injectGarbage(bytes: ByteArray) = transport.injectGarbage(bytes)
    override fun truncateNextFrame(): Boolean { sim.holdTailAfter = 1; return true }
}

class RadiacodeConformanceTest : DetectorConformanceSuite() {
    override val driver: DetectorDriver = RadiacodeDriver()
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope) = RadiacodeSimulatedDetector(clock)
}

class RadiacodeUsbConformanceTest : DetectorConformanceSuite() {
    override val driver: DetectorDriver = RadiacodeDriver()
    override val linkProfile: LinkProfile = RadiacodeUsbBulkProfile
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope) = RadiacodeUsbSimulatedDetector(clock)
}

@OptIn(ExperimentalCoroutinesApi::class)
class RadiacodeUsbMatcherAndFaultTest {
    private val driver = RadiacodeDriver()

    @Test
    fun usbMatcherMatchesOnlyVendorBulkF123() {
        val rcBulk = DiscoveredEndpoint.Usb(
            deviceId = "rc",
            vendorId = 0x0483,
            productId = 0xF123,
            interfaceClasses = setOf(UsbId.CLASS_VENDOR),
            interfaces = listOf(UsbInterfaceInfo(0, UsbId.CLASS_VENDOR)),
        )
        assertThat(driver.usbMatcher.match(rcBulk)).isEqualTo(MatchConfidence.SERVICE_UUID)

        // Same VID:PID but CDC interface class must NOT match.
        val rcWrongClass = rcBulk.copy(
            interfaceClasses = setOf(UsbId.CLASS_CDC_COMM, UsbId.CLASS_CDC_DATA),
            interfaces = listOf(UsbInterfaceInfo(0, UsbId.CLASS_CDC_COMM)),
        )
        assertThat(driver.usbMatcher.match(rcWrongClass)).isEqualTo(MatchConfidence.NONE)

        // STM32 CDC (Rad Pro) shares VID 0x0483 — must NOT match.
        val stm32Cdc = DiscoveredEndpoint.Usb(
            deviceId = "stm32-cdc",
            vendorId = 0x0483,
            productId = 0x5740,
            interfaceClasses = setOf(UsbId.CLASS_CDC_COMM, UsbId.CLASS_CDC_DATA),
        )
        assertThat(driver.usbMatcher.match(stm32Cdc)).isEqualTo(MatchConfidence.NONE)

        // STM32 DFU bootloader (0483:DF11) must NEVER match.
        val stm32Dfu = DiscoveredEndpoint.Usb(
            deviceId = "stm32-dfu",
            vendorId = 0x0483,
            productId = 0xDF11,
            interfaceClasses = setOf(UsbId.CLASS_VENDOR),
        )
        assertThat(driver.usbMatcher.match(stm32Dfu)).isEqualTo(MatchConfidence.NONE)

        // Generic CH340 must NEVER match.
        val ch340 = DiscoveredEndpoint.Usb(
            deviceId = "ch340",
            vendorId = 0x1A86,
            productId = 0x7523,
            interfaceClasses = setOf(UsbId.CLASS_VENDOR),
        )
        assertThat(driver.usbMatcher.match(ch340)).isEqualTo(MatchConfidence.NONE)
    }

    @Test
    fun usbBlockedWhileLockedEndsStreamWithLinkLost() = runTest {
        val clock = object : DetectorClock {
            override fun elapsedMs() = testScheduler.currentTime
            override fun wallMs() = DetectorConformanceSuite.WALL_BASE + testScheduler.currentTime
        }
        val dev = RadiacodeUsbSimulatedDetector(clock)
        val conn = driver.create(dev.transport, app.fieldtick.detector.DriverEnvironment(clock))
        conn.handshake()
        var failure: Throwable? = null
        val job = backgroundScope.launch {
            try {
                conn.events().collect {}
            } catch (e: Throwable) {
                failure = e
            }
        }
        advanceTimeBy(1_500)
        runCurrent()
        dev.transport.blockedWhileLocked("Unlock phone to reconnect USB")
        advanceTimeBy(1_500)
        runCurrent()
        job.cancel()
        assertThat(failure).isInstanceOf(DetectorLinkLostException::class.java)
    }
}

class SimulatorConformanceTest : DetectorConformanceSuite() {
    private val sim = SimulatorDriver()
    override val driver: DetectorDriver = sim
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope): SimulatedDetector {
        val s = SimulatedRadiacode(Scenarios.constant(25.0), { clock.elapsedMs() + 1_000_000 }, Random(5))
        val t = sim.newTransport(s)
        return object : SimulatedDetector {
            override val transport = t
            override val advertisement: Advertisement? = null
            override val trueCps = 25.0
            override fun dropLink() = t.drop()
            override fun injectGarbage(bytes: ByteArray) = t.inject(bytes)
            override fun truncateNextFrame(): Boolean { s.holdTailAfter = 2; return true }
        }
    }
}
