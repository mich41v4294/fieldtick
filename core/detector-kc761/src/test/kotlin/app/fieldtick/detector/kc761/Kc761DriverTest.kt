package app.fieldtick.detector.kc761

import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorProtocolException
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.LoopbackGattTransport
import app.fieldtick.detector.MatchConfidence
import app.fieldtick.detector.MtuTooSmallException
import app.fieldtick.detector.NordicUart
import app.fieldtick.detector.framing.FramerOutput
import app.fieldtick.detector.testkit.DetectorConformanceSuite
import app.fieldtick.detector.testkit.SimulatedDetector
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.util.UUID
import kotlin.random.Random

class Kc761SimulatedDetector(
    scope: CoroutineScope,
    cps: Double = 20.0,
    mtu: Int = 185,
    autoUpload: Boolean = true,
    channels: Int = 2048,
    calibration: Kc761Protocol.Calibration = FakeKc761.DEFAULT_CALIBRATION,
) : SimulatedDetector {
    val fake = FakeKc761(scope, cps, autoUpload, channels, Random(8), calibration = calibration)
    override val transport = LoopbackGattTransport((Kc761Driver().links.first() as LinkProfile.BleGatt).gatt, fake, mtu = mtu)
    override val advertisement = Advertisement("D7:61:00:00:47:11", "KC761B-4711", listOf(Kc761Protocol.SERVICE), rssi = -64)
    override val trueCps = cps
    override fun dropLink() { transport.drop(); fake.stop() }
    override fun injectGarbage(bytes: ByteArray) = transport.inject(bytes)
    override fun truncateNextFrame(): Boolean { fake.truncateNext = true; return true }
}

class Kc761ConformanceTest : DetectorConformanceSuite() {
    override val driver: DetectorDriver = Kc761Driver()
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope) = Kc761SimulatedDetector(scope)
}

class Kc761ProtocolTest {
    private fun hex(s: String) = s.split(' ').filter { it.isNotEmpty() }.map { it.toInt(16).toByte() }.toByteArray()

    /**
     * DEVICE_INFO vector from GImDX/kc761-ha (MIT) tests/test_protocol.py `MANUAL_DEVICE_INFO_FRAME`,
     * built from the vendor manual's table.
     */
    private val manualDeviceInfo = hex("05 a5 64 00 0c 0c b4 b4 02 00 00") + ByteArray(25) + "7601-0000-000001".toByteArray() + hex(
        "10 0e 00 00 20 1c 00 00 00 00 80 3f 00 00 00 40 " +
            "20 1c 00 00 40 38 00 00 00 00 00 40 00 00 80 40 " +
            "30 2a 00 00 60 54 00 00 00 00 40 40 00 00 c0 40",
    )

    @Test
    fun deviceInfoManualVector() {
        assertThat(manualDeviceInfo.size).isEqualTo(100)
        val frames = Kc761Protocol.newFramer().feed(manualDeviceInfo).filterIsInstance<FramerOutput.Frame>()
        val f = Kc761Protocol.decode(frames.single().bytes)!!
        assertThat(f.sync).isEqualTo(5)
        val i = Kc761Protocol.parseDeviceInfo(f)!!
        assertThat(i.deviceId).isEqualTo("7601-0000-000001")
        assertThat(i.modelName).isEqualTo("KC761A/B")
        assertThat(i.hardwareText).isEqualTo("1.2")
        assertThat(i.firmwareText).isEqualTo("1.80")
        assertThat(i.coprocessorText).isEqualTo("1.80")
        assertThat(i.sensorTypes).containsExactly(2, 0, 0).inOrder()
        assertThat(i.cumulative[0]).isEqualTo(Kc761Protocol.Cumulative(3600, 7200, 1.0, 2.0))
        assertThat(i.cumulative[2]).isEqualTo(Kc761Protocol.Cumulative(10800, 21600, 3.0, 6.0))
        assertThat(Kc761Protocol.frame(5, Kc761Protocol.FLAG_DEVICE_INFO, Kc761Protocol.encodeDeviceInfo(i)).toList()).isEqualTo(manualDeviceInfo.toList())
    }

    @Test
    fun versionFormatting() {
        assertThat(Kc761Protocol.formatFirmware(199)).isEqualTo("1.99")
        assertThat(Kc761Protocol.formatFirmware(180)).isEqualTo("1.80")
        assertThat(Kc761Protocol.formatFirmware(105)).isEqualTo("1.05")
        assertThat(Kc761Protocol.formatCoprocessor(11)).isEqualTo("1.1") // observed: UI shows v1.1
    }

