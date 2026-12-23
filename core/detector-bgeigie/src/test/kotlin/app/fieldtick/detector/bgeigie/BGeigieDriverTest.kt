package app.fieldtick.detector.bgeigie

import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorTimeoutException
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.LinkDiagnosticKind
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.LoopbackGattTransport
import app.fieldtick.detector.MatchConfidence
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
import kotlin.random.Random

class BGeigieSimulatedDetector(scope: CoroutineScope, cps: Double = 10.0, warmUp: Boolean = false, silent: Boolean = false) : SimulatedDetector {
    val fake = FakeBGeigie(scope, cps, Random(6), warmUp = warmUp, dis = FakeBGeigie.dis("1.0.0"))
    override val transport = LoopbackGattTransport((BGeigieDriver().links.first() as LinkProfile.BleGatt).gatt, fake, mtu = 23)
    override val advertisement = Advertisement("B6:00:00:00:21:08", "BLEbee-v1.0.0", rssi = -66)
    override val trueCps = cps
    init { if (silent) fake.stop() }
    override fun dropLink() { transport.drop(); fake.stop() }
    override fun injectGarbage(bytes: ByteArray) = transport.inject(bytes)
    override fun truncateNextFrame(): Boolean { fake.truncateNext = true; return true }
}

class BGeigieConformanceTest : DetectorConformanceSuite() {
    override val driver: DetectorDriver = BGeigieDriver()
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope) = BGeigieSimulatedDetector(scope)
}

class BGeigieProtocolTest {
    /**
     * Second example of the Safecast bGeigieNanoKit README (a real log line). Its checksum is valid.
     * The README's first example (`…,443.7,A,5,1.28*6D`) is NOT: its XOR is 0x58, so it was edited by
     * hand; [readmeFirstExampleFailsItsChecksum] documents that instead of hiding it.
     */
    private val readmeLog = "\$BNRDD,2108,2013-12-06T13:03:58Z,22,2,115,A,3145.7607,N,03510.1975,E,734.90,V,3,908*64"

    @Test
    fun goldenReadmeLogLine() {
        val s = (BGeigieProtocol.parse(readmeLog) as BGeigieProtocol.Parsed.Ok).sentence
        assertThat(s.header).isEqualTo("BNRDD")
        assertThat(s.model).isEqualTo("bGeigie Nano")
        assertThat(s.deviceId).isEqualTo("2108")
        assertThat(s.cpm).isEqualTo(22)
        assertThat(s.cp5s).isEqualTo(2)
        assertThat(s.total).isEqualTo(115)
        assertThat(s.radiationValid).isTrue()
        assertThat(s.deviceTimeWallMs).isEqualTo(java.time.Instant.parse("2013-12-06T13:03:58Z").toEpochMilli())
        // GPS void ('V') → no position even though coordinates are present
        assertThat(s.gpsValid).isFalse()
        assertThat(s.position).isNull()
    }

    @Test
    fun readmeFirstExampleFailsItsChecksum() {
        val line = "\$BNRDD,300,2012-12-16T17:58:31Z,30,1,116,A,4618.9612,N,00658.4831,E,443.7,A,5,1.28*6D"
        assertThat(BGeigieProtocol.parse(line)).isEqualTo(BGeigieProtocol.Parsed.Bad("checksum mismatch"))
        // With the correct checksum the same fields decode, including the position.
        val fixed = BGeigieProtocol.withChecksum(line.substring(1, line.indexOf('*')))
        assertThat(fixed.takeLast(2)).isEqualTo("58")
        val p = (BGeigieProtocol.parse(fixed) as BGeigieProtocol.Parsed.Ok).sentence.position!!
        assertThat(p.latitude).isWithin(1e-6).of(46 + 18.9612 / 60)
        assertThat(p.longitude).isWithin(1e-6).of(6 + 58.4831 / 60)
        assertThat(p.altitudeM).isEqualTo(443.7)
        assertThat(p.satellites).isEqualTo(5)
        assertThat(p.hdop).isEqualTo(1.28)
    }

