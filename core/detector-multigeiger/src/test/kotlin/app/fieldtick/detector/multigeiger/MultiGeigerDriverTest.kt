package app.fieldtick.detector.multigeiger

import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.GattProfile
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

class MultiGeigerSimulatedDetector(scope: CoroutineScope, cps: Double = 25.0, tube: Int = 3, peerName: String? = "ESP32-7654321") : SimulatedDetector {
    val fake = FakeMultiGeiger(scope, cps, tube, Random(10))
    override val transport = LoopbackGattTransport((MultiGeigerDriver().links.first() as LinkProfile.BleGatt).gatt, fake, mtu = 23, peerName = peerName, peerAddress = "24:0A:C4:00:00:01")
    override val advertisement = Advertisement("24:0A:C4:00:00:01", "ESP32-7654321", listOf(GattProfile.uuid16(0x180D)), rssi = -70)
    override val trueCps = cps
    override fun dropLink() { transport.drop(); fake.stop() }
    override fun injectGarbage(bytes: ByteArray) = transport.inject(bytes)
    override fun truncateNextFrame(): Boolean { fake.truncateNext = true; return true }
}

class MultiGeigerConformanceTest : DetectorConformanceSuite() {
    override val driver: DetectorDriver = MultiGeigerDriver()
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope) = MultiGeigerSimulatedDetector(scope)
}

class MultiGeigerTest {
    private fun TestScope.clock() = object : DetectorClock {
        override fun elapsedMs() = testScheduler.currentTime
        override fun wallMs() = testScheduler.currentTime
    }

    @Test
    fun parsesTheDocumentedHeartRateLayout() {
        // flags 0x09 (16-bit value + energy expended), CPM 0x0258 = 600, counter 0x0102
        val m = MultiGeigerProtocol.parseMeasurement(byteArrayOf(0x09, 0x58, 0x02, 0x02, 0x01))!!
        assertThat(m.cpm).isEqualTo(600)
        assertThat(m.counter).isEqualTo(0x0102)
        // a plain 8-bit heart-rate value also parses (standard layout)
        assertThat(MultiGeigerProtocol.parseMeasurement(byteArrayOf(0x00, 42))).isEqualTo(MultiGeigerProtocol.Measurement(42, null))
        assertThat(MultiGeigerProtocol.parseMeasurement(byteArrayOf(0x09, 0x58))).isNull()
        assertThat(MultiGeigerProtocol.parseMeasurement(byteArrayOf(0x09, 1, 2, 3, 4, 5))).isNull()
        assertThat(MultiGeigerProtocol.parseMeasurement(ByteArray(0))).isNull()
    }

    @Test
    fun tubeTableIsTheFirmwaresIndexNotTheTubeNumber() {
        assertThat(MultiGeigerProtocol.tube(1).name).isEqualTo("SBM-20")
        assertThat(MultiGeigerProtocol.tube(3).cpsPerMicroSvH).isEqualTo(12.2792)
        assertThat(MultiGeigerProtocol.tube(20)).isEqualTo(MultiGeigerProtocol.UNKNOWN_TUBE)
        assertThat(MultiGeigerProtocol.tube(0).source).contains("ESTIMATED")
        assertThat(MultiGeigerProtocol.tube(null).cpsPerMicroSvH).isEqualTo(12.2792) // unread → firmware default Si22G
        assertThat(MultiGeigerProtocol.tube(null).source).contains("ESTIMATED")
    }

    @Test
    fun matcherNeedsNameAndHeartRateServiceTogether() {
        val m = MultiGeigerDriver().matcher
        val hr = listOf(GattProfile.uuid16(0x180D))
        assertThat(m.match(Advertisement("x", "ESP32-7654321", hr))).isEqualTo(MatchConfidence.NAME_AND_SERVICE)
        assertThat(m.match(Advertisement("x", "ESP32-7654321"))).isEqualTo(MatchConfidence.NONE)
        assertThat(m.match(Advertisement("x", "Polar H10 1234", hr))).isEqualTo(MatchConfidence.NONE)
        assertThat(m.match(Advertisement("x", "ESP32-UART", hr))).isEqualTo(MatchConfidence.NONE)
    }

    @Test
    fun identityTubeAndMissedUpdates() = runTest {
        val d = MultiGeigerSimulatedDetector(backgroundScope, cps = 25.0, tube = 1)
        val c = MultiGeigerDriver().create(d.transport, DriverEnvironment(clock()))
        val h = c.handshake()
        assertThat(h.identity.serial).isEqualTo("7654321")
        assertThat(h.identity.model).isEqualTo("MultiGeiger (SBM-20)")
        assertThat(h.profile.cpsPerMicroSvH).isEqualTo(2.47)
        assertThat(Capability.DOSE_RATE in h.capabilities).isFalse()
        val ev = mutableListOf<DetectorEvent>()
        val job = backgroundScope.launch { c.events().collect { ev += it } }
        advanceTimeBy(9_000); runCurrent()
        d.fake.skipNext = 2
        advanceTimeBy(30_000); runCurrent()
        job.cancel()
        assertThat(ev.filterIsInstance<DetectorEvent.LinkDiagnostic>().any { "2 update(s) missed" in it.message }).isTrue()
        val r = ev.filterIsInstance<DetectorEvent.Reading>()
        assertThat(r.size).isAtLeast(6)
        assertThat(r.map { it.cps!! }.sorted()[r.size / 2]).isWithin(10.0).of(25.0)
        assertThat(d.transport.writes).isEmpty()
    }

    @Test
    fun withoutChipIdTheAddressIsTheSerial() = runTest {
        val d = MultiGeigerSimulatedDetector(backgroundScope, peerName = null)
        val h = MultiGeigerDriver().create(d.transport, DriverEnvironment(clock())).handshake()
        assertThat(h.identity.serial).isEqualTo("BLE-24:0A:C4:00:00:01")
    }
}