    @Test
    fun binary16() {
        assertThat(Kc761Protocol.halfToDouble(0x3C00)).isEqualTo(1.0)
        assertThat(Kc761Protocol.halfToDouble(0xBC00)).isEqualTo(-1.0) // "channel off" sentinel
        assertThat(Kc761Protocol.halfToDouble(0x0001)).isEqualTo(Math.pow(2.0, -24.0))
        assertThat(Kc761Protocol.halfToDouble(0x03FF)).isEqualTo(1023 * Math.pow(2.0, -24.0))
        assertThat(Kc761Protocol.halfToDouble(0x0400)).isEqualTo(Math.pow(2.0, -14.0))
        assertThat(Kc761Protocol.halfToDouble(0x7BFF)).isEqualTo(65504.0)
        assertThat(Kc761Protocol.halfToDouble(0x7C00).isInfinite()).isTrue()
        assertThat(Kc761Protocol.halfToDouble(0x7E00).isNaN()).isTrue()
        // The median gamma dose-equivalent rate recorded by kc761-ha on a real unit (mSv/h).
        assertThat(Kc761Protocol.halfToDouble(0x07E8)).isWithin(1e-18).of(0.000120639801025391)
        for (bits in listOf(0x0000, 0x0001, 0x03FF, 0x0400, 0x07E8, 0x3555, 0x3C00, 0x7BFF, 0xBC00, 0x8001)) {
            assertThat(Kc761Protocol.doubleToHalf(Kc761Protocol.halfToDouble(bits))).isEqualTo(bits)
        }
    }

    /** A status frame laid out by hand at the documented offsets (independent of encodeStatus). */
    @Test
    fun statusFrameByHand() {
        val p = ByteArray(77)
        p[0] = 0x04; p[1] = 0x0D; p[2] = 0x07; p[3] = 1; p[4] = 0x80.toByte()
        p[5] = 0xE1.toByte(); p[6] = 0x03 // 993 hPa
        p[7] = 0x35; p[8] = 0x01 // 309 → 30.9 °C
        p[9] = 0x40; p[10] = 0x2F; p[11] = 0x2B; p[12] = 0x6B // epoch s, LE
        // RAD0 at 29: cps 16, dose 0x07E8, dose-eq 0x07E8, avg 0
        p[29] = 16; p[33] = 0xE8.toByte(); p[34] = 0x07; p[35] = 0xE8.toByte(); p[36] = 0x07
        for (k in 1..2) { // RAD1/RAD2 off: −1 everywhere
            val o = 29 + 16 * k
            for (i in 0 until 4) p[o + i] = 0xFF.toByte()
            p[o + 4] = 0x00; p[o + 5] = 0xBC.toByte(); p[o + 6] = 0x00; p[o + 7] = 0xBC.toByte()
            p[o + 8] = 0x00; p[o + 9] = 0x00; p[o + 10] = 0x80.toByte(); p[o + 11] = 0xBF.toByte() // float −1
            p[o + 12] = 0x00; p[o + 13] = 0xBC.toByte(); p[o + 14] = 0x00; p[o + 15] = 0xBC.toByte()
        }
        val raw = Kc761Protocol.frame(0, Kc761Protocol.FLAG_STATUS_UPLOAD, p)
        assertThat(raw.size).isEqualTo(81)
        val s = Kc761Protocol.parseStatus(Kc761Protocol.decode(raw)!!)!!
        assertThat(s.pushed).isTrue()
        assertThat(s.activeSensor).isEqualTo(0)
        assertThat(s.autoUpload).isTrue()
        assertThat(s.batteryPct).isEqualTo(0) // 0x80: bit 7 set, low 7 bits = 0 %
        assertThat(s.batteryFlagBit7).isTrue()
        assertThat(s.pressureHpa).isEqualTo(993)
        assertThat(s.temperatureC).isWithin(1e-9).of(30.9)
        assertThat(s.deviceTimeEpochS).isEqualTo(0x6B2B2F40L)
        assertThat(s.gamma.rawCps).isEqualTo(16)
        assertThat(s.gamma.doseEqRateMicroSvH!!).isWithin(1e-9).of(0.120639801025391)
        assertThat(s.channels[1].rawCps).isNull()
        assertThat(s.channels[1].rawDoseEqRateMilliSvH).isNull()
        assertThat(s.channels[2].avgCps).isNull()
    }

