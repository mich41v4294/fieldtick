package app.fieldtick.detector.kc761

import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.PeripheralLink
import app.fieldtick.detector.testkit.DetectorConformanceSuite
import app.fieldtick.detector.testkit.LoopbackStreamTransport
import app.fieldtick.detector.testkit.SimulatedDetector
import app.fieldtick.detector.testkit.SimulatedStreamPeer
import app.fieldtick.detector.testkit.StreamPeerLink
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import org.junit.Test
import java.util.UUID
import kotlin.random.Random

/**
 * Wraps [FakeKc761] over [LoopbackStreamTransport] with [LinkProfile.Tcp] ("KC761 LAN", :7601)
 * so [Kc761Connection] is exercised identically over [app.fieldtick.detector.Channel.Stream].
 */
class Kc761TcpSimulatedDetector(
    scope: CoroutineScope,
    cps: Double = 20.0,
    autoUpload: Boolean = true,
    channels: Int = 2048,
    calibration: Kc761Protocol.Calibration = FakeKc761.DEFAULT_CALIBRATION,
) : SimulatedDetector {
    val fake = FakeKc761(scope, cps, autoUpload, channels, Random(9), calibration = calibration)
    private val tcpLink = Kc761Driver().links.filterIsInstance<LinkProfile.Tcp>().single()

    private val peer = object : SimulatedStreamPeer {
        override fun attach(link: StreamPeerLink) {
            fake.attach(object : PeripheralLink {
                // Over TCP there is no ATT MTU limit; report a high MTU so FakeKc761 stays alive.
                override val mtu: Int = 517
                override fun notify(characteristic: UUID, payload: ByteArray) = link.send(payload)
                override fun disconnect(reason: String) = link.disconnect(reason)
            })
        }

        override suspend fun onWrite(data: ByteArray) {
            fake.onWrite(app.fieldtick.detector.NordicUart.RX, data)
        }
    }

    override val transport = LoopbackStreamTransport(
        link = tcpLink,
        peer = peer,
        peerAddress = "192.0.2.76:7601",
        peerName = "KC761 LAN",
    )

    override val advertisement = Advertisement("D7:61:00:00:47:11", "KC761B-4711", listOf(Kc761Protocol.SERVICE), rssi = -64)
    override val trueCps = cps
    override fun dropLink() { transport.drop(); fake.stop() }
    override fun injectGarbage(bytes: ByteArray) = transport.injectGarbage(bytes)
    override fun truncateNextFrame(): Boolean { fake.truncateNext = true; return true }
}

class Kc761TcpConformanceTest : DetectorConformanceSuite() {
    override val driver: DetectorDriver = Kc761Driver()
    override val linkProfile: LinkProfile = driver.links.filterIsInstance<LinkProfile.Tcp>().single()
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope) = Kc761TcpSimulatedDetector(scope)

    @Test
    fun exposesKc761LanTcpProfileOnPort7601() {
        val tcp = driver.links.filterIsInstance<LinkProfile.Tcp>()
        assertThat(tcp).hasSize(1)
        assertThat(tcp.single().name).isEqualTo("KC761 LAN")
        assertThat(tcp.single().defaultPort).isEqualTo(7601)
    }
}
