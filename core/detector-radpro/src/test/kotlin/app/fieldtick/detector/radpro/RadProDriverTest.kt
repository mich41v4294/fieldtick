package app.fieldtick.detector.radpro

import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorProtocolException
import app.fieldtick.detector.DiscoveredEndpoint
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.MatchConfidence
import app.fieldtick.detector.UsbId
import app.fieldtick.detector.UsbInterfaceInfo
import app.fieldtick.detector.testkit.DetectorConformanceSuite
import app.fieldtick.detector.testkit.LoopbackStreamTransport
import app.fieldtick.detector.testkit.SimulatedDetector
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

class RadProSimulatedDetector(clock: DetectorClock, cps: Double = 2.5) : SimulatedDetector {
    val fake = FakeRadPro(clock, trueCps = cps)
    override val transport = LoopbackStreamTransport(RadProDriver.USB_SERIAL_PROFILE, fake)
    override val advertisement: Advertisement? = null
    override val endpoint = DiscoveredEndpoint.Usb(
        deviceId = "radpro-usb",
        vendorId = 0x0483,
        productId = 0x5740,
        interfaceClasses = setOf(UsbId.CLASS_CDC_COMM, UsbId.CLASS_CDC_DATA),
        interfaces = listOf(UsbInterfaceInfo(0, UsbId.CLASS_CDC_COMM)),
        product = "Rad Pro FS2011",
    )
    override val trueCps: Double = cps
    override fun dropLink() = transport.detach("USB unplugged")
    override fun injectGarbage(bytes: ByteArray) = transport.injectGarbage(bytes)
    override fun truncateNextFrame(): Boolean = false // request/response: truncation drops one reply, handled in fault test
}

class RadProConformanceTest : DetectorConformanceSuite() {
    override val driver: DetectorDriver = RadProDriver()
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope) = RadProSimulatedDetector(clock)
}

@OptIn(ExperimentalCoroutinesApi::class)
class RadProProtocolAndFaultTest {

    @Test
    fun goldenResponsesFromCommMd() {
        val id = RadProProtocol.parseDeviceIdResponse("OK FS2011 (STM32F051C8);Rad Pro 2.0;9748af1b")
        assertThat(id).isEqualTo(
            RadProProtocol.DeviceId(
                hardwareId = "FS2011 (STM32F051C8)",
                softwareId = "Rad Pro 2.0",
                deviceId = "9748af1b",
            ),
        )
        assertThat(RadProProtocol.parseResponse("OK 142.857")).isEqualTo(RadProProtocol.Response.Ok("142.857"))
        assertThat(RadProProtocol.parseResponse("OK 153.800")).isEqualTo(RadProProtocol.Response.Ok("153.800"))
        assertThat(RadProProtocol.parseResponse("OK 1500")).isEqualTo(RadProProtocol.Response.Ok("1500"))
        assertThat(RadProProtocol.parseResponse("OK 1.421")).isEqualTo(RadProProtocol.Response.Ok("1.421"))
        assertThat(RadProProtocol.parseResponse("ERROR")).isEqualTo(RadProProtocol.Response.Error)
        assertThat(RadProProtocol.parseResponse("GARBAGE")).isEqualTo(RadProProtocol.Response.Invalid("GARBAGE"))

        // Dose rate = tubeRate / tubeSensitivity
        val dose = RadProProtocol.doseRateMicroSvH(153.8, 153.8)
        assertThat(dose).isWithin(1e-6).of(1.0)
        // u32 pulse counter wrap-around
        assertThat(RadProProtocol.pulseDelta(4_294_967_294L, 5L)).isEqualTo(7L)
    }

    @Test
    fun datalogParsesMultipleSessionsAndInterruptedMarker() {
        val raw = "OK time,tubePulseCount;1700000000,10;1700000060,25;;1700001000,3;1700001060,9;ERROR"
        val res = RadProProtocol.parseDatalog(raw)
        assertThat(res.interrupted).isTrue()
        assertThat(res.columns).containsExactly("time", "tubePulseCount").inOrder()
        assertThat(res.sessions).hasSize(2)
        assertThat(res.sessions[0]).hasSize(2)
        assertThat(res.sessions[1]).hasSize(2)
        assertThat(res.sessions[1][1]).containsExactly("1700001060", "9").inOrder()
    }

    @Test
    fun usbMatcherRejectsGenericAndDfuDevices() {
        val registry = DriverRegistry(listOf(RadProDriver()))
        // Generic STM32 CDC without Rad Pro product name must not auto-claim.
        assertThat(
            registry.match(
                DiscoveredEndpoint.Usb("generic", 0x0483, 0x5740, setOf(UsbId.CLASS_CDC_COMM), product = "STM32 Virtual ComPort"),
            ),
        ).isNull()
        // STM32 DFU bootloader must never match.
        assertThat(
            registry.match(
                DiscoveredEndpoint.Usb("dfu", 0x0483, 0xDF11, setOf(UsbId.CLASS_VENDOR), product = "Rad Pro"),
            ),
        ).isNull()
        // CH340 must never auto-claim.
        assertThat(
            registry.match(
                DiscoveredEndpoint.Usb("ch340", 0x1A86, 0x7523, setOf(UsbId.CLASS_VENDOR), product = "Rad Pro"),
            ),
        ).isNull()
        // Genuine Rad Pro product string on STM32 CDC matches.
        val match = registry.match(
            DiscoveredEndpoint.Usb("rp", 0x0483, 0x5740, setOf(UsbId.CLASS_CDC_COMM), product = "Rad Pro"),
        )
        assertThat(match?.driver?.id).isEqualTo(RadProDriver.ID)
        assertThat(match?.confidence).isEqualTo(MatchConfidence.NAME_AND_SERVICE)
    }