    @Test
    fun implausibleStatusIsRejected() {
        fun parse(p: ByteArray) = Kc761Protocol.parseStatus(Kc761Protocol.decode(Kc761Protocol.frame(0, Kc761Protocol.FLAG_STATUS_QUERY, p))!!)
        val ok = Kc761Protocol.encodeStatus(gamma = Triple(5, 0.0001, 0.0001))
        assertThat(parse(ok)).isNotNull()
        assertThat(parse(ok.copyOf().also { it[3] = 7 })).isNull() // auto upload not 0/1
        assertThat(parse(ok.copyOf().also { it[7] = 0x10; it[8] = 0x27 })).isNull() // 1000 °C
        assertThat(parse(ok.copyOf().also { it[29] = 0xFE.toByte(); it[30] = 0xFF.toByte(); it[31] = 0xFF.toByte(); it[32] = 0xFF.toByte() })).isNull() // cps −2
        assertThat(parse(ok.copyOf().also { it[35] = 0x00; it[36] = 0x7E })).isNull() // NaN dose
        assertThat(parse(ok.copyOf().also { it[4] = 0x65 })!!.batteryPct).isNull() // 101 %
        assertThat(parse(ok.copyOf().also { it[4] = 0xE4.toByte() })!!.batteryPct).isEqualTo(100)
    }

    @Test
    fun framerSplitsCoalescesAndResynchronises() {
        val a = Kc761Protocol.frame(1, Kc761Protocol.FLAG_STATUS_QUERY, Kc761Protocol.encodeStatus(gamma = Triple(5, 0.0001, 0.0001)))
        val b = Kc761Protocol.frame(2, Kc761Protocol.FLAG_MC_QUERY, Kc761Protocol.encodeSegment(Kc761Protocol.Segment(0, 0, 1, IntArray(512) { it })))
        val c = Kc761Protocol.frame(3, Kc761Protocol.FLAG_ACK, byteArrayOf(0, 0x63))
        val stream = byteArrayOf(0x13, 0x37) + a + b + byteArrayOf(9, 9, 9) + c
        for (chunk in listOf(1, 7, 182, 504, stream.size)) {
            val f = Kc761Protocol.newFramer()
            val out = stream.toList().chunked(chunk).flatMap { f.feed(it.toByteArray()) }
            val frames = out.filterIsInstance<FramerOutput.Frame>().map { it.bytes.toList() }
            assertThat(frames).containsExactly(a.toList(), b.toList(), c.toList()).inOrder()
            assertThat(out.filterIsInstance<FramerOutput.Discarded>().sumOf { it.bytes.size }).isEqualTo(5)
        }
        // A garbage header can't claim more than the largest documented frame.
        assertThat(Kc761Protocol.plausibleLength(Kc761Protocol.FLAG_MC_UPLOAD, 16_000)).isFalse()
        assertThat(Kc761Protocol.plausibleLength(Kc761Protocol.FLAG_MC_UPLOAD, 1033)).isTrue()
        assertThat(Kc761Protocol.plausibleLength(Kc761Protocol.FLAG_STATUS_UPLOAD, 80)).isFalse()
        assertThat(Kc761Protocol.plausibleLength(0x42, 10)).isFalse()
    }

    @Test
    fun onlyReadCommandsCanBeEncoded() {
        assertThat(Kc761Protocol.encodeRead(0x54, 1).toList()).isEqualTo(listOf<Byte>(0, 0x54, 1, 0))
        assertThat(Kc761Protocol.encodeRead(0x53, 2).toList()).isEqualTo(listOf<Byte>(0, 0x53, 2, 0))
        assertThat(Kc761Protocol.encodeRead(0x52, 3, 0).toList()).isEqualTo(listOf<Byte>(0, 0x52, 3, 0, 0))
        for (cmd in listOf(0x62, 0x63, 0x64, 0x66)) {
            assertThat(runCatching { Kc761Protocol.encodeRead(cmd, 1) }.isFailure).isTrue()
        }
    }

    private fun seg(offset: Int, n: Int, ratio: Int = 1, value: (Int) -> Int = { it }) =
        Kc761Protocol.Segment(0, offset, ratio, IntArray(n) { value(offset + it) })

