package app.fieldtick.detector.lan

import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.TransportEvent
import app.fieldtick.detector.kc761.FakeKc761
import app.fieldtick.detector.kc761.Kc761Driver
import app.fieldtick.detector.kc761.Kc761Protocol
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory

class TcpTransportTest {

    @Test
    fun kc761WorksOverLocalTcpServer() = runBlocking {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val port = server.localPort
        val info = Kc761Protocol.DeviceInfo(
            model = 12,
            hardwareVersion = 12,
            firmwareVersion = 199,
            coprocessorVersion = 11,
            sensorTypes = listOf(2, 0, 5),
            deviceId = "7601-LAN-0001",
            cumulative = listOf(
                Kc761Protocol.Cumulative(100, 200, 1.0, 2.0),
                Kc761Protocol.Cumulative(0, 0, 0.0, 0.0),
                Kc761Protocol.Cumulative(0, 0, 0.0, 0.0),
            ),
        )
        val acceptedClient = AtomicReference<Socket?>()
        val serverJob = ioScope.launch(Dispatchers.IO) {
            try {
                server.use { srv ->
                    srv.accept().use { client ->
                        acceptedClient.set(client)
                        val input = client.getInputStream()
                        val out = client.getOutputStream()
                        val buf = ByteArray(256)
                        val pending = ArrayList<Byte>()
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            for (i in 0 until n) pending += buf[i]
                            while (pending.size >= 4) {
                                val cmd = pending[1].toInt() and 0xFF
                                val len = if (cmd == Kc761Protocol.CMD_GET_MC_DATA) 5 else 4
                                if (pending.size < len) break
                                val req = pending.take(len).toByteArray()
                                repeat(len) { pending.removeAt(0) }
                                val sync = req[2].toInt() and 0xFF
                                when (cmd) {
                                    Kc761Protocol.CMD_GET_DEVICE_INFO -> {
                                        out.write(Kc761Protocol.frame(sync, Kc761Protocol.FLAG_DEVICE_INFO, Kc761Protocol.encodeDeviceInfo(info)))
                                        out.flush()
                                    }
                                    Kc761Protocol.CMD_GET_CAL_DATA -> {
                                        out.write(Kc761Protocol.frame(sync, Kc761Protocol.FLAG_CAL, Kc761Protocol.encodeCalibration(FakeKc761.DEFAULT_CALIBRATION)))
                                        out.flush()
                                    }
                                    Kc761Protocol.CMD_GET_MC_DATA -> {
                                        for (offset in 0 until 1024 step 512) {
                                            val seg = Kc761Protocol.Segment(0, offset, 1, IntArray(512) { 10 })
                                            out.write(Kc761Protocol.frame(sync, Kc761Protocol.FLAG_MC_QUERY, Kc761Protocol.encodeSegment(seg)))
                                        }
                                        // Push an A3 status frame right after handshake completes.
                                        val status = Kc761Protocol.encodeStatus(battery = 92, gamma = Triple(25, 0.0002, 0.00022))
                                        out.write(Kc761Protocol.frame(0, Kc761Protocol.FLAG_STATUS_UPLOAD, status))
                                        out.flush()
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (_: SocketException) {
                // Expected when the test closes its sockets during teardown.
            }
        }

        val streaming = mutableListOf<Boolean>()
        val driver = Kc761Driver()
        val tcpLink = driver.links.filterIsInstance<LinkProfile.Tcp>().single()
        val transport = TcpTransport(
            host = "127.0.0.1",
            port = port,
            link = tcpLink,
            onStreamingChanged = { streaming += it },
        )
        val conn = driver.create(transport, DriverEnvironment())
        try {
            withTimeout(5_000) {
                transport.open(ioScope)
                val hs = conn.handshake()
                assertThat(hs.identity.serial).isEqualTo("7601-LAN-0001")
                assertThat(hs.identity.model).isEqualTo("KC761A/B")
                assertThat(hs.capabilities.spectrum!!.channels).isEqualTo(1024)

                val reading = conn.events().first { it is DetectorEvent.Reading } as DetectorEvent.Reading
                assertThat(reading.cps).isEqualTo(25.0)
                assertThat(reading.doseRateMicroSvH!!).isWithin(0.05).of(0.22)

                val diag = conn.execute(DetectorCommand.ReadDiagnostics())
                assertThat(diag.sections.flatMap { it.entries }.any { it.key == "link.peer" && it.value == "127.0.0.1:$port" }).isTrue()
            }
        } finally {
            conn.close()
            transport.close()
            try {
                acceptedClient.getAndSet(null)?.close()
            } catch (_: Exception) {
                // The peer may already have closed it.
            }
            try {
                server.close()
            } catch (_: Exception) {
                // The server may already have closed it.
            }
            serverJob.cancel()
            ioScope.cancel()
        }
        assertThat(streaming).containsExactly(true, false).inOrder()
        assertThat(runCatching { transport.write(byteArrayOf(0, 0x53, 1, 0)) }.exceptionOrNull())
            .isInstanceOf(DetectorLinkLostException::class.java)
    }

    @Test
    fun cancellationDuringBlockingConnectClosesTheSocket() = runBlocking {
        val connectStarted = CountDownLatch(1)
        val finishConnect = CountDownLatch(1)
        val socket = object : Socket() {
            var closedByTest = false
            override fun connect(endpoint: SocketAddress?, timeout: Int) {
                connectStarted.countDown()
                finishConnect.await(5, TimeUnit.SECONDS)
            }
            override fun close() {
                closedByTest = true
                super.close()
            }
        }
        val factory = object : SocketFactory() {
            override fun createSocket(): Socket = socket
            override fun createSocket(host: String?, port: Int): Socket = socket
            override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = socket
            override fun createSocket(host: InetAddress?, port: Int): Socket = socket
            override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = socket
        }
        val transport = TcpTransport(
            host = "192.0.2.76",
            port = 7601,
            link = LinkProfile.Tcp("test", defaultPort = 7601),
            socketFactory = factory,
        )
        val scope = this
        val job = launch(Dispatchers.IO) { transport.open(scope) }
        assertThat(connectStarted.await(5, TimeUnit.SECONDS)).isTrue()
        job.cancel()
        finishConnect.countDown()
        job.join()

        assertThat(socket.closedByTest).isTrue()
    }

    @Test
    fun tcpTransportReportsPermissionLostFromSocketFactory() = runBlocking {
        for (err in listOf(SecurityException("ACCESS_LOCAL_NETWORK denied"), SocketException("EPERM"))) {
            val transport = TcpTransport(
                host = "192.0.2.76",
                port = 7601,
                link = LinkProfile.Tcp("KC761 LAN", defaultPort = 7601),
                socketFactory = object : SocketFactory() {
                    private fun fail(): Nothing = throw err
                    override fun createSocket(): Socket = fail()
                    override fun createSocket(host: String?, port: Int): Socket = fail()
                    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = fail()
                    override fun createSocket(host: InetAddress?, port: Int): Socket = fail()
                    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = fail()
                },
            )
            val seen = AtomicReference<TransportEvent?>()
            transport.setLinkListener { seen.set(it) }
            val ex = runCatching { transport.open(this) }.exceptionOrNull()
            assertThat(ex).isInstanceOf(DetectorLinkLostException::class.java)
            assertThat(seen.get()).isInstanceOf(TransportEvent.PermissionLost::class.java)
            transport.close()
        }
    }

    @Test
    fun tcpTransportPermissionCheckGateEmitsPermissionLost() = runBlocking {
        val transport = TcpTransport(
            host = "192.0.2.76",
            port = 7601,
            link = LinkProfile.Tcp("KC761 LAN", defaultPort = 7601),
            permissionCheck = { false },
        )
        val seen = AtomicReference<TransportEvent?>()
        transport.setLinkListener { seen.set(it) }
        val ex = runCatching { transport.open(this) }.exceptionOrNull()
        assertThat(ex).isInstanceOf(DetectorLinkLostException::class.java)
        assertThat(seen.get()).isInstanceOf(TransportEvent.PermissionLost::class.java)
        transport.close()
    }

    @Test
    fun aRunOfThrowingInboundHandlersIsReportedAsALinkError() = runBlocking {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val serverJob = ioScope.launch {
            server.accept().use { c ->
                // Separate chunks: one failure alone is tolerated, a run of them ends the link.
                for (b in 1..3) {
                    c.getOutputStream().write(byteArrayOf(b.toByte()))
                    c.getOutputStream().flush()
                    kotlinx.coroutines.delay(150)
                }
                kotlinx.coroutines.delay(5_000)
            }
        }
        val transport = TcpTransport(
            host = "127.0.0.1",
            port = server.localPort,
            link = LinkProfile.Tcp("t", defaultPort = server.localPort),
        )
        val seen = AtomicReference<TransportEvent?>()
        transport.setLinkListener { seen.set(it) }
        transport.setInboundHandler { throw IllegalStateException("parser bug") }
        try {
            transport.open(ioScope)
            withTimeout(10_000) { while (seen.get() == null) kotlinx.coroutines.delay(20) }
            val ev = seen.get() as TransportEvent.Disconnected
            assertThat(ev.reason).contains("inbound handler failed 3 times in a row")
        } finally {
            transport.close()
            serverJob.cancel()
            server.close()
            ioScope.cancel()
        }
    }
}
