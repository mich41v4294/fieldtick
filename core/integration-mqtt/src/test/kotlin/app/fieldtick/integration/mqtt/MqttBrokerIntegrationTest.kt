package app.fieldtick.integration.mqtt

import app.fieldtick.integration.schema.AlarmEvent
import app.fieldtick.integration.schema.AlarmEventKind
import app.fieldtick.integration.schema.DetectorPayload
import app.fieldtick.integration.schema.LocationPayload
import app.fieldtick.integration.schema.PrivacyOptions
import app.fieldtick.integration.schema.ReadingEvent
import app.fieldtick.integration.schema.SensorKind
import app.fieldtick.integration.schema.WireAlarmLevel
import app.fieldtick.integration.schema.WireLinkState
import com.google.common.truth.Truth.assertThat
import com.hivemq.client.mqtt.MqttClient
import com.hivemq.client.mqtt.datatypes.MqttQos
import com.hivemq.embedded.EmbeddedHiveMQ
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class MqttBrokerIntegrationTest {
    private lateinit var tempDir: Path
    private var tcpPort = 0
    private var tlsPort = 0
    private lateinit var broker: EmbeddedHiveMQ
    private lateinit var serverCert: X509Certificate
    private lateinit var serverPem: String
    private lateinit var serverSha256: String
    private lateinit var scope: CoroutineScope

    private val detector = DetectorPayload(
        driver = "radiacode",
        vendor = "RadiaCode",
        model = "RC-110",
        sensorKind = SensorKind.SCINTILLATOR,
        firmware = "4.15",
        serial = "RC-110-SECRET99",
        simulated = false,
    )

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        tempDir = Files.createTempDirectory("ft-hmq-test")
        tcpPort = ServerSocket(0).use { it.localPort }
        tlsPort = ServerSocket(0).use { it.localPort }
        val confDir = tempDir.resolve("conf")
        val dataDir = tempDir.resolve("data")
        val extDir = tempDir.resolve("ext")
        Files.createDirectories(confDir)
        Files.createDirectories(dataDir)
        Files.createDirectories(extDir)

        // Generate a self-signed RSA certificate valid for 127.0.0.1 and localhost.
        val kpg = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
        val kp = kpg.generateKeyPair()
        val now = System.currentTimeMillis()
        val subject = X500Name("CN=127.0.0.1")
        val certBuilder = JcaX509v3CertificateBuilder(
            subject,
            BigInteger.valueOf(now),
            Date(now - 60_000L),
            Date(now + 24 * 3_600_000L),
            subject,
            kp.public,
        )
        certBuilder.addExtension(Extension.basicConstraints, true, BasicConstraints(true))
        certBuilder.addExtension(
            Extension.subjectAlternativeName,
            false,
            GeneralNames(arrayOf(GeneralName(GeneralName.iPAddress, "127.0.0.1"), GeneralName(GeneralName.dNSName, "localhost"))),
        )
        val signer = JcaContentSignerBuilder("SHA256withRSA").build(kp.private)
        serverCert = JcaX509CertificateConverter().getCertificate(certBuilder.build(signer))
        serverSha256 = TlsSupport.sha256Hex(serverCert)
        serverPem = "-----BEGIN CERTIFICATE-----\n" +
            Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(serverCert.encoded) +
            "\n-----END CERTIFICATE-----\n"

        val ksPass = "changeit"
        val ks = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry("broker", kp.private, ksPass.toCharArray(), arrayOf(serverCert))
        }
        val ksFile = confDir.resolve("broker.p12")
        Files.newOutputStream(ksFile).use { ks.store(it, ksPass.toCharArray()) }

        Files.writeString(
            confDir.resolve("config.xml"),
            """
            <hivemq>
                <listeners>
                    <tcp-listener>
                        <port>$tcpPort</port>
                        <bind-address>127.0.0.1</bind-address>
                    </tcp-listener>
                    <tls-tcp-listener>
                        <port>$tlsPort</port>
                        <bind-address>127.0.0.1</bind-address>
                        <tls>
                            <keystore>
                                <path>${ksFile.toAbsolutePath()}</path>
                                <password>$ksPass</password>
                                <private-key-password>$ksPass</private-key-password>
                            </keystore>
                        </tls>
                    </tls-tcp-listener>
                </listeners>
                <persistence><mode>in-memory</mode></persistence>
                <anonymous-usage-statistics><enabled>false</enabled></anonymous-usage-statistics>
            </hivemq>
            """.trimIndent(),
        )
        broker = EmbeddedHiveMQ.builder()
            .withConfigurationFolder(confDir)
            .withDataFolder(dataDir)
            .withExtensionsFolder(extDir)
            .build()
        broker.start().get(30, TimeUnit.SECONDS)
    }

    @After
    fun tearDown() {
        scope.cancel()
        runCatching { broker.stop().get(15, TimeUnit.SECONDS) }
        runCatching { tempDir.toFile().deleteRecursively() }
    }

    private fun observerClient(id: String) = MqttClient.builder()
        .useMqttVersion5()
        .identifier(id)
        .serverHost("127.0.0.1")
        .serverPort(tcpPort)
        .buildAsync()

    @Test
    fun mqtt5PublishesReadingDiscoveryRepublishesOnBirthAndCleansUp(): Unit = runBlocking {
        val obs = observerClient("obs-main")
        obs.connect().get(10, TimeUnit.SECONDS)
        val received = CopyOnWriteArrayList<Pair<String, String>>()
        val readingLatch = CountDownLatch(1)
        val discoveryLatch = CountDownLatch(5)
        val alarmLatch = CountDownLatch(1)
        obs.subscribeWith()
            .topicFilter("#")
            .qos(MqttQos.AT_LEAST_ONCE)
            .callback { pub ->
                val topic = pub.topic.toString()
                val body = pub.payload.map { buf ->
                    val b = ByteArray(buf.remaining())
                    buf.duplicate().get(b)
                    String(b, StandardCharsets.UTF_8)
                }.orElse("")
                received += topic to body
                if (topic.endsWith("/reading")) readingLatch.countDown()
                if (topic.startsWith("homeassistant/") && topic.endsWith("/config") && body.isNotEmpty()) discoveryLatch.countDown()
                if (topic.endsWith("/alarm")) alarmLatch.countDown()
            }
            .send()
            .get(10, TimeUnit.SECONDS)

        val pub = MqttIntegrationPublisher(scope = scope)
        val cfg = MqttConfig(
            enabled = true,
            host = "127.0.0.1",
            port = tcpPort,
            protocolVersion = MqttProtocolVersion.V5,
            tlsMode = TlsMode.NONE,
            clientId = "ft-test-v5",
            baseTopic = "fieldtick/phone1",
            phoneDeviceId = "ft_phone1",
            minReadingIntervalMs = 1_000L,
            privacy = PrivacyOptions.STRICT,
        )
        pub.configure(cfg)
        // Enqueue 2 rapid readings (second should be rate-limited) and 1 immediate alarm.
        val r1 = pub.enqueue(
            ReadingEvent(
                timestampMs = 1_798_029_296_000L,
                doseRate_uSvh = 0.25,
                countRate_cps = 19.2,
                detector = detector,
                location = LocationPayload(50.087451, 14.420671, 4.0, 235.0),
                sessionId = 1L,
            ),
            storageKey = detector.serial!!,
        )
        val r2 = pub.enqueue(
            ReadingEvent(
                timestampMs = 1_798_029_296_200L,
                doseRate_uSvh = 0.26,
                countRate_cps = 20.0,
                detector = detector,
            ),
            storageKey = detector.serial!!,
        )
        val alarmQueued = pub.enqueue(
            AlarmEvent(
                timestampMs = 1_798_029_296_250L,
                event = AlarmEventKind.RAISED,
                alarmLevel = WireAlarmLevel.WARNING,
                kind = "dose_rate",
                active = true,
                message = "Dose rate high",
                doseRate_uSvh = 12.0,
                detector = detector,
                location = LocationPayload(50.087451, 14.420671),
            ),
            storageKey = detector.serial!!,
        )
        assertThat(r1).isTrue()
        assertThat(r2).isFalse() // rate-limited
        assertThat(alarmQueued).isTrue() // alarms bypass rate limit!

        assertThat(readingLatch.await(10, TimeUnit.SECONDS)).isTrue()
        assertThat(discoveryLatch.await(10, TimeUnit.SECONDS)).isTrue()
        assertThat(alarmLatch.await(10, TimeUnit.SECONDS)).isTrue()

        // Byte-level privacy check across every single published payload and topic.
        for ((topic, body) in received) {
            assertThat(topic).doesNotContain("SECRET99")
            assertThat(body).doesNotContain("SECRET99")
            assertThat(body).doesNotContain("50.087451")
            assertThat(body).doesNotContain("14.420671")
            assertThat(body).doesNotContain("\"location\"")
            assertThat(body).doesNotContain("\"serial\"")
        }

        // Availability online published.
        assertThat(received.any { it.first == "fieldtick/phone1/availability" && it.second == "online" }).isTrue()

        // Simulate Home Assistant birth message -> discovery re-published!
        val birthCountBefore = received.count { it.first.endsWith("/dose_rate/config") && it.second.isNotEmpty() }
        val birthLatch = CountDownLatch(1)
        obs.subscribeWith()
            .topicFilter("homeassistant/sensor/+/dose_rate/config")
            .callback { birthLatch.countDown() }
            .send()
            .get(10, TimeUnit.SECONDS)
        obs.publishWith()
            .topic("homeassistant/status")
            .payload("online".toByteArray(StandardCharsets.UTF_8))
            .qos(MqttQos.AT_LEAST_ONCE)
            .send()
            .get(10, TimeUnit.SECONDS)
        // Give publisher a brief window to react to the birth event and re-publish.
        val deadline = System.currentTimeMillis() + 10_000L
        while (received.count { it.first.endsWith("/dose_rate/config") && it.second.isNotEmpty() } <= birthCountBefore && System.currentTimeMillis() < deadline) {
            Thread.sleep(50)
        }
        assertThat(received.count { it.first.endsWith("/dose_rate/config") && it.second.isNotEmpty() })
            .isGreaterThan(birthCountBefore)

        // Clean removal publishes empty retained config payloads.
        val removed = pub.forgetDiscoveryAndClear()
        assertThat(removed).isTrue()
        val clearDeadline = System.currentTimeMillis() + 5_000L
        while (received.none { it.first.endsWith("/dose_rate/config") && it.second.isEmpty() } && System.currentTimeMillis() < clearDeadline) {
            Thread.sleep(50)
        }
        assertThat(received.any { it.first.endsWith("/dose_rate/config") && it.second.isEmpty() }).isTrue()

        pub.shutdown()
        obs.disconnect().get(5, TimeUnit.SECONDS)
    }

    @Test
    fun tlsCustomCaAndLeafPinningWorkAndRejectWrongPin(): Unit = runBlocking {
        val pub = MqttIntegrationPublisher(scope = scope)

        // Custom CA PEM succeeds.
        val caRes = pub.testConnection(
            MqttConfig(
                enabled = true,
                host = "127.0.0.1",
                port = tlsPort,
                protocolVersion = MqttProtocolVersion.V5,
                tlsMode = TlsMode.CUSTOM_CA,
                customCaPem = serverPem,
                clientId = "ft-tls-ca",
            ),
        )
        assertThat(caRes.ok).isTrue()
        assertThat(caRes.tlsActive).isTrue()

        // Correct leaf SHA-256 pin succeeds.
        val pinOk = pub.testConnection(
            MqttConfig(
                enabled = true,
                host = "127.0.0.1",
                port = tlsPort,
                protocolVersion = MqttProtocolVersion.V3_1_1,
                tlsMode = TlsMode.PINNED_LEAF_SHA256,
                pinnedSha256 = serverSha256,
                clientId = "ft-tls-pin-ok",
            ),
        )
        assertThat(pinOk.ok).isTrue()

        // Wrong pin MUST be rejected!
        val pinBad = pub.testConnection(
            MqttConfig(
                enabled = true,
                host = "127.0.0.1",
                port = tlsPort,
                protocolVersion = MqttProtocolVersion.V5,
                tlsMode = TlsMode.PINNED_LEAF_SHA256,
                pinnedSha256 = "0".repeat(64),
                clientId = "ft-tls-pin-bad",
                connectTimeoutMs = 5_000L,
            ),
        )
        assertThat(pinBad.ok).isFalse()
    }

    @Test
    fun mqtt311LwtPublishesOfflineOnGracefulShutdown(): Unit = runBlocking {
        val obs = observerClient("obs-lwt")
        obs.connect().get(10, TimeUnit.SECONDS)
        val offlineLatch = CountDownLatch(1)
        val onlineLatch = CountDownLatch(1)
        obs.subscribeWith()
            .topicFilter("fieldtick/lwt/availability")
            .qos(MqttQos.AT_LEAST_ONCE)
            .callback { pub ->
                val text = pub.payload.map { buf ->
                    val b = ByteArray(buf.remaining())
                    buf.duplicate().get(b)
                    String(b, StandardCharsets.UTF_8)
                }.orElse("")
                if (text == "online") onlineLatch.countDown()
                if (text == "offline") offlineLatch.countDown()
            }
            .send()
            .get(10, TimeUnit.SECONDS)

        val pub = MqttIntegrationPublisher(scope = scope)
        pub.configure(
            MqttConfig(
                enabled = true,
                host = "127.0.0.1",
                port = tcpPort,
                protocolVersion = MqttProtocolVersion.V3_1_1,
                tlsMode = TlsMode.NONE,
                clientId = "ft-lwt-client",
                baseTopic = "fieldtick/lwt",
                haDiscoveryEnabled = false,
            ),
        )
        assertThat(onlineLatch.await(10, TimeUnit.SECONDS)).isTrue()
        pub.shutdown()
        assertThat(offlineLatch.await(10, TimeUnit.SECONDS)).isTrue()
        obs.disconnect().get(5, TimeUnit.SECONDS)
    }

    @Test
    fun brokerFiresRetainedLwtOnAbruptTcpDrop(): Unit = runBlocking {
        // Minimal loopback TCP proxy so we can abruptly reset the socket without sending MQTT DISCONNECT.
        val server = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val proxyPort = server.localPort
        val sockets = CopyOnWriteArrayList<java.net.Socket>()
        val proxyThread = Thread {
            try {
                val clientSock = server.accept()
                val upstreamSock = java.net.Socket("127.0.0.1", tcpPort)
                sockets += clientSock
                sockets += upstreamSock
                fun pipe(a: java.net.Socket, b: java.net.Socket) = Thread {
                    runCatching { a.getInputStream().copyTo(b.getOutputStream()) }
                    runCatching { b.close() }
                }.also { it.isDaemon = true; it.start() }
                pipe(clientSock, upstreamSock)
                pipe(upstreamSock, clientSock)
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true; start() }

        val obs = observerClient("obs-abrupt-lwt")
        obs.connect().get(10, TimeUnit.SECONDS)
        val onlineLatch = CountDownLatch(1)
        val offlineLatch = CountDownLatch(1)
        obs.subscribeWith()
            .topicFilter("fieldtick/abrupt/availability")
            .qos(MqttQos.AT_LEAST_ONCE)
            .callback { pub ->
                val text = pub.payload.map { buf ->
                    val b = ByteArray(buf.remaining())
                    buf.duplicate().get(b)
                    String(b, StandardCharsets.UTF_8)
                }.orElse("")
                if (text == "online") onlineLatch.countDown()
                if (text == "offline") offlineLatch.countDown()
            }
            .send()
            .get(10, TimeUnit.SECONDS)

        val pub = MqttIntegrationPublisher(scope = scope)
        pub.configure(
            MqttConfig(
                enabled = true,
                host = "127.0.0.1",
                port = proxyPort,
                protocolVersion = MqttProtocolVersion.V5,
                tlsMode = TlsMode.NONE,
                clientId = "ft-abrupt-client",
                baseTopic = "fieldtick/abrupt",
                haDiscoveryEnabled = false,
                keepAliveSeconds = 5,
            ),
        )
        assertThat(onlineLatch.await(10, TimeUnit.SECONDS)).isTrue()
        // Kill the TCP sockets directly (no MQTT DISCONNECT packet reaches the broker).
        sockets.forEach { s ->
            runCatching { s.setSoLinger(true, 0) }
            runCatching { s.close() }
        }
        server.close()
        proxyThread.join(1_000)

        assertThat(offlineLatch.await(10, TimeUnit.SECONDS)).isTrue()
        pub.shutdown()
        obs.disconnect().get(5, TimeUnit.SECONDS)
    }
}