    @Test
    fun spectrumAssembly() {
        val full = listOf(seg(1024, 512), seg(0, 512), seg(1536, 512, ratio = 3), seg(512, 512))
        val ok = Kc761Protocol.assemble(full + seg(512, 512)) as Kc761Protocol.Assembly.Complete // duplicate ignored
        assertThat(ok.counts.size).isEqualTo(2048)
        assertThat(ok.counts[600]).isEqualTo(600)
        assertThat(ok.counts[1600]).isEqualTo(4800) // ratio applied
        assertThat(Kc761Protocol.assemble(full - full[3])).isEqualTo(Kc761Protocol.Assembly.Incomplete("gap at channel 512"))
        assertThat(Kc761Protocol.assemble(listOf(seg(0, 512), seg(500, 524)))).isInstanceOf(Kc761Protocol.Assembly.Incomplete::class.java)
        assertThat(Kc761Protocol.assemble(listOf(seg(0, 512), seg(512, 300)))).isInstanceOf(Kc761Protocol.Assembly.Incomplete::class.java)
        // 1024 channels in 400-channel fragments: the last one is padded with 0xFFFF beyond 1024.
        val padded = listOf(seg(0, 400), seg(400, 400), seg(800, 400) { if (it >= 1024) 0xFFFF else 7 })
        val p = Kc761Protocol.assemble(padded) as Kc761Protocol.Assembly.Complete
        assertThat(p.counts.size).isEqualTo(1024)
        assertThat(p.counts.last()).isEqualTo(7)
        // 0xFFFF *before* the boundary is a count, not padding
        val p2 = Kc761Protocol.assemble(listOf(seg(0, 1024) { if (it == 1023) 0xFFFF else 1 })) as Kc761Protocol.Assembly.Complete
        assertThat(p2.counts[1023]).isEqualTo(0xFFFF)
        assertThat(Kc761Protocol.assemble(emptyList())).isInstanceOf(Kc761Protocol.Assembly.Incomplete::class.java)
    }

    private val zero = Kc761Protocol.Cubic(0.0, 0.0, 0.0, 0.0)

    @Test
    fun singleCubicCalibrationMapsExactly() {
        val q = Kc761Protocol.Cubic(a = 1e-8, b = 2e-5, c = 1.4, d = 3.0)
        val cal = FakeKc761.DEFAULT_CALIBRATION.copy(zoom = listOf(1.01, 1.0, 1.0), offset = listOf(-2.0, 0.0, 0.0), gammaMiddle = q)
        val (poly, err) = Kc761Protocol.gammaPolynomial(cal, 2048)
        assertThat(err).isEqualTo(0.0)
        assertThat(poly).containsExactly(3.0 * 1.01 - 2.0, 1.4 * 1.01, 2e-5 * 1.01, 1e-8 * 1.01).inOrder()
        val spectrum = app.fieldtick.detector.DetectorSpectrum(LongArray(2048), 1, poly, false)
        assertThat(spectrum.energyKeV(1500.0)).isWithin(1e-9).of(cal.energyKeV(0, 1500.0))
        // custom curve wins when selected
        val custom = cal.copy(customSelected = true, custom = Kc761Protocol.Cubic(0.0, 0.0, 2.0, 0.0))
        assertThat(Kc761Protocol.gammaPolynomial(custom, 2048).first[1]).isWithin(1e-12).of(2.0 * 1.01)
        // calibration round-trips through its frame
        val back = Kc761Protocol.parseCalibration(Kc761Protocol.decode(Kc761Protocol.frame(1, Kc761Protocol.FLAG_CAL, Kc761Protocol.encodeCalibration(cal)))!!)!!
        assertThat(back.gammaMiddle.c).isWithin(1e-6).of(1.4)
        assertThat(back.zoom[0]).isWithin(1e-6).of(1.01)
    }

