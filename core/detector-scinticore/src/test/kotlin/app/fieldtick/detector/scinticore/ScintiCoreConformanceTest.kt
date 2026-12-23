package app.fieldtick.detector.scinticore

import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.LoopbackGattTransport
import app.fieldtick.detector.NordicUart
import app.fieldtick.detector.framing.FramerOutput
import app.fieldtick.detector.testkit.DetectorConformanceSuite
import app.fieldtick.detector.testkit.SimulatedDetector
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.random.Random

/**
 * The harness the real ScintiCore driver will keep using: only [FakeScintiCore] changes when the
 * spec arrives. MTU 23 on purpose, so frames span notifications.
 */
class ScintiCoreSimulatedDetector(scope: CoroutineScope, cps: Double = 40.0, mtu: Int = 23) : SimulatedDetector {
    val fake = FakeScintiCore(scope, cps, Random(2))
    override val transport = LoopbackGattTransport((ScintiCoreDriver().links.first() as LinkProfile.BleGatt).gatt, fake, mtu = mtu)
    override val advertisement = Advertisement("D0:00:00:00:00:42", "ScintiCore-42", listOf(NordicUart.SERVICE), rssi = -70)
    override val trueCps = cps
    override fun dropLink() { transport.drop(); fake.stop() }
    override fun injectGarbage(bytes: ByteArray) = transport.inject(bytes)
    override fun truncateNextFrame(): Boolean { fake.truncateNext = true; return true }
}

class ScintiCoreConformanceTest : DetectorConformanceSuite() {
    override val driver: DetectorDriver = ScintiCoreDriver()
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope) = ScintiCoreSimulatedDetector(scope)
}

class ScintiCoreProtocolTest {
    @Test
    fun framesRoundTripThroughTheFramer() {
        val m = ScintiCoreProtocol.Measurement(123, 1000)
        val bytes = ScintiCoreProtocol.encode(ScintiCoreProtocol.T_MEASUREMENT, ScintiCoreProtocol.encodeMeasurement(m)) +
            ScintiCoreProtocol.encode(ScintiCoreProtocol.T_STATUS, ScintiCoreProtocol.encodeStatus(ScintiCoreProtocol.Status(50, -3.5)))
        val framer = ScintiCoreProtocol.newFramer()
        val frames = bytes.toList().chunked(4).flatMap { framer.feed(it.toByteArray()) }.filterIsInstance<FramerOutput.Frame>()
            .map { ScintiCoreProtocol.decode(it.bytes)!! }
        assertThat(ScintiCoreProtocol.parseMeasurement(frames[0].payload)).isEqualTo(m)
        assertThat(ScintiCoreProtocol.parseStatus(frames[1].payload)).isEqualTo(ScintiCoreProtocol.Status(50, -3.5))
        assertThat(ScintiCoreProtocol.parseInfo("a;b".toByteArray())).isNull()
        assertThat(ScintiCoreProtocol.parseMeasurement(ByteArray(6))).isNull() // zero interval
    }

    @Test
    fun pushDeviceWithoutDoseRateIsHonest() = runTest {
        val clock = object : DetectorClock {
            override fun elapsedMs() = testScheduler.currentTime
            override fun wallMs() = testScheduler.currentTime
        }
        val d = ScintiCoreSimulatedDetector(backgroundScope, cps = 100.0)
        val c = ScintiCoreDriver().create(d.transport, DriverEnvironment(clock))
        val h = c.handshake()
        assertThat(h.identity.storageKey).isEqualTo("scinticore:SC-000042")
        assertThat(Capability.DOSE_RATE in h.capabilities).isFalse()
        val ev = mutableListOf<DetectorEvent>()
        val job = backgroundScope.launch { c.events().collect { ev += it } }
        c.execute(DetectorCommand.LocatorBeep)
        advanceTimeBy(30_000); runCurrent()
        job.cancel()
        assertThat(d.fake.beeps).isEqualTo(1)
        val r = ev.filterIsInstance<DetectorEvent.Reading>()
        assertThat(r.size).isAtLeast(25)
        assertThat(r.all { it.doseRateMicroSvH == null && it.counts != null && it.intervalMs == 1000L }).isTrue()
        assertThat(ev.filterIsInstance<DetectorEvent.Status>().first().batteryPct).isEqualTo(83)
    }
}
