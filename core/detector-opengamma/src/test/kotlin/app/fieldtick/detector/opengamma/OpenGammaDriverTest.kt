package app.fieldtick.detector.opengamma

import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DiscoveredEndpoint
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.LinkDiagnosticKind
import app.fieldtick.detector.MatchConfidence
import app.fieldtick.detector.UsbId
import app.fieldtick.detector.UsbMatcher
import app.fieldtick.detector.testkit.DetectorConformanceSuite
import app.fieldtick.detector.testkit.LoopbackStreamTransport
import app.fieldtick.detector.testkit.SimulatedDetector
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

class OpenGammaSimulatedDetector(
    scope: CoroutineScope,
    cps: Double = 25.0,
    channels: Int = OpenGammaProtocol.DEFAULT_CHANNELS,
) : SimulatedDetector {
    val fake = FakeOpenGamma(scope, cps = cps, channels = channels)
    override val transport = LoopbackStreamTransport(
        link = OpenGammaDriver().links.first(),
        peer = fake,
        peerAddress = "usb:2e8a:000a:1",
        peerName = "Open Gamma Detector",
    )
    override val advertisement: Advertisement? = null
    override val endpoint: DiscoveredEndpoint = DiscoveredEndpoint.Usb(
        deviceId = "usb:2e8a:000a:1",
        vendorId = OpenGammaProtocol.USB_VID_RASPBERRY_PI,
        productId = OpenGammaProtocol.USB_PID_PICO_CDC,
        interfaceClasses = setOf(UsbId.CLASS_CDC_COMM, UsbId.CLASS_CDC_DATA),
        product = "Pico",
    )
    override val trueCps: Double = cps

    override fun dropLink() {
        transport.drop()
        fake.stop()
    }

    override fun injectGarbage(bytes: ByteArray) = transport.injectGarbage(bytes)

    override fun truncateNextFrame(): Boolean {
        fake.truncateNextSpectrum = true
        return true
    }
}

class OpenGammaConformanceTest : DetectorConformanceSuite() {
    override val driver: DetectorDriver = OpenGammaDriver()
    override val discoveredByBleScan: Boolean = false
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope) = OpenGammaSimulatedDetector(scope)
}

class OpenGammaProtocolTest {
    @Test
    fun golden4096ChannelHistogramFixtureAndChannelInference() {
        val counts = LongArray(4_096)
        counts[0] = 12
        counts[152] = 1
        counts[662] = 345
        counts[4_095] = 5
        val line = counts.joinToString(";") + ";"
        val parsed = OpenGammaProtocol.parseHistogramLine(line)!!
        assertThat(parsed).hasLength(4_096)
        assertThat(parsed[0]).isEqualTo(12L)
        assertThat(parsed[152]).isEqualTo(1L)
        assertThat(parsed[662]).isEqualTo(345L)
        assertThat(parsed[4_095]).isEqualTo(5L)

        // Infers 1024 and 2048 channel histograms cleanly too.
        val line1024 = LongArray(1_024) { if (it == 100) 7 else 0 }.joinToString(";")
        assertThat(OpenGammaProtocol.parseHistogramLine(line1024)).hasLength(1_024)
        val line2048 = LongArray(2_048) { if (it == 500) 9 else 0 }.joinToString(";") + ";"
        assertThat(OpenGammaProtocol.parseHistogramLine(line2048)).hasLength(2_048)
    }

    @Test
    fun goldenEventLineParsing() {
        val eventLine = "389;874;359;626;551;651;431;3123;466;214;662;1053;4095;0;"
        val bins = OpenGammaProtocol.parseEventLine(eventLine)!!
        assertThat(bins.toList()).containsExactly(389, 874, 359, 626, 551, 651, 431, 3123, 466, 214, 662, 1053, 4095, 0).inOrder()
        assertThat(OpenGammaProtocol.classifyLine(eventLine, OpenGammaProtocol.OutputMode.EVENTS))
            .isInstanceOf(OpenGammaProtocol.ParsedLine.Events::class.java)
    }