    @Test
    fun threeSegmentCalibrationIsRefittedWithItsResidual() {
        // Continuous piecewise-linear curve with a slope change: a cubic can only approximate it.
        val cal = FakeKc761.DEFAULT_CALIBRATION.copy(
            factoryVersion = 2, node1 = 300, node2 = 1500,
            gammaLow = Kc761Protocol.Cubic(0.0, 0.0, 1.2, 0.0),
            gammaMiddle = Kc761Protocol.Cubic(0.0, 0.0, 1.5, -90.0),
            gammaHigh = Kc761Protocol.Cubic(0.0, 0.0, 1.6, -240.0),
        )
        val (poly, err) = Kc761Protocol.gammaPolynomial(cal, 2048)
        assertThat(poly).hasSize(4)
        assertThat(err).isGreaterThan(0.0)
        assertThat(err).isLessThan(30.0)
        val fitAt1000 = poly[0] + 1000 * (poly[1] + 1000 * (poly[2] + 1000 * poly[3]))
        assertThat(fitAt1000).isWithin(err).of(cal.energyKeV(0, 1000.0))
    }

    @Test
    fun matcherAndProfile() {
        val d = Kc761Driver()
        val gatt = (d.links.first() as LinkProfile.BleGatt).gatt
        assertThat(gatt.serviceUuid).isEqualTo(Kc761Protocol.SERVICE)
        assertThat(gatt.minimumMtu).isEqualTo(185)
        assertThat(gatt.writeCharacteristic.uuid).isEqualTo(NordicUart.RX)
        assertThat(d.handOffPolicy.exclusiveLink).isFalse()
        assertThat(d.matcher.match(Advertisement("x", null, listOf(Kc761Protocol.SERVICE)))).isEqualTo(MatchConfidence.SERVICE_UUID)
        assertThat(d.matcher.match(Advertisement("x", "KC761C", listOf(NordicUart.SERVICE)))).isEqualTo(MatchConfidence.NAME_AND_SERVICE)
        assertThat(d.matcher.match(Advertisement("x", "Raysid", listOf(NordicUart.SERVICE)))).isEqualTo(MatchConfidence.NONE)
        val other = UUID.randomUUID()
        assertThat((Kc761Driver(other).links.first() as LinkProfile.BleGatt).gatt.serviceUuid).isEqualTo(other)
        assertThat(Kc761Driver(other).matcher.serviceUuids).containsExactly(other)
    }
}

class Kc761ConnectionTest {
    private fun TestScope.clock() = object : DetectorClock {
        override fun elapsedMs() = testScheduler.currentTime
        override fun wallMs() = testScheduler.currentTime
    }

    @Test
    fun mtuBelow185FailsAtOnceWithAClearError() = runTest {
        val d = Kc761SimulatedDetector(backgroundScope, mtu = 23)
        val e = runCatching { Kc761Driver().create(d.transport, DriverEnvironment(clock())).handshake() }.exceptionOrNull()
        assertThat(e).isInstanceOf(MtuTooSmallException::class.java)
        assertThat(e!!.message).contains("185")
        assertThat(d.transport.writes).isEmpty() // nothing was sent to a device that can't answer
    }

    @Test
    fun handshakeIdentitySpectrumAndReadOnly() = runTest {
        val d = Kc761SimulatedDetector(backgroundScope, mtu = 185)
        val c = Kc761Driver().create(d.transport, DriverEnvironment(clock()))
        val h = c.handshake()
        assertThat(h.identity.model).isEqualTo("KC761A/B")
        assertThat(h.identity.serial).isEqualTo("7601-0000-004711")
        assertThat(h.identity.storageKey).isEqualTo("kc761:7601-0000-004711")
        assertThat(h.identity.firmware.map { it.id to it.version }).containsExactly("application" to "1.99", "coprocessor" to "1.1").inOrder()
        assertThat(h.identity.hardwareRevision).isEqualTo("1.2")
        assertThat(h.capabilities.spectrum!!.channels).isEqualTo(2048)
        assertThat(h.capabilities.spectrum!!.calibrationDegree).isEqualTo(3)
        assertThat(Capability.TIME_SYNC in h.capabilities).isFalse()
        assertThat(Capability.SPECTRUM_RESET in h.capabilities).isFalse()
        assertThat(Capability.DOSE_RESET in h.capabilities).isFalse()

        val s = c.execute(DetectorCommand.ReadSpectrum())
        assertThat(s.channels).isEqualTo(2048)
        val expected = LongArray(2048) { ch -> if (ch in 512 until 1024) d.fake.spectrum[ch] / 2 * 2 else d.fake.spectrum[ch] }
        assertThat(s.counts.toList()).isEqualTo(expected.toList())
        assertThat(s.durationS).isEqualTo(16118)
        assertThat(s.energyKeV(100.0)).isWithin(1e-4).of(150.0)
        assertThat(d.fake.illegalWrites).isEmpty()
        assertThat(d.fake.commands.toSet()).isEqualTo(setOf(0x54, 0x55, 0x52))
    }