    @Test
    fun southernAndWesternHemispheresAreNegative() {
        val body = "BNRDD,7,2026-01-01T00:00:00Z,40,3,1000,A,3352.0000,S,07037.5000,W,500.0,A,8,0.9"
        val p = (BGeigieProtocol.parse(BGeigieProtocol.withChecksum(body)) as BGeigieProtocol.Parsed.Ok).sentence.position!!
        assertThat(p.latitude).isWithin(1e-9).of(-(33 + 52.0 / 60))
        assertThat(p.longitude).isWithin(1e-9).of(-(70 + 37.5 / 60))
    }

    @Test
    fun malformedSentencesAreRejected() {
        fun bad(body: String) = BGeigieProtocol.parse(BGeigieProtocol.withChecksum(body)) is BGeigieProtocol.Parsed.Bad
        assertThat(bad("BNRDD,7,2026-01-01T00:00:00Z,40,3,1000,A,3352.0,S,07037.5,W,500.0,A,8")).isTrue() // 14 fields
        assertThat(bad("GPGGA,7,2026-01-01T00:00:00Z,40,3,1000,A,3352.0,S,07037.5,W,500.0,A,8,1")).isTrue()
        assertThat(bad("BNRDD,7,2026-01-01T00:00:00Z,-4,3,1000,A,3352.0,S,07037.5,W,500.0,A,8,1")).isTrue()
        assertThat(bad("BNRDD,7,2026-01-01T00:00:00Z,40,3,1000,X,3352.0,S,07037.5,W,500.0,A,8,1")).isTrue()
        assertThat(BGeigieProtocol.parse("BNRDD,7*00")).isInstanceOf(BGeigieProtocol.Parsed.Bad::class.java)
        // GPS valid but coordinates garbage → reading kept, position dropped
        val s = BGeigieProtocol.parse(BGeigieProtocol.withChecksum("BNXRDD,7,bad-time,40,3,1000,A,,N,,E,,A,0,99"))
        s as BGeigieProtocol.Parsed.Ok
        assertThat(s.sentence.position).isNull()
        assertThat(s.sentence.deviceTimeWallMs).isNull()
        assertThat(s.sentence.model).isEqualTo("bGeigie NX")
    }

    @Test
    fun framerReassemblesTwentyByteSegmentsWithOrWithoutLineEnds() {
        val a = BGeigieProtocol.withChecksum("BNRDD,1,2026-01-01T00:00:00Z,30,2,10,A,5004.5300,N,01426.2680,E,235.0,A,7,1.1")
        val b = BGeigieProtocol.withChecksum("BNRDD,1,2026-01-01T00:00:05Z,31,3,13,A,5004.5300,N,01426.2680,E,235.0,A,7,1.1")
        // no line end between them, CRLF after the second, a comment line in front
        val stream = ("# NEW LOG\r\n" + a + b + "\r\n").toByteArray()
        val framer = BGeigieProtocol.newFramer()
        val out = stream.toList().chunked(20).flatMap { framer.feed(it.toByteArray()) }
        assertThat(out.filterIsInstance<FramerOutput.Frame>().map { String(it.bytes) }).containsExactly(a, b).inOrder()
        assertThat(out.filterIsInstance<FramerOutput.Discarded>().map { String(it.bytes) }).containsExactly("#NEWLOG")
        // one byte at a time, and a coalesced burst, give the same
        val f2 = BGeigieProtocol.newFramer()
        assertThat(stream.flatMap { f2.feed(byteArrayOf(it)) }.filterIsInstance<FramerOutput.Frame>()).hasSize(2)
    }

    @Test
    fun aLostSegmentDropsOnlyThatSentence() {
        val a = BGeigieProtocol.withChecksum("BNRDD,1,2026-01-01T00:00:00Z,30,2,10,A,5004.5300,N,01426.2680,E,235.0,A,7,1.1")
        val framer = BGeigieProtocol.newFramer()
        val out = framer.feed((a.substring(0, 40) + "\r\n" + a + "\r\n").toByteArray())
        assertThat(out.filterIsInstance<FramerOutput.Frame>().map { String(it.bytes) }).containsExactly(a)
        assertThat(out.filterIsInstance<FramerOutput.Discarded>()).hasSize(1)
        // a lost segment without a line end: the next '$' abandons the partial sentence
        val out2 = framer.feed((a.substring(0, 40) + a.substring(60) + a).toByteArray())
        assertThat(out2.filterIsInstance<FramerOutput.Frame>().map { String(it.bytes) }).hasSize(2)
        assertThat(out2.filterIsInstance<FramerOutput.Frame>().map { BGeigieProtocol.parse(String(it.bytes)) }
            .count { it is BGeigieProtocol.Parsed.Ok }).isEqualTo(1)
    }

