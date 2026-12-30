package app.fieldtick.detector.atom

import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DetectorSensorKind
import app.fieldtick.detector.DetectorProtocolException
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.LoopbackGattTransport
import app.fieldtick.detector.MatchConfidence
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

class AtomSimulatedDetector(
    scope: CoroutineScope,
    model: AtomProtocol.Model = AtomProtocol.ATOM_FAST,
    cps: Double = 13.0,
    dis: Map<java.util.UUID, String>? = null,
    peerAddress: String? = null,
    peerName: String? = null,
) : SimulatedDetector {
    val fake = if (dis == null) FakeAtom(scope, model, cps, Random(4)) else FakeAtom(scope, model, cps, Random(4), dis)
    override val transport = LoopbackGattTransport((AtomDriver().links.first() as LinkProfile.BleGatt).gatt, fake, mtu = 23, peerAddress = peerAddress, peerName = peerName)
    override val advertisement = Advertisement("C4:00:00:00:00:01", "AtomFast 4711", rssi = -60)
    override val trueCps = cps
    override fun dropLink() { transport.drop(); fake.stop() }
    override fun injectGarbage(bytes: ByteArray) = transport.inject(bytes)
    override fun truncateNextFrame(): Boolean { fake.truncateNext = true; return true }
}

class AtomConformanceTest : DetectorConformanceSuite() {
    override val driver: DetectorDriver = AtomDriver()
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope) = AtomSimulatedDetector(scope)
}

class AtomProtocolTest {
    private fun hex(s: String) = s.split(' ').map { it.toInt(16).toByte() }.toByteArray()

    /** Live capture published in VibeEngineering-LLC/atomfast-esp32 (MIT), references/atomfast-onair-protocol.md §4. */
    @Test
    fun goldenFrameFromALiveAtomFast() {
        val f = (AtomProtocol.parse(hex("00 EE EE E1 3C 07 7A BA 3D 26 00 40 19")) as AtomProtocol.Parsed.Ok).frame
        assertThat(f.flags).isEqualTo(0)
        assertThat(f.doseMilliSv).isWithin(1e-6).of(0.027580)
        assertThat(f.doseRateMicroSvH).isWithin(1e-5).of(0.09105)
        assertThat(f.pulses).isEqualTo(38)
        assertThat(f.indicativeCps).isEqualTo(19.0)
        assertThat(f.batteryPct).isEqualTo(64)
        assertThat(f.temperatureC).isEqualTo(25)
        assertThat(f.accumulatedDoseMicroSv).isWithin(1e-3).of(27.58)
    }

    @Test
    fun roundTripAndNegativeTemperature() {
        val f = AtomProtocol.Frame(8, 1.5, 0.12, 500, 100, -12)
        val back = (AtomProtocol.parse(AtomProtocol.encode(f)) as AtomProtocol.Parsed.Ok).frame
        assertThat(back.temperatureC).isEqualTo(-12)
        assertThat(back.pulses).isEqualTo(500)
        assertThat(back.batteryPct).isEqualTo(100)
        assertThat(back.flags).isEqualTo(8)
    }

    @Test
    fun batteryAbove100IsIgnoredButTheFrameIsKept() {
        val f = AtomProtocol.Frame(0, 0.1, 0.1, 10, null, 20)
        val back = (AtomProtocol.parse(AtomProtocol.encode(f, rawBattery = 0xC8)) as AtomProtocol.Parsed.Ok).frame
        assertThat(back.batteryPct).isNull()
        assertThat(back.doseRateMicroSvH).isWithin(1e-6).of(0.1)
    }

    @Test
    fun implausibleFramesAreRejected() {
        fun bad(f: AtomProtocol.Frame) = AtomProtocol.parse(AtomProtocol.encode(f)) is AtomProtocol.Parsed.Bad
        assertThat(bad(AtomProtocol.Frame(0, 0.1, 1000.0, 1, 50, 20))).isTrue()
        assertThat(bad(AtomProtocol.Frame(0, 0.1, -0.1, 1, 50, 20))).isTrue()
        assertThat(bad(AtomProtocol.Frame(0, -1.0, 0.1, 1, 50, 20))).isTrue()
        assertThat(bad(AtomProtocol.Frame(0, 0.1, Double.NaN, 1, 50, 20))).isTrue()
        assertThat(AtomProtocol.parse(ByteArray(12))).isInstanceOf(AtomProtocol.Parsed.Bad::class.java)
    }

    @Test
    fun longerFramesAndOddTemperaturesAreKeptLikeTheVendorParserDoes() {
        val f = AtomProtocol.Frame(0, 0.1, 0.25, 7, 80, 22)
        val long = AtomProtocol.encode(f) + byteArrayOf(0x55, 0x66)
        val back = (AtomProtocol.parse(long) as AtomProtocol.Parsed.Ok).frame
        assertThat(back.doseRateMicroSvH).isWithin(1e-6).of(0.25)
        assertThat(back.temperatureC).isEqualTo(22)
        val hot = (AtomProtocol.parse(AtomProtocol.encode(f, rawTemperature = 100)) as AtomProtocol.Parsed.Ok).frame
        assertThat(hot.temperatureC).isNull()
        assertThat(hot.doseRateMicroSvH).isWithin(1e-6).of(0.25)
    }

    @Test
    fun modelsAreRecognisedFromDisOrName() {
        assertThat(AtomProtocol.modelFrom(null, "AtomFast Plus2")).isEqualTo(AtomProtocol.ATOM_FAST)
        assertThat(AtomProtocol.modelFrom("Atom Swift", null)).isEqualTo(AtomProtocol.ATOM_SWIFT)
        assertThat(AtomProtocol.modelFrom("", "ATOM-TAG 12")).isEqualTo(AtomProtocol.ATOM_TAG)
        assertThat(AtomProtocol.modelFrom(null, null)).isEqualTo(AtomProtocol.UNKNOWN)
    }

