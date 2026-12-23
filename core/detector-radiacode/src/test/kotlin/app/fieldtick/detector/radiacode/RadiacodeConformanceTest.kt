package app.fieldtick.detector.radiacode

import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.LoopbackGattTransport
import app.fieldtick.detector.testkit.DetectorConformanceSuite
import app.fieldtick.detector.testkit.SimulatedDetector
import app.fieldtick.protocol.RadiacodeGatt
import app.fieldtick.protocol.sim.Scenarios
import app.fieldtick.protocol.sim.SimulatedRadiacode
import kotlinx.coroutines.CoroutineScope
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

class RadiacodeConformanceTest : DetectorConformanceSuite() {
    override val driver: DetectorDriver = RadiacodeDriver()
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope) = RadiacodeSimulatedDetector(clock)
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