    @Test
    fun byteAtATimePartialLinesAndTransientErrorsRecover() = runTest {
        val clock = object : DetectorClock {
            override fun elapsedMs() = testScheduler.currentTime
            override fun wallMs() = DetectorConformanceSuite.WALL_BASE + testScheduler.currentTime
        }
        val dev = RadProSimulatedDetector(clock, cps = 3.0)
        dev.transport.byteAtATime = true
        val conn = RadProDriver().create(dev.transport, DriverEnvironment(clock))
        val hs = conn.handshake()
        assertThat(hs.identity.model).isEqualTo("FS2011 (STM32F051C8)")
        assertThat(hs.identity.serial).isEqualTo("9748af1b")
        assertThat(hs.profile.cpsPerMicroSvH).isWithin(1e-4).of(153.8 / 60.0)

        val events = mutableListOf<DetectorEvent>()
        val job = backgroundScope.launch { conn.events().collect { events += it } }

        // Inject garbage and a single ERROR on tubeRate before recovering.
        dev.transport.injectGarbage("noise-without-newline".toByteArray())
        dev.fake.failNextCommand = RadProProtocol.CMD_TUBE_RATE
        advanceTimeBy(12_000)
        runCurrent()
        job.cancel()

        assertThat(events.filterIsInstance<DetectorEvent.LinkDiagnostic>()).isNotEmpty()
        val readings = events.filterIsInstance<DetectorEvent.Reading>()
        assertThat(readings.size).isAtLeast(2)
        assertThat(readings.last().cps).isWithin(1e-3).of(3.0)
    }

    @Test
    fun aLateReplyIsNotTakenForTheNextCommandsAnswer() = runTest {
        // Replies carry no command echo. A pulse count that arrives after its 2 s timeout (and after the next command
        // went out) was read as the tube rate: a count-rate spike of pulses/60 cps.
        val clock = object : DetectorClock {
            override fun elapsedMs() = testScheduler.currentTime
            override fun wallMs() = DetectorConformanceSuite.WALL_BASE + testScheduler.currentTime
        }
        val fake = FakeRadPro(clock, trueCps = 2.0, scope = backgroundScope)
        val transport = LoopbackStreamTransport(RadProDriver.USB_SERIAL_PROFILE, fake)
        val conn = RadProDriver().create(transport, DriverEnvironment(clock))
        conn.handshake()
        fake.setPulseBase(4_000_000)
        fake.replyDelayMs = 150
        fake.lateCommand = RadProProtocol.CMD_TUBE_PULSE_COUNT
        fake.lateByMs = RadProDriver.COMMAND_TIMEOUT_MS + 80
        val events = mutableListOf<DetectorEvent>()
        val job = backgroundScope.launch { conn.events().collect { events += it } }
        advanceTimeBy(10_000)
        runCurrent()
        job.cancel()
        val readings = events.filterIsInstance<DetectorEvent.Reading>()
        assertThat(readings.size).isAtLeast(2)
        readings.forEach { assertThat(it.cps).isWithin(1e-3).of(2.0) }
    }

    @Test
    fun handshakeFailsCleanlyOnErrorResponse() = runTest {
        val clock = object : DetectorClock {
            override fun elapsedMs() = testScheduler.currentTime
            override fun wallMs() = DetectorConformanceSuite.WALL_BASE + testScheduler.currentTime
        }
        val dev = RadProSimulatedDetector(clock)
        dev.fake.failNextCommand = RadProProtocol.CMD_DEVICE_ID
        val conn = RadProDriver().create(dev.transport, DriverEnvironment(clock))
        val err = runCatching { conn.handshake() }.exceptionOrNull()
        assertThat(err).isInstanceOf(DetectorProtocolException::class.java)
    }

    @Test
    fun blockedWhileLockedEndsStreamWithLinkLost() = runTest {
        val clock = object : DetectorClock {
            override fun elapsedMs() = testScheduler.currentTime
            override fun wallMs() = DetectorConformanceSuite.WALL_BASE + testScheduler.currentTime
        }
        val dev = RadProSimulatedDetector(clock)
        val conn = RadProDriver().create(dev.transport, DriverEnvironment(clock))
        conn.handshake()
        var failure: Throwable? = null
        val job = backgroundScope.launch {
            try { conn.events().collect {} } catch (e: Throwable) { failure = e }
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
