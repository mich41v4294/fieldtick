package app.fieldtick.ble

import android.app.Application
import app.fieldtick.companion.DetectorCompanion
import app.fieldtick.detector.Channel
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.InboundPacket
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.TransportEvent
import app.fieldtick.detector.linegeiger.LineGeigerConfig
import app.fieldtick.detector.linegeiger.LineGeigerDriver
import app.fieldtick.detector.linegeiger.LineGeigerPreset
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class BtSppTransportTest {

    private class FakeSocket(
        override val inputStream: InputStream,
        override val outputStream: OutputStream = ByteArrayOutputStream(),
        private val connectError: IOException? = null,
        private val onConnect: () -> Unit = {},
    ) : RfcommSocketAdapter {
        var connected = false
        var closed = false
        override fun connect() {
            onConnect()
            connectError?.let { throw it }
            connected = true
        }
        override fun close() {
            closed = true
            runCatching { inputStream.close() }
        }
    }

    private class FakeDevice(
        override val address: String = "00:11:22:33:44:55",
        override val name: String? = "HC-05",
        override val bonded: Boolean = true,
        private val secureFactory: () -> RfcommSocketAdapter,
        private val insecureFactory: () -> RfcommSocketAdapter,
    ) : RfcommDeviceAdapter {
        var secureCalls = 0
        var insecureCalls = 0
        override fun createSecureSocket(uuid: UUID): RfcommSocketAdapter {
            assertThat(uuid).isEqualTo(BtSppTransport.SPP_UUID)
            secureCalls++
            return secureFactory()
        }
        override fun createInsecureSocket(uuid: UUID): RfcommSocketAdapter {
            assertThat(uuid).isEqualTo(BtSppTransport.SPP_UUID)
            insecureCalls++
            return insecureFactory()
        }
    }

    @Test
    fun cancelsDiscoveryBeforeConnectAndUsesSecureSocketFirst() = runTest {
        val events = mutableListOf<String>()
        val pipeOut = PipedOutputStream()
        val pipeIn = PipedInputStream(pipeOut)
        val device = FakeDevice(
            secureFactory = { FakeSocket(pipeIn, onConnect = { events += "secure_connect" }) },
            insecureFactory = { error("insecure should not be called") },
        )
        val transport = BtSppTransport(
            sppProfile = LinkProfile.BtSpp("SPP", insecureFallback = true),
            device = device,
            cancelDiscovery = { events += "cancel_discovery" },
            ioDispatcher = Dispatchers.IO,
        )
        val inbound = mutableListOf<String>()
        val received = CountDownLatch(1)
        transport.setInboundHandler { pkt ->
            inbound += String(pkt.bytes, Charsets.UTF_8)
            received.countDown()
        }
        transport.open(backgroundScope)

        assertThat(events).containsExactly("cancel_discovery", "secure_connect").inOrder()
        assertThat(device.secureCalls).isEqualTo(1)
        assertThat(device.insecureCalls).isEqualTo(0)

        pipeOut.write("CPS, 2, CPM, 120, uSv/hr, 0.68, SLOW\r\n".toByteArray(Charsets.UTF_8))
        pipeOut.flush()
        pipeOut.close()
        assertThat(received.await(5, TimeUnit.SECONDS)).isTrue()
        transport.close()
        assertThat(inbound.joinToString("")).contains("CPS, 2, CPM, 120")
    }

    @Test
    fun fallsBackToInsecureSocketWhenSecureFails() = runTest {
        val callOrder = mutableListOf<String>()
        val pipeOut = PipedOutputStream()
        val pipeIn = PipedInputStream(pipeOut)
        lateinit var secureSock: FakeSocket
        val device = FakeDevice(
            secureFactory = {
                FakeSocket(
                    inputStream = java.io.ByteArrayInputStream(ByteArray(0)),
                    connectError = IOException("secure RFCOMM failed"),
                    onConnect = { callOrder += "secure_connect" },
                ).also { secureSock = it }
            },
            insecureFactory = {
                FakeSocket(
                    inputStream = pipeIn,
                    onConnect = { callOrder += "insecure_connect" },
                )
            },
        )
        val transport = BtSppTransport(
            sppProfile = LinkProfile.BtSpp("SPP", insecureFallback = true),
            device = device,
            cancelDiscovery = { callOrder += "cancel_discovery" },
            ioDispatcher = Dispatchers.IO,
        )
        val disconnects = mutableListOf<TransportEvent>()
        val disconnected = CountDownLatch(1)
        transport.setLinkListener {
            disconnects += it
            if (it is TransportEvent.Disconnected) disconnected.countDown()
        }
        transport.open(backgroundScope)

        assertThat(callOrder).containsExactly(
            "cancel_discovery",
            "secure_connect",
            "cancel_discovery",
            "insecure_connect",
        ).inOrder()
        assertThat(secureSock.closed).isTrue()
        assertThat(transport.isConnected).isTrue()
        assertThat(disconnects).isEmpty()

        pipeOut.close()
        transport.close()
        transport.close() // idempotent
        assertThat(disconnected.await(5, TimeUnit.SECONDS)).isTrue()
        assertThat(disconnects.filterIsInstance<TransportEvent.Disconnected>()).hasSize(1)
    }

    @Test
    fun ioExceptionDuringConnectOrReadEmitsDisconnected() = runTest {
        val dummyIn = object : InputStream() {
            override fun read(): Int = throw IOException("link dropped")
        }
        // Connect failure with insecure fallback disabled
        val failDevice = FakeDevice(
            secureFactory = { FakeSocket(dummyIn, connectError = IOException("refused")) },
            insecureFactory = { error("must not try insecure") },
        )
        val failTransport = BtSppTransport(
            sppProfile = LinkProfile.BtSpp("SPP", insecureFallback = false),
            device = failDevice,
            ioDispatcher = Dispatchers.IO,
        )
        val failEvents = mutableListOf<TransportEvent>()
        failTransport.setLinkListener { failEvents += it }
        val err = runCatching { failTransport.open(backgroundScope) }.exceptionOrNull()
        assertThat(err).isInstanceOf(BtSppException::class.java)
        assertThat(failEvents.single()).isInstanceOf(TransportEvent.Disconnected::class.java)

        // Read IOException after connect
        val readFailDevice = FakeDevice(
            secureFactory = { FakeSocket(dummyIn) },
            insecureFactory = { error("unused") },
        )
        val readFailTransport = BtSppTransport(
            sppProfile = LinkProfile.BtSpp("SPP"),
            device = readFailDevice,
            ioDispatcher = Dispatchers.IO,
        )
        val readEvents = mutableListOf<TransportEvent>()
        val readFailed = CountDownLatch(1)
        readFailTransport.setLinkListener {
            readEvents += it
            readFailed.countDown()
        }
        readFailTransport.open(backgroundScope)
        assertThat(readFailed.await(5, TimeUnit.SECONDS)).isTrue()
        assertThat(readEvents.filterIsInstance<TransportEvent.Disconnected>()).hasSize(1)
        val writeErr = runCatching { readFailTransport.write("S\n".toByteArray(), Channel.Stream) }.exceptionOrNull()
        assertThat(writeErr).isInstanceOf(DetectorLinkLostException::class.java)
    }

    @Test
    fun lineGeigerStreamsOverFakeSppSocket() = runTest {
        val out = ByteArrayOutputStream()
        val pipeOut = PipedOutputStream()
        val pipeIn = PipedInputStream(pipeOut)
        val device = FakeDevice(
            secureFactory = { FakeSocket(pipeIn, out) },
            insecureFactory = { error("unused") },
        )
        val transport = BtSppTransport(
            sppProfile = LinkProfile.BtSpp("Bluetooth SPP"),
            device = device,
            ioDispatcher = Dispatchers.IO,
        )
        val driver = LineGeigerDriver(LineGeigerConfig(preset = LineGeigerPreset.CURIE_BT, initCommand = "HELLO\\n"))
        val clock = object : DetectorClock {
            override fun elapsedMs() = testScheduler.currentTime
            override fun wallMs() = 1_798_027_200_000L + testScheduler.currentTime
        }
        val conn = driver.create(transport, DriverEnvironment(clock))
        transport.open(backgroundScope)
        val hs = conn.handshake()
        assertThat(hs.identity.serial).isEqualTo("00:11:22:33:44:55")
        assertThat(String(out.toByteArray(), Charsets.UTF_8)).isEqualTo("HELLO\n")

        val received = mutableListOf<DetectorEvent>()
        val readingReceived = CountDownLatch(1)
        val job = backgroundScope.launch(Dispatchers.IO) {
            conn.events().collect { event ->
                received += event
                if (event is DetectorEvent.Reading) readingReceived.countDown()
            }
        }
        pipeOut.write("CPS=4.2 RATE=0.239 BG=0.080\r\n".toByteArray(Charsets.UTF_8))
        pipeOut.flush()
        assertThat(readingReceived.await(5, TimeUnit.SECONDS)).isTrue()
        job.cancel()
        job.join()
        conn.close()
        transport.close()
        pipeOut.close()

        val reading = received.filterIsInstance<DetectorEvent.Reading>().single()
        assertThat(reading.cps).isWithin(1e-6).of(4.2)
        assertThat(reading.doseRateMicroSvH).isWithin(1e-6).of(0.239)
    }

    @Test
    fun cancellationDuringBlockingConnectClosesTheSocket() = runTest {
        val connectStarted = CountDownLatch(1)
        val finishConnect = CountDownLatch(1)
        lateinit var socket: FakeSocket
        val device = FakeDevice(
            secureFactory = {
                FakeSocket(
                    inputStream = java.io.ByteArrayInputStream(ByteArray(0)),
                    onConnect = {
                        connectStarted.countDown()
                        finishConnect.await(5, TimeUnit.SECONDS)
                    },
                ).also { socket = it }
            },
            insecureFactory = { error("insecure should not be called") },
        )
        val transport = BtSppTransport(
            sppProfile = LinkProfile.BtSpp("SPP", insecureFallback = false),
            device = device,
            ioDispatcher = Dispatchers.IO,
        )
        val job = launch(Dispatchers.IO) { transport.open(backgroundScope) }
        assertThat(connectStarted.await(5, TimeUnit.SECONDS)).isTrue()
        job.cancel()
        finishConnect.countDown()
        job.join()

        assertThat(socket.closed).isTrue()
        assertThat(transport.isConnected).isFalse()
    }

    @Test
    fun cdmClassicBluetoothDeviceFilterBuildsWithSppUuid() {
        val filter = DetectorCompanion.buildClassicDeviceFilter(
            address = "aa:bb:cc:dd:ee:ff",
            serviceUuid = BtSppTransport.SPP_UUID,
        )
        assertThat(filter).isNotNull()
    }
}
