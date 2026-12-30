package app.fieldtick.session

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.detector.BaseDetectorConnection
import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorConnection
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorProfile
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.HandshakeResult
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.SimulatedDetectorDriver
import app.fieldtick.detector.TransportEvent
import app.fieldtick.detector.UsbId
import app.fieldtick.detector.testkit.LoopbackStreamTransport
import app.fieldtick.detector.testkit.SimulatedStreamPeer
import app.fieldtick.detector.testkit.StreamPeerLink
import app.fieldtick.engine.SurveyClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DeviceSessionReconnectPolicyTest {

    @Test
    fun reconnectPolicyMatchesLinkType() {
        val ble = Target.Ble("AA:BB", "RC-110")
        assertThat(reconnectPolicyFor(ble, null)).isInstanceOf(LinkReconnectPolicy.BleCdm::class.java)
        assertThat(
            reconnectPolicyFor(ble, LinkProfile.UsbSerial("usb", listOf(UsbId(0x0483, 0x5740, UsbId.CLASS_CDC_COMM)), 115200))
        ).isEqualTo(LinkReconnectPolicy.UsbAttachWait)
        assertThat(
            reconnectPolicyFor(ble, LinkProfile.UsbBulk("bulk", listOf(UsbId(0x0483, 0xF123, UsbId.CLASS_VENDOR)), 0, 0x01, 0x81))
        ).isEqualTo(LinkReconnectPolicy.UsbAttachWait)
        val spp = reconnectPolicyFor(ble, LinkProfile.BtSpp("spp")) as LinkReconnectPolicy.SppBackoff
        assertThat(spp.minBackoffMs).isEqualTo(2_000L)
        assertThat(spp.maxBackoffMs).isEqualTo(30_000L)
        assertThat(reconnectPolicyFor(ble, LinkProfile.Tcp("tcp", 7601))).isInstanceOf(LinkReconnectPolicy.LanPauseOnLoss::class.java)
        assertThat(reconnectPolicyFor(ble, LinkProfile.HttpPoll("http", "/j", 20_000))).isInstanceOf(LinkReconnectPolicy.LanPauseOnLoss::class.java)
        assertThat(reconnectPolicyFor(ble, LinkProfile.AudioInput("audio"))).isInstanceOf(LinkReconnectPolicy.AudioBackoff::class.java)
        assertThat(reconnectPolicyFor(Target.Audio(1, "usb-headset:1", "adapter"), null)).isInstanceOf(LinkReconnectPolicy.AudioBackoff::class.java)
        assertThat(reconnectPolicyFor(Target.Simulator, null)).isInstanceOf(LinkReconnectPolicy.Simulator::class.java)
    }

    @Test
    fun blockedWhileLockedDetachedAndPermissionLostMapToProblemsWithoutFastRetry() = runTest {
        val cases = listOf<Pair<(LoopbackStreamTransport) -> Unit, (LinkProblem?) -> Boolean>>(
            { t: LoopbackStreamTransport -> t.blockedWhileLocked("unlock phone") } to { p: LinkProblem? -> p is LinkProblem.UnlockRequired },
            { t: LoopbackStreamTransport -> t.detach("cable unplugged") } to { p: LinkProblem? -> p is LinkProblem.Detached },
            { t: LoopbackStreamTransport -> t.permissionLost("denied") } to { p: LinkProblem? -> p is LinkProblem.PermissionDenied && p.link == LinkKind.USB },
        )
        val usbLink = LinkProfile.UsbSerial("usb", listOf(UsbId(0x0483, 0x5740, UsbId.CLASS_CDC_COMM)), 115200)
        for ((trigger, check) in cases) {
            var created = 0
            lateinit var lastTransport: LoopbackStreamTransport
            val driver = object : SimulatedDetectorDriver {
                override val id = "usb-sim"
                override val displayName = "USB Sim"
                override val vendor = "Test"
                override val sensorKind = app.fieldtick.detector.DetectorSensorKind.UNKNOWN
                override val links = listOf(usbLink)
                override fun newSimulatorTransport(scope: CoroutineScope): DetectorTransport {
                    created++
                    return LoopbackStreamTransport(usbLink, object : SimulatedStreamPeer {
                        override fun attach(link: StreamPeerLink) {}
                    }).also { lastTransport = it }
                }
                override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection =
                    object : BaseDetectorConnection(id, env) {
                        private val ch = Channel<DetectorEvent>(Channel.UNLIMITED)
                        init {
                            transport.setLinkListener { ev ->
                                if (ev is TransportEvent.Disconnected ||
                                    ev is TransportEvent.Detached ||
                                    ev is TransportEvent.PermissionLost ||
                                    ev is TransportEvent.BlockedWhileLocked
                                ) {
                                    abort(ev.toString())
                                }
                            }
                        }
                        override fun onAbort(reason: String) { ch.close(DetectorLinkLostException(reason)) }
                        override suspend fun doHandshake() = HandshakeResult(
                            DetectorIdentity(id, vendor, "M", "S1", emptyList(), storageKey = "$id:S1", simulated = true),
                            Capabilities(setOf(Capability.LIVE_COUNT_RATE), 1_000),
                            DetectorProfile(10.0),
                        )
                        override fun events(): Flow<DetectorEvent> = flow {
                            for (e in ch) emit(e)
                        }
                        override suspend fun <R> perform(command: DetectorCommand<R>): R = error("unused")
                    }
            }
            val clock = object : SurveyClock {
                override fun elapsedMs() = 1_000_000L + testScheduler.currentTime
                override fun wallMs() = 1_798_027_200_000L + testScheduler.currentTime
            }
            val session = DeviceSession(
                ApplicationProvider.getApplicationContext(),
                backgroundScope,
                clock,
                drivers = DriverRegistry(listOf(driver)),
                captureDir = { null },
            )
            session.start(Target.DriverSimulator("usb-sim"))
            runCurrent()
            assertThat(created).isEqualTo(1)

            trigger(lastTransport)
            runCurrent()
            assertThat(check(session.state.value.problem)).isTrue()

            // No fast backoff retry loop: still 1 attempt after 30 s.
            advanceTimeBy(30_000)
            runCurrent()
            assertThat(created).isEqualTo(1)

            session.stop()
            runCurrent()
        }
    }
}
