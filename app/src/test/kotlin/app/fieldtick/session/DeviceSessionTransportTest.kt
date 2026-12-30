package app.fieldtick.session

import android.Manifest
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.audiopulse.PcmBlock
import app.fieldtick.audiopulse.PcmSource
import app.fieldtick.audiopulse.PcmSourceEvent
import app.fieldtick.audiopulse.android.AudioInputDriver
import app.fieldtick.audiopulse.android.AudioInputInfo
import app.fieldtick.audiopulse.android.AudioInputTransport
import app.fieldtick.audiopulse.android.InputKind
import app.fieldtick.detector.BaseDetectorConnection
import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorConnection
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DetectorProfile
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.HandshakeResult
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.Parity
import app.fieldtick.detector.SerialPortConfigurable
import app.fieldtick.detector.SimulatedDetectorDriver
import app.fieldtick.detector.UsbId
import app.fieldtick.detector.testkit.LoopbackStreamTransport
import app.fieldtick.detector.testkit.SimulatedStreamPeer
import app.fieldtick.detector.testkit.StreamPeerLink
import app.fieldtick.engine.SurveyClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DeviceSessionTransportTest {

    private class SerialCapableTransport(
        inner: LoopbackStreamTransport,
        val bauds: MutableList<Int>,
        var flushes: Int = 0,
    ) : DetectorTransport by inner, SerialPortConfigurable {
        override suspend fun configureSerial(baud: Int, dataBits: Int, parity: Parity, stopBits: Int) {
            bauds += baud
        }

        override suspend fun flushInput() {
            flushes++
        }
    }

    private class NoPcmSource(override val inputKey: String) : PcmSource {
        override val sampleRate: Int = 48_000
        override val inputName: String = "test adapter"
        override fun start(sink: (PcmBlock) -> Unit, events: (PcmSourceEvent) -> Unit) = Unit
        override fun stop() = Unit
    }

    private fun TestScope.clock() = object : SurveyClock {
        override fun elapsedMs() = 1_000_000L + testScheduler.currentTime
        override fun wallMs() = 1_798_027_200_000L + testScheduler.currentTime
    }

    @Test
    fun serialWrapperDelegatesBaudConfigurationAndFlush() = runTest {
        val usbLink = LinkProfile.UsbSerial(
            "test serial",
            listOf(UsbId(0x1A86, 0x7523, UsbId.CLASS_VENDOR)),
            115_200,
        )
        val raw = SerialCapableTransport(
            LoopbackStreamTransport(usbLink, object : SimulatedStreamPeer {
                override fun attach(link: StreamPeerLink) = Unit
            }),
            mutableListOf(),
        )
        val driver = object : SimulatedDetectorDriver {
            override val id = "serial-test"
            override val displayName = "Serial test"
            override val vendor = "Test"
            override val sensorKind = app.fieldtick.detector.DetectorSensorKind.UNKNOWN
            override val links = listOf(usbLink)
            override fun newSimulatorTransport(scope: CoroutineScope): DetectorTransport = error("unused")
            override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection {
                val serial = transport as? SerialPortConfigurable
                    ?: error("the session wrapper hid SerialPortConfigurable")
                return object : BaseDetectorConnection(id, env) {
                    override suspend fun doHandshake() = HandshakeResult(
                        DetectorIdentity(id, vendor, "M", "S1", emptyList(), storageKey = "$id:S1", simulated = true),
                        Capabilities(setOf(Capability.LIVE_COUNT_RATE), 1_000),
                        DetectorProfile(10.0),
                    ).also {
                        serial.configureSerial(115_200)
                        serial.flushInput()
                        serial.configureSerial(57_600)
                    }

                    override fun events(): Flow<DetectorEvent> = flow { awaitCancellation() }
                    override suspend fun <R> perform(command: DetectorCommand<R>): R = error("unused")
                }
            }
        }
        val session = DeviceSession(
            ApplicationProvider.getApplicationContext(),
            backgroundScope,
            clock(),
            drivers = DriverRegistry(listOf(driver)),
            captureDir = { null },
            usbTransportFactory = { _, _ -> raw },
        )
        session.start(Target.Usb("test-device", "test", 0x1A86, 0x7523, driver.id))
        runCurrent()

        assertThat(raw.bauds).containsExactly(115_200, 57_600).inOrder()
        assertThat(raw.flushes).isEqualTo(1)
        session.stop()
        runCurrent()
    }

    @Test
    fun audioSessionReceivesConcreteAudioInputTransport() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val source = NoPcmSource("usb-headset:1:adapter-a")
        val session = DeviceSession(
            app,
            backgroundScope,
            clock(),
            drivers = DriverRegistry(listOf(AudioInputDriver())),
            captureDir = { null },
            audioTransportFactory = { AudioInputTransport(source) },
        )
        session.start(Target.Audio(7, source.inputKey, source.inputName))
        runCurrent()

        assertThat(session.state.value.handshake).isNotNull()
        assertThat(session.state.value.handshake!!.identity.serial).contains("usb-headset")
        session.stop()
        runCurrent()
    }

    @Test
    fun unrelatedSystemEventsDoNotAbortAudioSession() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val target = Target.Audio(7, "usb-headset:1:adapter-a", "adapter")
        val session = DeviceSession(
            app,
            backgroundScope,
            clock(),
            drivers = DriverRegistry(emptyList()),
            captureDir = { null },
        )
        session.start(target)
        session.onUsbAttachChanged(false)
        assertThat(session.state.value.usbAttached).isTrue()
        session.onBluetoothStateChanged(false)
        assertThat(session.state.value.bluetoothOn).isTrue()
        session.onNetworkStateChanged(false)
        assertThat(session.state.value.problem).isNull()
        assertThat(session.state.value.networkAvailable).isTrue()

        session.onAudioInputChanged(false, target.inputKey)
        assertThat(session.state.value.audioAttached).isFalse()
        assertThat(session.state.value.problem).isInstanceOf(LinkProblem.Detached::class.java)
        session.onAudioInputChanged(true, "another-adapter")
        assertThat(session.state.value.audioAttached).isFalse()
        session.onAudioInputChanged(true, target.inputKey)
        assertThat(session.state.value.audioAttached).isTrue()
        session.stop()
        runCurrent()
    }

    @Test
    fun detachedAudioInputPausesUntilTheSameAdapterReturns() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val target = Target.Audio(7, "usb-headset:7:adapter-a", "adapter")
        var created = 0
        val session = DeviceSession(
            app,
            backgroundScope,
            clock(),
            drivers = DriverRegistry(listOf(AudioInputDriver())),
            captureDir = { null },
            audioTransportFactory = {
                created++
                AudioInputTransport(NoPcmSource(target.inputKey))
            },
        )
        session.start(target)
        runCurrent()
        assertThat(created).isEqualTo(1)

        session.onAudioInputChanged(false, target.inputKey)
        runCurrent()
        val paused = created
        advanceTimeBy(30_000)
        runCurrent()
        assertThat(created).isEqualTo(paused)

        session.onAudioInputChanged(true, target.inputKey)
        runCurrent()
        assertThat(created).isGreaterThan(paused)
        session.stop()
        runCurrent()
    }

    @Test
    fun audioDeviceEnumerationUsesStableIdentityAcrossIdChanges() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val target = Target.Audio(7, "usb-headset:7:adapter-a", "adapter")
        val session = DeviceSession(
            app,
            backgroundScope,
            clock(),
            drivers = DriverRegistry(emptyList()),
            captureDir = { null },
        )
        session.start(target)
        fun info(id: Int, key: String) = AudioInputInfo(
            id = id,
            kind = InputKind.USB_HEADSET,
            name = "adapter",
            sampleRates = emptyList(),
            channelCounts = emptyList(),
            deviceKey = key,
        )

        // A different adapter reusing the old numeric id must not keep the session attached.
        session.onAudioInputDevicesChanged(listOf(info(7, "usb-headset:7:adapter-b")))
        assertThat(session.state.value.audioAttached).isFalse()
        // The same physical adapter may receive a new id after unplug/replug.
        session.onAudioInputDevicesChanged(listOf(info(99, target.inputKey)))
        assertThat(session.state.value.audioAttached).isTrue()
        session.stop()
        runCurrent()
    }
}
