package app.fieldtick.detector.scinticore

import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.LoopbackGattTransport
import app.fieldtick.detector.testkit.DetectorConformanceSuite
import app.fieldtick.detector.testkit.LoopbackStreamTransport
import app.fieldtick.detector.testkit.SimulatedDetector
import kotlinx.coroutines.CoroutineScope
import kotlin.random.Random

/**
 * Conformance of the real ScintiCore driver against the simulated WIM BLE peripheral
 * ([ScintiCoreWimSimulator]) at the recommended MTU 512.
 */
class ScintiCoreSimulatedDetector(scope: CoroutineScope, cps: Double = 40.0, mtu: Int = 512) : SimulatedDetector {
    val fake = ScintiCoreWimSimulator(scope, cps, Random(2))
    private val loop = LoopbackGattTransport(ScintiCoreWim.profile(), fake, mtu = mtu, peerAddress = "D0:00:00:00:00:42")
    override val transport: DetectorTransport = loop
    override val advertisement = Advertisement("D0:00:00:00:00:42", "ScintiCore", listOf(ScintiCoreWim.SERVICE), rssi = -70)
    override val trueCps = cps
    override fun dropLink() {
        loop.drop()
        fake.stop()
    }

    override fun injectGarbage(bytes: ByteArray) = loop.inject(bytes)
    override fun truncateNextFrame(): Boolean {
        fake.truncateNextTelemetry = true
        return true
    }
}

class ScintiCoreConformanceTest : DetectorConformanceSuite() {
    override val driver: DetectorDriver = ScintiCoreDriver()
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope) = ScintiCoreSimulatedDetector(scope)
}

/**
 * Conformance of the same driver in DPU serial mode: the binary `$CMD` protocol over a loopback
 * USB-serial link talking to [FakeScintiCoreDpu]. No BLE scan matching applies (generic serial
 * adapters are never auto-claimed), hence [discoveredByBleScan] = false.
 */
class ScintiCoreSerialSimulatedDetector(scope: CoroutineScope, cps: Double = 40.0) : SimulatedDetector {
    val fake = FakeScintiCoreDpu(cps, Random(3))
    private val loop = LoopbackStreamTransport(ScintiCoreDriver.DPU_SERIAL_PROFILE, fake, peerAddress = "/dev/ttyUSB-ScintiCore")
    override val transport: DetectorTransport = loop
    override val advertisement: Advertisement? = null // a USB serial endpoint, not a BLE advertisement
    override val trueCps = cps
    override fun dropLink() = loop.drop()
    override fun injectGarbage(bytes: ByteArray) = loop.injectGarbage(bytes)
    override fun truncateNextFrame(): Boolean {
        fake.truncateNextResponse = true
        return true
    }
}

class ScintiCoreSerialConformanceTest : DetectorConformanceSuite() {
    override val driver: DetectorDriver = ScintiCoreDriver()
    override val discoveredByBleScan: Boolean = false
    override val linkProfile: LinkProfile get() = ScintiCoreDriver.DPU_SERIAL_PROFILE
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope) = ScintiCoreSerialSimulatedDetector(scope)
}