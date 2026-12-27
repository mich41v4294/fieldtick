package app.fieldtick.detector.lan

import app.fieldtick.detector.CustomDetectorConfig
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.TransportEvent
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory

class HttpPollAndDriversTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun uradMonitorParsesJsonAndEnforces20SecondPollFloor() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """{"data":{"id":"82000012","type":"A3","cpm":30,"temperature":22.5,"pressure":101325,"humidity":45.2,"uptime":12345,"sw":"1.30","hw":"1.05"}}""",
                ),
        )
        // Ask for an aggressively fast 1 s period — both driver and transport must clamp to 20 s.
        val driver = URadMonitorDriver(requestedPollPeriodMs = 1_000L)
        assertThat(driver.pollPeriodMs).isEqualTo(20_000L)
        val link = driver.links.single() as LinkProfile.HttpPoll
        assertThat(link.periodMs).isEqualTo(20_000L)

        var virtualTime = 0L
        val clock = object : DetectorClock {
            override fun elapsedMs() = virtualTime
            override fun wallMs() = 1_798_027_200_000L + virtualTime
        }
        val streamingEvents = mutableListOf<Boolean>()
        val transport = HttpPollTransport(
            url = server.url("/j").toString(),
            link = LinkProfile.HttpPoll("uRADMonitor", "/j", periodMs = 2_000L),
            minPollPeriodMs = URadMonitorProtocol.MIN_POLL_PERIOD_MS,
            clock = clock,
            onStreamingChanged = { streamingEvents += it },
        )
        assertThat(transport.effectivePeriodMs).isEqualTo(20_000L)

        val conn = driver.create(transport, DriverEnvironment(clock))
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val hs = conn.handshake()
            assertThat(hs.capabilities.nominalReadingIntervalMs).isEqualTo(20_000L)

            transport.open(ioScope)
            val events = withTimeout(5_000) {
                conn.events().take(2).toList()
            }

            val req = server.takeRequest()
            assertThat(req.path).isEqualTo("/j")
            val expectedAuthority = server.url("/j").let { "${it.host}:${it.port}" }
            assertThat(req.headers["Host"]).isEqualTo(expectedAuthority)
            assertThat(transport.requestCount.get()).isEqualTo(1)
            val reading = events.filterIsInstance<DetectorEvent.Reading>().single()
            assertThat(reading.cps).isWithin(1e-6).of(0.5) // 30 cpm / 60
            assertThat(reading.doseRateMicroSvH).isNull() // derived by engine
            val status = events.filterIsInstance<DetectorEvent.Status>().single()
            assertThat(status.temperatureC).isWithin(1e-6).of(22.5)
        } finally {
            transport.close()
            conn.close()
            ioScope.cancel()
        }
        assertThat(streamingEvents.first()).isTrue()
        assertThat(streamingEvents.last()).isFalse()
    }

    @Test
    fun genericJsonPollerSupportsDotJsonPathAndConfigEnvelopeRoundTrip() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    {
                      "data": {
                        "radiation": {"cpm": 120, "dose_usvh": 0.42},
                        "battery": 88
                      },
                      "sensors": [{"temp_c": 24.3}]
                    }
                    """.trimIndent(),
                ),
        )
        val cfg = GenericJsonHttpConfig(
            url = server.url("/api/status").toString(),
            pollPeriodMs = 2_000L,
            cpmPath = "data.radiation.cpm",
            doseRateMicroSvHPath = "$.data.radiation.dose_usvh",
            batteryPctPath = "data['battery']",
            temperatureCPath = "sensors[0].temp_c",
        )
        assertThat(cfg.validate()).isEmpty()

        // Verify WP-0 CustomDetectorConfig / DetectorConfigStore envelope round-trip.
        val envelope = cfg.toCustomDetectorConfig(id = "esp-lab", displayName = "ESP32 Lab", createdAt = 1_798_027_200_000L).toJson()
        val decoded = CustomDetectorConfig.decode(envelope, id = "esp-lab")
        val restored = GenericJsonHttpConfig.fromCustomDetectorConfig(decoded)
        assertThat(restored).isEqualTo(cfg)

        val driver = GenericJsonHttpDriver(restored, decoded.displayName)
        val link = driver.links.single() as LinkProfile.HttpPoll
        val transport = HttpPollTransport(url = restored.url, link = link)
        val conn = driver.create(transport, DriverEnvironment())
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val hs = conn.handshake()
            assertThat(hs.identity.model).isEqualTo("ESP32 Lab")

            transport.open(ioScope)
            val events = withTimeout(5_000) {
                conn.events().take(2).toList()
            }

            val reading = events.filterIsInstance<DetectorEvent.Reading>().single()
            assertThat(reading.cps).isWithin(1e-6).of(2.0) // 120 / 60
            assertThat(reading.doseRateMicroSvH).isWithin(1e-6).of(0.42)
            val status = events.filterIsInstance<DetectorEvent.Status>().single()
            assertThat(status.batteryPct).isEqualTo(88)
            assertThat(status.temperatureC).isWithin(1e-6).of(24.3)
        } finally {
            transport.close()
            conn.close()
            ioScope.cancel()
        }
    }

    @Test
    fun defaultGenericJsonProfileIsAnExplicitTopLevelCpmTemplate() {
        val driver = GenericJsonHttpDriver()
        assertThat(driver.config.url).isEqualTo(GenericJsonHttpConfig.DEFAULT_URL)
        assertThat(driver.config.cpmPath).isEqualTo(GenericJsonHttpConfig.DEFAULT_CPM_PATH)
        assertThat(driver.config.validate()).isEmpty()
    }

    @Test
    fun genericJsonConfigValidationRejectsBadInputs() {
        val bad = GenericJsonHttpConfig(
            url = "ftp://192.168.1.10/data",
            pollPeriodMs = 100L,
            cpmPath = "data.[",
            cpsPerMicroSvH = -1.0,
        )
        val problems = bad.validate()
        assertThat(problems).hasSize(4)
        assertThat(problems.any { "URL" in it }).isTrue()
        assertThat(problems.any { "pollPeriodMs" in it }).isTrue()
        assertThat(problems.any { "cpsPerMicroSvH" in it }).isTrue()
        assertThat(problems.any { "cpmPath" in it }).isTrue()

        val missingRate = GenericJsonHttpConfig(url = "http://192.168.1.10/j")
        assertThat(missingRate.validate().any { "cpmPath" in it }).isTrue()
    }

    @Test
    fun httpPollEmitsPermissionLostWhenSocketFactoryDeniesAccess() = runTest {
        val errors = listOf(
            SecurityException("ACCESS_LOCAL_NETWORK denied"),
            SocketException("EPERM: Operation not permitted"),
        )
        for (error in errors) {
            val sf = FailingSocketFactory(error)
            val transport = HttpPollTransport(
                url = "http://192.0.2.10/j",
                link = LinkProfile.HttpPoll("uRADMonitor", "/j", periodMs = 20_000L),
                socketFactory = sf,
            )
            val seen = AtomicReference<TransportEvent?>()
            transport.setLinkListener { seen.set(it) }
            val ex = runCatching { transport.fetchOnce() }.exceptionOrNull()
            assertThat(ex).isInstanceOf(DetectorLinkLostException::class.java)
            assertThat(seen.get()).isInstanceOf(TransportEvent.PermissionLost::class.java)
            transport.close()
        }
    }

    @Test
    fun httpPollCheckPermissionGatePreventsRequest() = runTest {
        val transport = HttpPollTransport(
            url = server.url("/j").toString(),
            link = LinkProfile.HttpPoll("uRADMonitor", "/j", periodMs = 20_000L),
            permissionCheck = { false },
        )
        val seen = AtomicReference<TransportEvent?>()
        transport.setLinkListener { seen.set(it) }
        val ex = runCatching { transport.open(backgroundScope) }.exceptionOrNull()
        assertThat(ex).isInstanceOf(DetectorLinkLostException::class.java)
        assertThat(seen.get()).isInstanceOf(TransportEvent.PermissionLost::class.java)
        assertThat(transport.requestCount.get()).isEqualTo(0)
        assertThat(server.requestCount).isEqualTo(0)
        transport.close()
    }

    @Test
    fun closeEvictsIdleKeepAliveConnections() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        val client = OkHttpClient.Builder().build()
        val transport = HttpPollTransport(
            url = server.url("/j").toString(),
            link = LinkProfile.HttpPoll("t", "/j", periodMs = 1_000L),
            client = client,
        )
        transport.fetchOnce()
        assertThat(client.connectionPool.idleConnectionCount()).isEqualTo(1)
        transport.close()
        assertThat(client.connectionPool.connectionCount()).isEqualTo(0)
    }

    @Test
    fun aThrowingInboundHandlerEndsTheTransportAsALinkErrorWithoutCrashing() = runBlocking {
        repeat(5) { server.enqueue(MockResponse().setResponseCode(200).setBody("{}")) }
        val transport = HttpPollTransport(
            url = server.url("/j").toString(),
            link = LinkProfile.HttpPoll("t", "/j", periodMs = 10L),
            minPollPeriodMs = 10L,
            maxConsecutiveFailures = 2,
        )
        val seen = AtomicReference<TransportEvent?>()
        transport.setLinkListener { seen.set(it) }
        transport.setInboundHandler { throw IllegalStateException("parser bug") }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            transport.open(scope)
            withTimeout(10_000) { while (seen.get() == null) kotlinx.coroutines.delay(20) }
            assertThat(seen.get()).isInstanceOf(TransportEvent.Disconnected::class.java)
            assertThat((seen.get() as TransportEvent.Disconnected).reason).contains("parser bug")
        } finally {
            transport.close()
            scope.cancel()
        }
    }

    @Test
    fun uradMonitorMalformedJsonReturnsNull() {
        assertThat(URadMonitorProtocol.parse("not json")).isNull()
        assertThat(URadMonitorProtocol.parse("{}")).isNull()
        assertThat(URadMonitorProtocol.parse("""{"data":{"cpm":-5,"temperature":999}}""")!!.cpm).isNull()
        assertThat(URadMonitorProtocol.parse("""{"data":{"cpm":-5,"temperature":999}}""")!!.temperatureC).isNull()
    }

    private class FailingSocketFactory(private val failure: Throwable) : SocketFactory() {
        private fun fail(): Nothing = throw failure
        override fun createSocket(): Socket = fail()
        override fun createSocket(host: String?, port: Int): Socket = fail()
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = fail()
        override fun createSocket(host: InetAddress?, port: Int): Socket = fail()
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = fail()
    }
}
