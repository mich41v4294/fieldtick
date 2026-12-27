package app.fieldtick.detector.shproto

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
import app.fieldtick.detector.framing.FramerOutput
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

class ShprotoSimulatedDetector(
    scope: CoroutineScope,
    cps: Long = 42L,
    channels: Int = 4_096,
    infoText: String = FakeShproto.DEFAULT_INFO_TEXT,
) : SimulatedDetector {
    val fake = FakeShproto(scope, cps = cps, channels = channels, infoText = infoText)
    override val transport = LoopbackStreamTransport(
        link = ShprotoDriver().links.first(),
        peer = fake,
        peerAddress = "usb:0403:6001:AS1",
        peerName = "Atom Spectra",
    )
    override val advertisement: Advertisement? = null
    override val endpoint: DiscoveredEndpoint = DiscoveredEndpoint.Usb(
        deviceId = "usb:0403:6001:AS1",
        vendorId = ShprotoProtocol.USB_VID_FTDI,
        productId = ShprotoProtocol.USB_PID_FT232R,
        interfaceClasses = setOf(UsbId.CLASS_VENDOR),
        product = "FT232R USB UART",
    )
    override val trueCps: Double = cps.toDouble()

    override fun dropLink() {
        transport.drop()
        fake.stop()
    }

    override fun injectGarbage(bytes: ByteArray) = transport.injectGarbage(bytes)

    override fun truncateNextFrame(): Boolean {
        fake.truncateNextSweep = true
        return true
    }
}

class ShprotoConformanceTest : DetectorConformanceSuite() {
    override val driver: DetectorDriver = ShprotoDriver()
    override val discoveredByBleScan: Boolean = false
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope) = ShprotoSimulatedDetector(scope)
}

class ShprotoProtocolTest {
    @Test
    fun crc16ModbusMatchesStandardVector() {
        val check = "123456789".toByteArray(Charsets.US_ASCII)
        assertThat(ShprotoProtocol.crc16(check)).isEqualTo(0x4B37)

        // Appending CRC16 little-endian yields 0 when re-computed over data + crc.
        val crc = ShprotoProtocol.crc16(check)
        val withCrc = check + byteArrayOf((crc and 0xFF).toByte(), ((crc ushr 8) and 0xFF).toByte())
        assertThat(ShprotoProtocol.crc16(withCrc)).isEqualTo(0)
    }

    @Test
    fun escapeAndUnescapeRoundTripsSpecialBytesIncludingCrc() {
        val payload = byteArrayOf(
            0x00,
            ShprotoProtocol.START.toByte(),
            ShprotoProtocol.ESC.toByte(),
            ShprotoProtocol.FINISH.toByte(),
            ShprotoProtocol.PREFIX.toByte(),
            0x01,
            0x7F,
            0xFE.toByte(),
            0xFD.toByte(),
            0xA5.toByte(),
        )
        val wire = ShprotoProtocol.encodePacket(ShprotoProtocol.CMD_STAT, payload)
        assertThat(wire[0].toInt() and 0xFF).isEqualTo(ShprotoProtocol.PREFIX)
        assertThat(wire[1].toInt() and 0xFF).isEqualTo(ShprotoProtocol.START)
        assertThat(wire.last().toInt() and 0xFF).isEqualTo(ShprotoProtocol.FINISH)
        // Inside the frame (between START and FINISH), unescaped special bytes must never appear.
        for (i in 2 until wire.size - 1) {
            val b = wire[i].toInt() and 0xFF
            if (b != ShprotoProtocol.ESC) {
                assertThat(b).isNoneOf(ShprotoProtocol.START, ShprotoProtocol.FINISH)
            }
        }

        // Round-trip both as a single burst and byte-at-a-time.
        val f1 = ShprotoProtocol.newFramer()
        val frames1 = f1.feed(wire).filterIsInstance<FramerOutput.Frame>()
        assertThat(frames1).hasSize(1)
        val d1 = ShprotoProtocol.decodeFrame(frames1.single().bytes)!!
        assertThat(d1.cmd).isEqualTo(ShprotoProtocol.CMD_STAT)
        assertThat(d1.payload).isEqualTo(payload)

        val f2 = ShprotoProtocol.newFramer()
        val frames2 = wire.flatMap { f2.feed(byteArrayOf(it)) }.filterIsInstance<FramerOutput.Frame>()
        assertThat(frames2).hasSize(1)
        assertThat(ShprotoProtocol.decodeFrame(frames2.single().bytes)!!.payload).isEqualTo(payload)
    }

