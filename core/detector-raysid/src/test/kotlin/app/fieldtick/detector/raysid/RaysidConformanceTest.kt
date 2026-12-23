package app.fieldtick.detector.raysid

import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.LoopbackGattTransport
import app.fieldtick.detector.testkit.DetectorConformanceSuite
import app.fieldtick.detector.testkit.SimulatedDetector
import kotlinx.coroutines.CoroutineScope
import java.util.UUID
import kotlin.random.Random

/** [FakeRaysid] behind a loopback link with the driver's real GATT profile. */
class RaysidSimulatedDetector(
    scope: CoroutineScope,
    cps: Double = 60.0,
    mtu: Int = 23,
    deviceInformation: Map<UUID, String> = FakeRaysid.DEFAULT_DIS,
    gapName: String? = "Raysid 01234",
    spectrumDivisor: Int = 1,
    seed: Int = 2,
    delimiter: Int? = 0x10,
    range: RaysidProtocol.EnergyRange = RaysidProtocol.EnergyRange.LOW,
    linkTimeoutMs: Long? = null,
) : SimulatedDetector {
    val fake = FakeRaysid(scope, cps, Random(seed), deviceInformation, gapName, spectrumDivisor, delimiter, range, linkTimeoutMs = linkTimeoutMs)
    override val transport = LoopbackGattTransport((RaysidDriver().links.first() as LinkProfile.BleGatt).gatt, fake, mtu = mtu)

    init { fake.onLinkTimeout = { transport.drop("no ping for $linkTimeoutMs ms") } }
    override val advertisement = Advertisement("C0:00:00:00:12:34", "Raysid 01234", listOf(RaysidProtocol.SERVICE), rssi = -66)
    override val trueCps = cps
    override fun dropLink() { transport.drop(); fake.stop() }
    override fun injectGarbage(bytes: ByteArray) = transport.inject(bytes)
    override fun truncateNextFrame(): Boolean { fake.truncateNext = true; return true }
}

/** MTU 23: every frame spans several notifications (the real link, per raysid-app's log); delimiter 0x10. */
class RaysidConformanceTest : DetectorConformanceSuite() {
    override val driver: DetectorDriver = RaysidDriver()
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope) = RaysidSimulatedDetector(scope)
}

/** A larger negotiated MTU: notifications carry several frames; firmware without a delimiter. */
class RaysidConformanceMtu185Test : DetectorConformanceSuite() {
    override val driver: DetectorDriver = RaysidDriver()
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope) = RaysidSimulatedDetector(scope, cps = 400.0, mtu = 185, seed = 7, delimiter = null)
}

/** The user opted in to experimental features: accumulated dose, version frame, raw reads. */
class RaysidConformanceExperimentalTest : DetectorConformanceSuite() {
    override val driver: DetectorDriver = RaysidDriver()
    override val experimentalFeatures = true
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope) =
        RaysidSimulatedDetector(scope, cps = 90.0, seed = 5, delimiter = 0x84, range = RaysidProtocol.EnergyRange.HIGH)
}

/** No Device Information and no readable GAP name: identity falls back to "unknown". */
class RaysidConformanceNoDisTest : DetectorConformanceSuite() {
    override val driver: DetectorDriver = RaysidDriver()
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope) =
        RaysidSimulatedDetector(scope, cps = 15.0, deviceInformation = emptyMap(), gapName = null, seed = 11)
}