    @Test
    fun matcher() {
        val m = BGeigieDriver().matcher
        assertThat(m.match(Advertisement("x", "BLEbee-v1.0.0"))).isEqualTo(MatchConfidence.NAME)
        assertThat(m.match(Advertisement("x", "bGeigie2108", listOf(BGeigieProtocol.SERVICE)))).isEqualTo(MatchConfidence.NAME_AND_SERVICE)
        assertThat(m.match(Advertisement("x", "bGeigieBLE"))).isEqualTo(MatchConfidence.NAME)
        assertThat(m.match(Advertisement("x", "Geiger"))).isEqualTo(MatchConfidence.NONE)
    }
}

class BGeigieConnectionTest {
    private fun TestScope.clock() = object : DetectorClock {
        override fun elapsedMs() = testScheduler.currentTime
        override fun wallMs() = testScheduler.currentTime
    }

    @Test
    fun identityFromTheFirstSentenceAndHonestReadings() = runTest {
        val d = BGeigieSimulatedDetector(backgroundScope, cps = 6.0)
        val c = BGeigieDriver().create(d.transport, DriverEnvironment(clock()))
        val h = c.handshake()
        assertThat(h.identity.serial).isEqualTo("2108")
        assertThat(h.identity.storageKey).isEqualTo("bgeigie:2108")
        assertThat(h.identity.model).isEqualTo("bGeigie Nano")
        assertThat(h.identity.applicationFirmware?.version).isEqualTo("1.0.0")
        assertThat(Capability.DOSE_RATE in h.capabilities).isFalse() // derived by the app from 334 CPM per µSv/h
        assertThat(h.profile.cpsPerMicroSvH).isWithin(1e-9).of(334.0 / 60)
        val ev = mutableListOf<DetectorEvent>()
        val job = backgroundScope.launch { c.events().collect { ev += it } }
        d.fake.corruptNext = true
        advanceTimeBy(60_500); runCurrent()
        job.cancel()
        val r = ev.filterIsInstance<DetectorEvent.Reading>()
        assertThat(r.size).isAtLeast(10)
        assertThat(r.all { it.doseRateMicroSvH == null && it.intervalMs == 5000L && it.deviceFiltered && it.position != null }).isTrue()
        assertThat(r.last().position!!.latitude).isWithin(1e-3).of(50.0755)
        assertThat(ev.filterIsInstance<DetectorEvent.LinkDiagnostic>().any { "checksum" in it.message }).isTrue()
        assertThat(d.transport.writes).isEmpty()
    }

    @Test
    fun voidCountsAreSkippedAndVoidGpsDropsOnlyThePosition() = runTest {
        val d = BGeigieSimulatedDetector(backgroundScope, cps = 6.0, warmUp = true)
        d.fake.gpsFix = false
        val c = BGeigieDriver().create(d.transport, DriverEnvironment(clock()))
        c.handshake()
        val ev = mutableListOf<DetectorEvent>()
        val job = backgroundScope.launch { c.events().collect { ev += it } }
        advanceTimeBy(90_500); runCurrent()
        job.cancel()
        val voids = ev.filterIsInstance<DetectorEvent.LinkDiagnostic>().count { it.kind == LinkDiagnosticKind.INFO && "void" in it.message }
        assertThat(voids).isEqualTo(11) // the first 11 sentences have less than a minute of history
        val r = ev.filterIsInstance<DetectorEvent.Reading>()
        assertThat(r).isNotEmpty()
        assertThat(r.all { it.position == null }).isTrue()
    }

    @Test
    fun silentDeviceTimesOutInsteadOfInventingASerial() = runTest {
        val d = BGeigieSimulatedDetector(backgroundScope, silent = true)
        val e = runCatching { BGeigieDriver().create(d.transport, DriverEnvironment(clock())).handshake() }.exceptionOrNull()
        assertThat(e).isInstanceOf(DetectorTimeoutException::class.java)
    }
}