    @Test
    fun bootloaderCommand0xF3IsForbidden() {
        val err = runCatching { ShprotoProtocol.encodePacket(ShprotoProtocol.CMD_BOOTLOADER, byteArrayOf(1)) }.exceptionOrNull()
        assertThat(err).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun textCommandsAreNulTerminatedInsideMode0x03() {
        for (cmd in listOf(
            ShprotoProtocol.TEXT_START,
            ShprotoProtocol.TEXT_STOP,
            ShprotoProtocol.TEXT_RESET,
            ShprotoProtocol.TEXT_INFO,
            ShprotoProtocol.textSetNoise(15),
        )) {
            val wire = ShprotoProtocol.encodeTextCommand(cmd)
            val framer = ShprotoProtocol.newFramer()
            val frame = ShprotoProtocol.decodeFrame(framer.feed(wire).filterIsInstance<FramerOutput.Frame>().single().bytes)!!
            assertThat(frame.cmd).isEqualTo(ShprotoProtocol.CMD_TEXT)
            assertThat(frame.payload.last()).isEqualTo(0.toByte())
            assertThat(ShprotoProtocol.decodeTextPayload(frame.payload)).isEqualTo(cmd)
        }
    }

    @Test
    fun goldenStatHistogramAndInfoFixtures() {
        // Golden stat packet (18 bytes: time=9219, cpu_load=23, cps=147, lost_impulses=5, pulse_width=12345).
        val statBytes = byteArrayOf(
            0x03, 0x24, 0x00, 0x00, // 9219
            0x17, 0x00,             // 23
            0x93.toByte(), 0x00, 0x00, 0x00, // 147
            0x05, 0x00, 0x00, 0x00, // 5
            0x39, 0x30, 0x00, 0x00, // 12345
        )
        val stat = ShprotoProtocol.parseStat(statBytes)!!
        assertThat(stat.totalTimeS).isEqualTo(9219L)
        assertThat(stat.cpuLoadPct).isEqualTo(23)
        assertThat(stat.cps).isEqualTo(147L)
        assertThat(stat.lostImpulses).isEqualTo(5L)
        assertThat(stat.pulseWidth).isEqualTo(12345L)

        // Minimal 10-byte stat packet (without lost/pulseWidth).
        val minStat = ShprotoProtocol.parseStat(statBytes.copyOf(10))!!
        assertThat(minStat.lostImpulses).isNull()
        assertThat(minStat.pulseWidth).isNull()
        assertThat(ShprotoProtocol.parseStat(statBytes.copyOf(9))).isNull()

        // Golden histogram chunk (offset=64, 2 bins: 100 and 2500).
        val histBytes = byteArrayOf(
            0x40, 0x00, // offset = 64
            0x64, 0x00, 0x00, 0x00, // 100
            0xC4.toByte(), 0x09, 0x00, 0x00, // 2500
        )
        val chunk = ShprotoProtocol.parseHistogramChunk(histBytes)!!
        assertThat(chunk.offset).isEqualTo(64)
        assertThat(chunk.bins.toList()).containsExactly(100L, 2500L).inOrder()
        assertThat(ShprotoProtocol.parseHistogramChunk(histBytes.copyOf(7))).isNull() // unaligned length

        // Golden -inf fixture from MIT atomspectra-esp32 PROTOCOL.en.md.
        val info = ShprotoProtocol.parseInfoText(FakeShproto.DEFAULT_INFO_TEXT)
        assertThat(info.firmwareVersion).isEqualTo("13")
        assertThat(info.rise).isEqualTo(8)
        assertThat(info.fall).isEqualTo(12)
        assertThat(info.noise).isEqualTo(15)
        assertThat(info.samplingFreqHz).isEqualTo(3_000_000.0)
        assertThat(info.maxIntegral).isEqualTo(30_000L)
        assertThat(info.hyst).isEqualTo(1)
        assertThat(info.mode).isEqualTo(0)
        assertThat(info.step).isEqualTo(1)
        assertThat(info.acquisitionTimeS).isEqualTo(9219L)
        assertThat(info.hvPot).isEqualTo(102)
        assertThat(info.baselinePot).isEqualTo(26)
        assertThat(info.temperaturesC).containsExactly(null, null, 33.5).inOrder()
        assertThat(info.primaryTemperatureC).isEqualTo(33.5)
        assertThat(info.fields["Tco"]).isEqualTo("[0 0 0 0]")
        assertThat(info.fields["PileUp"]).isEqualTo("[]")
    }

    @Test
    fun crcMismatchAndCorruptedFramesAreCountedAndDropped() {
        val good = ShprotoProtocol.encodePacket(ShprotoProtocol.CMD_STAT, ByteArray(10) { 0x11 })
        val badCrc = good.copyOf().also { it[3] = (it[3].toInt() xor 0x01).toByte() }
        val shortFrame = byteArrayOf(ShprotoProtocol.START.toByte(), 0x04, ShprotoProtocol.FINISH.toByte())
        val danglingEsc = byteArrayOf(ShprotoProtocol.START.toByte(), 0x04, ShprotoProtocol.ESC.toByte(), ShprotoProtocol.FINISH.toByte())
        val truncated = byteArrayOf(ShprotoProtocol.START.toByte(), 0x04, 0x01, 0x02)

        val framer = ShprotoProtocol.newFramer()
        val outputs = framer.feed(badCrc + shortFrame + danglingEsc + truncated + good)
        val frames = outputs.filterIsInstance<FramerOutput.Frame>()
        val discarded = outputs.filterIsInstance<FramerOutput.Discarded>()

        assertThat(frames).hasSize(1)
        assertThat(discarded).hasSize(4)
        assertThat(framer.crcErrorCount).isEqualTo(1)
        assertThat(framer.droppedFrameCount).isEqualTo(4)
    }

    @Test
    fun driverNeverAutoClaimsAmbiguousUsbIds() {
        val driver = ShprotoDriver()
        assertThat(driver.usbMatcher).isEqualTo(UsbMatcher.NONE)
        assertThat(driver.experimental).isTrue()
        assertThat(driver.matcher.match(Advertisement("AA:BB", "AtomSpectra"))).isEqualTo(MatchConfidence.NONE)

        val reg = DriverRegistry(listOf(driver))
        assertThat(reg.match(DiscoveredEndpoint.Usb("1", 0x0403, 0x6001, setOf(UsbId.CLASS_VENDOR)))).isNull()
        assertThat(reg.match(DiscoveredEndpoint.Usb("2", 0x1A86, 0x7523, setOf(UsbId.CLASS_VENDOR)))).isNull()
        assertThat(reg.match(DiscoveredEndpoint.Usb("3", 0x10C4, 0xEA60, setOf(UsbId.CLASS_VENDOR)))).isNull()
        assertThat(reg.match(DiscoveredEndpoint.Usb("4", 0x0483, 0xDF11, setOf(UsbId.CLASS_VENDOR)))).isNull()
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ShprotoConnectionTest {
    private fun TestScope.clock() = object : DetectorClock {
        override fun elapsedMs() = testScheduler.currentTime
        override fun wallMs() = 1_798_027_200_000L + testScheduler.currentTime
    }

    @Test
    fun byteAtATime8192ChannelStressAndResetAndAcquisitionKeptOnClose() = runTest {
        val sim = ShprotoSimulatedDetector(backgroundScope, cps = 55L, channels = 8_192)
        sim.transport.byteAtATime = true
        val conn = ShprotoDriver().create(sim.transport, DriverEnvironment(clock()))

        val hs = conn.handshake()
        assertThat(hs.capabilities.supported).containsAtLeast(
            Capability.SPECTRUM,
            Capability.SPECTRUM_RESET,
            Capability.TEMPERATURE,
        )
        assertThat(hs.capabilities.spectrum!!.channels).isEqualTo(8_192)
        assertThat(hs.identity.applicationFirmware?.version).isEqualTo("13")

        val events = ArrayList<DetectorEvent>()
        val job = backgroundScope.launch { conn.events().collect { events += it } }
        advanceTimeBy(4_000); runCurrent()

        assertThat(events.filterIsInstance<DetectorEvent.Reading>()).isNotEmpty()
        assertThat(events.filterIsInstance<DetectorEvent.Status>().first().temperatureC).isEqualTo(33.5)

        val spec = conn.execute(DetectorCommand.ReadSpectrum())
        assertThat(spec.channels).isEqualTo(8_192)
        assertThat(spec.totalCounts).isGreaterThan(0L)

        conn.execute(DetectorCommand.ResetSpectrum)
        assertThat(sim.fake.receivedCommands).contains(ShprotoProtocol.TEXT_RESET)
        assertThat(conn.execute(DetectorCommand.ReadSpectrum()).totalCounts).isEqualTo(0L)

        job.cancel()
        conn.close()
        // Disconnecting leaves acquisition running on the detector.
        assertThat(sim.fake.receivedCommands).doesNotContain(ShprotoProtocol.TEXT_STOP)
    }

    @Test
    fun burstCoalescing64KiBCrcErrorsAndPulseFramesDiagnostics() = runTest {
        val sim = ShprotoSimulatedDetector(backgroundScope, cps = 35L, channels = 4_096, infoText = FakeShproto.NO_TEMP_INFO_TEXT)
        val conn = ShprotoDriver().create(sim.transport, DriverEnvironment(clock()))
        val hs = conn.handshake()
        assertThat(Capability.TEMPERATURE in hs.capabilities).isFalse()

        val events = ArrayList<DetectorEvent>()
        val job = backgroundScope.launch { conn.events().collect { events += it } }

        // Push a > 64 KiB coalesced burst containing 4 full 4096-channel sweeps + a corrupted stat + pulse packet.
        sim.fake.corruptNextStatCrc = true
        val badStat = sim.fake.buildStatPacket(currentCps = 99L)
        val goodStat = sim.fake.buildStatPacket(currentCps = 40L)
        val sweep = sim.fake.buildHistogramSweepBytes()
        val burst = sweep + sweep + sweep + sweep + badStat + goodStat
        assertThat(burst.size).isAtLeast(65_536)
        sim.transport.deliverBurst(burst)
        sim.fake.sendPulsePacket()
        advanceTimeBy(2_000); runCurrent()

        val diag = conn.execute(DetectorCommand.ReadDiagnostics())
        val linkEntries = diag.section(app.fieldtick.detector.DiagnosticSectionId.LINK)!!.entries.associateBy { it.key }
        assertThat(linkEntries["link.crc_errors"]!!.value.toInt()).isAtLeast(1)
        assertThat(linkEntries["link.dropped_frames"]!!.value.toInt()).isAtLeast(1)
        assertThat(linkEntries["link.pulse_frames"]!!.value.toInt()).isEqualTo(1)
        assertThat(events.filterIsInstance<DetectorEvent.LinkDiagnostic>().any {
            it.kind == LinkDiagnosticKind.FRAME_DISCARDED && "CRC16" in it.message
        }).isTrue()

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
            val sim = ShprotoSimulatedDetector(backgroundScope)
            val conn = ShprotoDriver().create(sim.transport, DriverEnvironment(clock()))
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