    @Test
    fun sensorKindFollowsTheModel() {
        fun kind(model: String, dis: String? = null) = AtomDriver().sensorKindFor(
            DetectorIdentity("atom", "KB Radar", model, "s1", emptyList(), storageKey = "atom:s1", extra = listOfNotNull(dis?.let { "dis.model" to it }).toMap()),
        )
        assertThat(kind(AtomProtocol.ATOM_FAST.name)).isEqualTo(DetectorSensorKind.SCINTILLATOR)
        assertThat(kind(AtomProtocol.ATOM_SWIFT.name)).isEqualTo(DetectorSensorKind.SCINTILLATOR)
        assertThat(kind(AtomProtocol.ATOM_TAG.name)).isEqualTo(DetectorSensorKind.GEIGER)
        assertThat(kind(AtomProtocol.UNKNOWN.name)).isEqualTo(DetectorSensorKind.UNKNOWN)
        assertThat(kind("Atom", dis = "AtomTag")).isEqualTo(DetectorSensorKind.GEIGER)
        assertThat(AtomDriver().sensorKind).isEqualTo(DetectorSensorKind.UNKNOWN)
    }

    @Test
    fun matcherNeedsTheNameOrTheVendorService() {
        val m = AtomDriver().matcher
        assertThat(m.match(Advertisement("x", "AtomSwift"))).isEqualTo(MatchConfidence.NAME)
        assertThat(m.match(Advertisement("x", null, listOf(AtomProtocol.SERVICE)))).isEqualTo(MatchConfidence.SERVICE_UUID)
        assertThat(m.match(Advertisement("x", "Atom Tag", listOf(AtomProtocol.SERVICE)))).isEqualTo(MatchConfidence.NAME_AND_SERVICE)
        assertThat(m.match(Advertisement("x", "Atomizer"))).isEqualTo(MatchConfidence.NONE)
    }
}

class AtomConnectionTest {
    private fun TestScope.clock() = object : DetectorClock {
        override fun elapsedMs() = testScheduler.currentTime
        override fun wallMs() = testScheduler.currentTime
    }

    @Test
    fun streamsDeviceDoseRateStatusAndNeverWrites() = runTest {
        val d = AtomSimulatedDetector(backgroundScope)
        val c = AtomDriver().create(d.transport, DriverEnvironment(clock()))
        val h = c.handshake()
        assertThat(h.identity.storageKey).isEqualTo("atom:AF-004711")
        assertThat(h.identity.model).isEqualTo("AtomFast")
        assertThat(h.identity.applicationFirmware?.version).isEqualTo("2.13")
        assertThat(h.profile.cpsPerMicroSvH).isEqualTo(130.0)
        assertThat(Capability.INTERVAL_COUNTS in h.capabilities).isFalse()
        assertThat(Capability.SOUND_CONTROL in h.capabilities).isFalse()
        val ev = mutableListOf<DetectorEvent>()
        val job = backgroundScope.launch { c.events().collect { ev += it } }
        advanceTimeBy(20_500); runCurrent()
        job.cancel()
        val r = ev.filterIsInstance<DetectorEvent.Reading>()
        assertThat(r).hasSize(10)
        assertThat(r.all { it.doseRateMicroSvH != null && it.counts == null }).isTrue()
        val st = ev.filterIsInstance<DetectorEvent.Status>()
        assertThat(st.first().batteryPct).isEqualTo(64)
        assertThat(st.first().accumulatedDoseMicroSv!!).isGreaterThan(27.0)
        assertThat(d.fake.writes).isEqualTo(0)
        assertThat(d.transport.writes).isEmpty()
    }

    @Test
    fun withoutDisTheBleAddressIsTheSerialAndTheNameGivesTheModel() = runTest {
        val d = AtomSimulatedDetector(backgroundScope, AtomProtocol.ATOM_TAG, cps = 0.5, dis = emptyMap(), peerAddress = "c4:aa:bb:cc:dd:ee", peerName = "AtomTag")
        val h = AtomDriver().create(d.transport, DriverEnvironment(clock())).handshake()
        assertThat(h.identity.serial).isEqualTo("BLE-C4:AA:BB:CC:DD:EE")
        assertThat(h.identity.model).isEqualTo("AtomTag")
        assertThat(h.identity.applicationFirmware?.version).isEqualTo("unknown")
        assertThat(h.profile.source).contains("ESTIMATED")
    }

    @Test
    fun noSerialAndNoAddressFailsInsteadOfSharingAStorageKey() = runTest {
        val d = AtomSimulatedDetector(backgroundScope, dis = emptyMap())
        val e = runCatching { AtomDriver().create(d.transport, DriverEnvironment(clock())).handshake() }.exceptionOrNull()
        assertThat(e).isInstanceOf(DetectorProtocolException::class.java)
    }

    @Test
    fun batteryByteAbove100NeverReachesStatus() = runTest {
        val d = AtomSimulatedDetector(backgroundScope)
        d.fake.rawBattery = 0xFF
        val c = AtomDriver().create(d.transport, DriverEnvironment(clock()))
        c.handshake()
        val ev = mutableListOf<DetectorEvent>()
        val job = backgroundScope.launch { c.events().collect { ev += it } }
        advanceTimeBy(6_500); runCurrent()
        job.cancel()
        assertThat(ev.filterIsInstance<DetectorEvent.Reading>()).hasSize(3)
        assertThat(ev.filterIsInstance<DetectorEvent.Status>().all { it.batteryPct == null }).isTrue()
    }
}