    @Test
    fun malformedLinesAreRejected() {
        assertThat(OpenGammaProtocol.parseHistogramLine("")).isNull()
        assertThat(OpenGammaProtocol.parseHistogramLine("12;abc;3;")).isNull()
        assertThat(OpenGammaProtocol.parseHistogramLine("1;2;3;")).isNull() // fewer than minChannels
        assertThat(OpenGammaProtocol.parseHistogramLine(LongArray(64) { if (it == 5) -1 else 0 }.joinToString(";"))).isNull()
        assertThat(OpenGammaProtocol.parseHistogramLine("1;2;;" + "0;".repeat(64))).isNull()

        assertThat(OpenGammaProtocol.parseEventLine("389;oops;12;")).isNull()
        assertThat(OpenGammaProtocol.parseEventLine("389;-1;12;")).isNull()
        assertThat(OpenGammaProtocol.parseEventLine("389;99999;12;")).isNull()
        assertThat(OpenGammaProtocol.parseEventLine("389;;12;")).isNull()
        assertThat(OpenGammaProtocol.classifyLine("12;abc;34;", OpenGammaProtocol.OutputMode.SPECTRUM))
            .isInstanceOf(OpenGammaProtocol.ParsedLine.Malformed::class.java)
        assertThat(OpenGammaProtocol.classifyLine("12;abc;34;", OpenGammaProtocol.OutputMode.EVENTS))
            .isInstanceOf(OpenGammaProtocol.ParsedLine.Malformed::class.java)
    }

    @Test
    fun commandsAreCaseSensitiveAndInfoSettingsParseFlexibly() {
        assertThat(OpenGammaProtocol.encodeCommand(OpenGammaProtocol.CMD_READ_SPECTRUM).decodeToString())
            .isEqualTo("read spectrum\n")
        assertThat(OpenGammaProtocol.encodeCommand(OpenGammaProtocol.CMD_READ_SETTINGS).decodeToString())
            .isEqualTo("read settings\n")
        assertThat(OpenGammaProtocol.encodeCommand(OpenGammaProtocol.CMD_READ_INFO).decodeToString())
            .isEqualTo("read info\n")
        assertThat(OpenGammaProtocol.encodeCommand(OpenGammaProtocol.CMD_SET_MODE_GEIGER).decodeToString())
            .isEqualTo("set mode geiger\n")
        assertThat(OpenGammaProtocol.encodeCommand(OpenGammaProtocol.CMD_SET_MODE_ENERGY).decodeToString())
            .isEqualTo("set mode energy\n")
        assertThat(OpenGammaProtocol.encodeCommand(OpenGammaProtocol.CMD_SET_OUT_EVENTS).decodeToString())
            .isEqualTo("set out events\n")
        assertThat(OpenGammaProtocol.encodeCommand(OpenGammaProtocol.CMD_SET_OUT_SPECTRUM).decodeToString())
            .isEqualTo("set out spectrum\n")
        assertThat(OpenGammaProtocol.encodeCommand(OpenGammaProtocol.CMD_SET_OUT_OFF).decodeToString())
            .isEqualTo("set out off\n")
        assertThat(OpenGammaProtocol.encodeCommand(OpenGammaProtocol.CMD_RESET_SPECTRUM).decodeToString())
            .isEqualTo("reset spectrum\n")

        val info = OpenGammaProtocol.parseInfo(
            listOf(
                "> Firmware: 4.2.1",
                "Hardware=Pico 2 Rev 4.2",
                "Serial: OGD-42",
                "Mode: energy",
                "Output: spectrum",
                "Channels: 4096",
                "Uptime: 123 s",
            )
        )
        assertThat(info.firmwareVersion).isEqualTo("4.2.1")
        assertThat(info.hardwareRevision).isEqualTo("Pico 2 Rev 4.2")
        assertThat(info.serial).isEqualTo("OGD-42")
        assertThat(info.mode).isEqualTo(OpenGammaProtocol.Mode.ENERGY)
        assertThat(info.outputMode).isEqualTo(OpenGammaProtocol.OutputMode.SPECTRUM)
        assertThat(info.channels).isEqualTo(4_096)
        assertThat(info.uptimeS).isEqualTo(123L)
    }