    @Test
    fun aDroppedFragmentIsRetriedAndNeverPublishedPartially() = runTest {
        val d = Kc761SimulatedDetector(backgroundScope)
        val c = Kc761Driver().create(d.transport, DriverEnvironment(clock()))
        c.handshake()
        d.fake.dropFragmentTimes = 1
        assertThat(c.execute(DetectorCommand.ReadSpectrum()).channels).isEqualTo(2048)
        d.fake.dropFragmentTimes = 2
        val e = runCatching { c.execute(DetectorCommand.ReadSpectrum()) }.exceptionOrNull()
        assertThat(e).isInstanceOf(DetectorProtocolException::class.java)
        assertThat(e!!.message).contains("gap")
    }

    @Test
    fun withoutAutoUploadTheStatusIsPolled() = runTest {
        val d = Kc761SimulatedDetector(backgroundScope, cps = 30.0, autoUpload = false)
        val c = Kc761Driver().create(d.transport, DriverEnvironment(clock()))
        c.handshake()
        val ev = mutableListOf<DetectorEvent>()
        val job = backgroundScope.launch { c.events().collect { ev += it } }
        advanceTimeBy(20_000); runCurrent()
        job.cancel()
        val r = ev.filterIsInstance<DetectorEvent.Reading>()
        assertThat(r.size).isAtLeast(8)
        assertThat(r.all { it.doseRateMicroSvH != null && it.cps != null }).isTrue()
        assertThat(d.fake.commands.count { it == Kc761Protocol.CMD_GET_STA }).isAtLeast(8)
        assertThat(ev.filterIsInstance<DetectorEvent.Status>().first().batteryPct).isEqualTo(87)
        assertThat(d.fake.illegalWrites).isEmpty()
    }

    @Test
    fun pushedStatusNeedsNoPollingAndGammaOffGivesNoReadings() = runTest {
        val d = Kc761SimulatedDetector(backgroundScope)
        val c = Kc761Driver().create(d.transport, DriverEnvironment(clock()))
        c.handshake()
        val ev = mutableListOf<DetectorEvent>()
        val job = backgroundScope.launch { c.events().collect { ev += it } }
        advanceTimeBy(10_500); runCurrent()
        assertThat(ev.filterIsInstance<DetectorEvent.Reading>().size).isAtLeast(9)
        assertThat(d.fake.commands.count { it == Kc761Protocol.CMD_GET_STA }).isEqualTo(0)
        d.fake.gammaOff = true
        val mark = ev.filterIsInstance<DetectorEvent.Reading>().size
        advanceTimeBy(5_000); runCurrent()
        job.cancel()
        assertThat(ev.filterIsInstance<DetectorEvent.Reading>().size).isEqualTo(mark)
        assertThat(ev.filterIsInstance<DetectorEvent.LinkDiagnostic>().count { "gamma channel off" in it.message }).isAtLeast(4)
    }

    @Test
    fun diagnosticsShowTheRefitResidualForAPiecewiseCalibration() = runTest {
        val cal = FakeKc761.DEFAULT_CALIBRATION.copy(
            factoryVersion = 2, node1 = 300, node2 = 1500,
            gammaLow = Kc761Protocol.Cubic(0.0, 0.0, 1.2, 0.0),
            gammaMiddle = Kc761Protocol.Cubic(0.0, 0.0, 1.5, -90.0),
            gammaHigh = Kc761Protocol.Cubic(0.0, 0.0, 1.6, -240.0),
        )
        val d = Kc761SimulatedDetector(backgroundScope, calibration = cal)
        val c = Kc761Driver().create(d.transport, DriverEnvironment(clock()))
        c.handshake()
        c.execute(DetectorCommand.ReadSpectrum())
        val diag = c.execute(DetectorCommand.ReadDiagnostics())
        val all = diag.sections.flatMap { it.entries }
        assertThat(all.single { it.key == "cal.fit_error" }.value.replace(',', '.').toDouble()).isGreaterThan(0.0)
        assertThat(all.single { it.key == "serial" }.sensitive).isTrue()
        val snap = c.execute(DetectorCommand.ReadSettingsSnapshot)
        assertThat(snap.values["cal.factory_version"]).isEqualTo("2")
    }
}