    @Test
    fun driverNeverAutoClaimsGenericUsbOrBle() {
        val driver = OpenGammaDriver()
        assertThat(driver.usbMatcher).isEqualTo(UsbMatcher.NONE)
        assertThat(driver.experimental).isTrue()
        assertThat(driver.matcher.match(Advertisement("AA:BB", "OpenGamma"))).isEqualTo(MatchConfidence.NONE)

        val reg = DriverRegistry(listOf(driver))
        val picoCdc = DiscoveredEndpoint.Usb("1", 0x2E8A, 0x000A, setOf(UsbId.CLASS_CDC_COMM))
        val arduinoPico = DiscoveredEndpoint.Usb("2", 0x2E8A, 0xF00A, setOf(UsbId.CLASS_CDC_COMM))
        val ch340 = DiscoveredEndpoint.Usb("3", 0x1A86, 0x7523, setOf(UsbId.CLASS_VENDOR))
        val ftdi = DiscoveredEndpoint.Usb("4", 0x0403, 0x6001, setOf(UsbId.CLASS_VENDOR))
        val dfu = DiscoveredEndpoint.Usb("5", 0x0483, 0xDF11, setOf(UsbId.CLASS_VENDOR))
        assertThat(reg.match(picoCdc)).isNull()
        assertThat(reg.match(arduinoPico)).isNull()
        assertThat(reg.match(ch340)).isNull()
        assertThat(reg.match(ftdi)).isNull()
        assertThat(reg.match(dfu)).isNull()
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class OpenGammaConnectionTest {
    private fun TestScope.clock() = object : DetectorClock {
        override fun elapsedMs() = testScheduler.currentTime
        override fun wallMs() = 1_798_027_200_000L + testScheduler.currentTime
    }

    @Test
    fun byteAtATimeDeliveryWorksAcrossHandshakeReadingsAndSpectrumReset() = runTest {
        val sim = OpenGammaSimulatedDetector(backgroundScope, cps = 30.0, channels = 4_096)
        sim.transport.byteAtATime = true
        val conn = OpenGammaDriver().create(sim.transport, DriverEnvironment(clock()))

        val hs = conn.handshake()
        assertThat(hs.identity.serial).isEqualTo("OGD-SIM-001")
        assertThat(hs.identity.applicationFirmware?.version).isEqualTo("4.2.0")
        assertThat(hs.capabilities.supported).containsAtLeast(Capability.SPECTRUM, Capability.SPECTRUM_RESET)
        assertThat(hs.capabilities.spectrum!!.channels).isEqualTo(4_096)
        assertThat(Capability.DOSE_RATE in hs.capabilities).isFalse()

        val events = ArrayList<DetectorEvent>()
        val job = backgroundScope.launch { conn.events().collect { events += it } }
        advanceTimeBy(5_000); runCurrent()
        assertThat(events.filterIsInstance<DetectorEvent.Reading>()).isNotEmpty()

        val spec = conn.execute(DetectorCommand.ReadSpectrum())
        assertThat(spec.channels).isEqualTo(4_096)
        assertThat(spec.totalCounts).isGreaterThan(0L)

        conn.execute(DetectorCommand.ResetSpectrum)
        val afterReset = conn.execute(DetectorCommand.ReadSpectrum())
        assertThat(afterReset.totalCounts).isEqualTo(0L)

        job.cancel()
        conn.close()
    }

    @Test
    fun linesStreamedBeforeTheHandshakeAreNotTakenForLiveData() = runTest {
        // A reconnect while the device kept streaming: lines from before SET_OUT_OFF are still queued. Processed after
        // the handshake's baseline they read as a "spectrum counter decreased" notice (and short-interval spikes).
        val sim = OpenGammaSimulatedDetector(backgroundScope, cps = 30.0, channels = 4_096)
        val conn = OpenGammaDriver().create(sim.transport, DriverEnvironment(clock()))
        val stale = LongArray(4_096) { if (it == 662) 900_000L else 0L }
        sim.transport.deliverBurst((stale.joinToString(";") + ";\n").toByteArray(Charsets.US_ASCII))
        conn.handshake()
        val events = ArrayList<DetectorEvent>()
        val job = backgroundScope.launch { conn.events().collect { events += it } }
        advanceTimeBy(5_000); runCurrent()
        assertThat(events.filterIsInstance<DetectorEvent.DeviceNotice>()).isEmpty()
        val readings = events.filterIsInstance<DetectorEvent.Reading>()
        assertThat(readings).isNotEmpty()
        assertThat(readings.maxOf { it.cps ?: 0.0 }).isLessThan(10_000.0)
        job.cancel()
        conn.close()
    }

    @Test
    fun aSpectrumLineSentBeforeAResetIsNotCountedAsOneSecondOfCounts() = runTest {
        // The device pushes its cumulative spectrum every second; a line already on the wire (or queued) when the reset
        // goes out still carries the old total. Counted against a zero baseline, the whole accumulated spectrum became
        // one second of counts: a huge count-rate (and derived dose-rate) spike that can raise a false alarm.
        val sim = OpenGammaSimulatedDetector(backgroundScope, cps = 30.0, channels = 4_096)
        val conn = OpenGammaDriver().create(sim.transport, DriverEnvironment(clock()))
        conn.handshake()
        val events = ArrayList<DetectorEvent>()
        val job = backgroundScope.launch { conn.events().collect { events += it } }
        advanceTimeBy(3_000); runCurrent()

        conn.execute(DetectorCommand.ResetSpectrum)
        val stale = LongArray(4_096) { if (it == 662) 500_000L else 0L }
        sim.transport.deliverBurst((stale.joinToString(";") + ";\n").toByteArray(Charsets.US_ASCII))
        advanceTimeBy(5_000); runCurrent()

        val readings = events.filterIsInstance<DetectorEvent.Reading>()
        assertThat(readings).isNotEmpty()
        assertThat(readings.maxOf { it.counts ?: 0L }).isLessThan(500_000L)
        assertThat(readings.maxOf { it.cps ?: 0.0 }).isLessThan(10_000.0)

        job.cancel()
        conn.close()
    }

    @Test
    fun burstCoalescing64KiBAndMalformedLinesRecoverCleanly() = runTest {
        val sim = OpenGammaSimulatedDetector(backgroundScope, cps = 20.0, channels = 4_096)
        val conn = OpenGammaDriver().create(sim.transport, DriverEnvironment(clock()))
        conn.handshake()

        val events = ArrayList<DetectorEvent>()
        val job = backgroundScope.launch { conn.events().collect { events += it } }

        // Deliver > 64 KiB burst containing multiple 4096-channel spectrum lines + a malformed line.
        val burst = buildString {
            repeat(8) { idx ->
                val arr = LongArray(4_096) { if (it == 662) 100L + idx * 10L else 0L }
                append(arr.joinToString(";")).append(";\n")
            }
            append("12;bad;34;\n")
        }.toByteArray(Charsets.US_ASCII)
        assertThat(burst.size).isAtLeast(65_536)
        sim.transport.deliverBurst(burst)
        advanceTimeBy(3_000); runCurrent()

        assertThat(events.filterIsInstance<DetectorEvent.LinkDiagnostic>().any {
            it.kind == LinkDiagnosticKind.FRAME_DISCARDED && "malformed" in it.message
        }).isTrue()
        assertThat(events.filterIsInstance<DetectorEvent.Reading>()).isNotEmpty()

        // Coalesce threshold mode + flushBurst.
        sim.transport.coalesceThresholdBytes = 65_536
        sim.fake.sendSpectrum()
        sim.transport.flushBurst()
        advanceTimeBy(1_500); runCurrent()
        assertThat(events.filterIsInstance<DetectorEvent.Reading>().size).isAtLeast(2)

        job.cancel()
        conn.close()
    }

    @Test
    fun terminalUsbEventsFailFastWithLinkLost() = runTest {
        val triggers: List<(LoopbackStreamTransport) -> Unit> = listOf(
            { it.detach("usb unplugged") },
            { it.permissionLost("usb permission revoked") },
            { it.blockedWhileLocked("unlock phone to reconnect USB") },
        )
        for (trigger in triggers) {
            val sim = OpenGammaSimulatedDetector(backgroundScope)
            val conn = OpenGammaDriver().create(sim.transport, DriverEnvironment(clock()))
            conn.handshake()
            var failure: Throwable? = null
            val job = backgroundScope.launch {
                try {
                    conn.events().collect { }
                } catch (e: Throwable) {
                    failure = e
                }
            }
            advanceTimeBy(500); runCurrent()
            trigger(sim.transport)
            advanceTimeBy(500); runCurrent()
            assertThat(job.isCompleted).isTrue()
            assertThat(failure).isInstanceOf(DetectorLinkLostException::class.java)
            conn.close()
        }
    }
}
