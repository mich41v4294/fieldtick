package app.fieldtick.integration.mqtt

import app.fieldtick.integration.schema.DetectorPayload
import app.fieldtick.integration.schema.FindEvent
import app.fieldtick.integration.schema.LocationPayload
import app.fieldtick.integration.schema.PrivacyOptions
import app.fieldtick.integration.schema.ReadingEvent
import app.fieldtick.integration.schema.SensorKind
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MqttHelpersTest {

    @Test
    fun backoffGrowsExponentiallyCapsAndAppliesJitter() {
        val noJitter = BackoffPolicy(baseMs = 1_000, maxMs = 10_000, jitterFraction = 0.0)
        assertThat(noJitter.nextDelayMs(0)).isEqualTo(1_000)
        assertThat(noJitter.nextDelayMs(1)).isEqualTo(2_000)
        assertThat(noJitter.nextDelayMs(2)).isEqualTo(4_000)
        assertThat(noJitter.nextDelayMs(3)).isEqualTo(8_000)
        assertThat(noJitter.nextDelayMs(4)).isEqualTo(10_000)
        assertThat(noJitter.nextDelayMs(15)).isEqualTo(10_000)

        val lowJitter = BackoffPolicy(baseMs = 1_000, maxMs = 60_000, jitterFraction = 0.25, random = { 0.0 })
        val highJitter = BackoffPolicy(baseMs = 1_000, maxMs = 60_000, jitterFraction = 0.25, random = { 1.0 })
        assertThat(lowJitter.nextDelayMs(0)).isEqualTo(750)
        assertThat(highJitter.nextDelayMs(0)).isEqualTo(1_250)
    }

    @Test
    fun boundedQueueDropsOldestAndCountsDrops() {
        val q = BoundedEventQueue<Int>(capacity = 3)
        assertThat(q.offer(1)).isFalse()
        assertThat(q.offer(2)).isFalse()
        assertThat(q.offer(3)).isFalse()
        assertThat(q.offer(4)).isTrue()
        assertThat(q.offer(5)).isTrue()
        assertThat(q.size).isEqualTo(3)
        assertThat(q.droppedCount).isEqualTo(2)
        assertThat(q.poll()).isEqualTo(3)
        assertThat(q.poll()).isEqualTo(4)
        assertThat(q.poll()).isEqualTo(5)
        assertThat(q.poll()).isNull()
    }

    @Test
    fun rateLimiterEnforcesIntervalAndHandlesReset() {
        val limiter = EventRateLimiter(minIntervalMs = 1_000)
        assertThat(limiter.allow(10_000)).isTrue()
        assertThat(limiter.allow(10_500)).isFalse()
        assertThat(limiter.allow(10_999)).isFalse()
        assertThat(limiter.allow(11_000)).isTrue()
        limiter.reset()
        assertThat(limiter.allow(11_001)).isTrue()
    }

    @Test
    fun configValidationCatchesBadInputs() {
        assertThat(MqttConfig(host = "broker.local", port = 8883).validate()).isNull()
        assertThat(MqttConfig(host = "").validate()).isNotNull()
        assertThat(MqttConfig(host = "broker.local", port = 0).validate()).isNotNull()
        assertThat(MqttConfig(host = "broker.local", baseTopic = "a/+/b").validate()).isNotNull()
        assertThat(MqttConfig(host = "broker.local", tlsMode = TlsMode.CUSTOM_CA).validate()).isNotNull()
        assertThat(MqttConfig(host = "broker.local", tlsMode = TlsMode.PINNED_LEAF_SHA256).validate()).isNotNull()
    }

    @Test
    fun fingerprintNormalizationHandlesColonsAndPrefix() {
        val raw = "SHA256:AA:BB:CC:DD:00:11:22:33 445566778899aabbccddeeff00112233445566778899aabb"
        val normalized = TlsSupport.normalizeFingerprint(raw)
        assertThat(normalized).hasLength(64)
        assertThat(normalized).isEqualTo("aabbccdd00112233445566778899aabbccddeeff00112233445566778899aabb")
    }

    @Test
    fun queueBoundsApplyWhileOfflineAndFindsDisabledByDefault() { runTest {
        val fake = object : MqttTransport {
            override val isConnected = false
            override var onMessage: ((String, ByteArray) -> Unit)? = null
            override var onDisconnected: ((Throwable?) -> Unit)? = null
            override suspend fun connect(config: MqttConfig) = throw RuntimeException("offline")
            override suspend fun subscribe(topic: String, qos: Int) = Unit
            override suspend fun publish(message: MqttOutbound) = Unit
            override suspend fun disconnect() = Unit
        }
        var now = 0L
        val pub = MqttIntegrationPublisher(
            scope = backgroundScope,
            transportFactory = { fake },
            monotonicMs = { now },
        )
        pub.setNetworkAvailable(false)
        pub.configure(
            MqttConfig(
                enabled = true,
                host = "127.0.0.1",
                port = 1883,
                tlsMode = TlsMode.NONE,
                queueCapacity = 4,
                minReadingIntervalMs = 0L,
            ),
        )
        val det = DetectorPayload("radiacode", "RadiaCode", "RC-110", SensorKind.SCINTILLATOR, serial = "RC-110-123456")
        repeat(10) {
            now += 10
            pub.enqueue(ReadingEvent(1_000L + now, 0.2, countRate_cps = 15.0, detector = det, location = LocationPayload(50.0, 14.0)))
        }
        assertThat(pub.status.value.queuedCount).isEqualTo(4)
        assertThat(pub.status.value.droppedCount).isGreaterThan(0L)
        assertThat(pub.enqueue(FindEvent(2_000L, 1L, 3.0, 200.0, detector = det))).isFalse()
        assertThat(pub.status.value.connectionState).isEqualTo(MqttConnectionState.OFFLINE_NO_NETWORK)
    } }

    @Test
    fun privateFindOptInControlsMqttDeliveryAndPayloadPrivacy() = runTest {
        val transport = FakeTransport()
        val pub = MqttIntegrationPublisher(scope = backgroundScope, transportFactory = { transport })
        val det = DetectorPayload("radiacode", "RadiaCode", "RC-110", SensorKind.SCINTILLATOR)
        val privateFind = FindEvent(
            timestampMs = 2_000L,
            findId = 1L,
            peakDoseRate_uSvh = 3.0,
            peakCountRate_cps = 200.0,
            note = "Sensitive note",
            detector = det,
            location = LocationPayload(50.087451, 14.420671),
            isPrivate = true,
        )
        fun config(sharePrivate: Boolean) = MqttConfig(
            enabled = true,
            host = "broker.local",
            tlsMode = TlsMode.NONE,
            publishFinds = true,
            haDiscoveryEnabled = false,
            sharePrivateFindsViaMqtt = sharePrivate,
        )

        // Default OFF: the private find, its note and its location never reach MQTT.
        pub.configure(config(false))
        runCurrent()
        assertThat(pub.enqueue(privateFind)).isFalse()
        assertThat(transport.published.count { it.topic.endsWith("/find") }).isEqualTo(0)

        // Explicit opt-in: the note is shared, while strict location privacy still removes coordinates.
        pub.configure(config(true))
        runCurrent()
        assertThat(pub.enqueue(privateFind)).isTrue()
        runCurrent()
        val findMessages = transport.published.filter { it.topic.endsWith("/find") }
        assertThat(findMessages).hasSize(1)
        val payload = findMessages.single().payload.toString(Charsets.UTF_8)
        assertThat(payload).contains("Sensitive note")
        assertThat(payload).doesNotContain("\"location\"")

        // The existing MQTT location opt-in still controls the separate location payload.
        pub.configure(config(true).copy(privacy = PrivacyOptions(includeLocation = true, locationCoarsenMeters = 0)))
        runCurrent()
        assertThat(pub.enqueue(privateFind.copy(findId = 2L))).isTrue()
        runCurrent()
        assertThat(transport.published.any { it.topic.endsWith("/location") }).isTrue()

        // Turning the privacy opt-in off again rejects new private finds without disabling MQTT.
        pub.configure(config(false))
        runCurrent()
        assertThat(pub.enqueue(privateFind.copy(findId = 3L))).isFalse()
        assertThat(transport.published.count { it.topic.endsWith("/find") }).isEqualTo(2)

        // Disabling MQTT retains the normal offline availability state.
        pub.configure(config(false).copy(enabled = false))
        runCurrent()
        assertThat(transport.published.any {
            it.topic.endsWith("/availability") && it.payload.toString(Charsets.UTF_8) == "offline"
        }).isTrue()
        pub.shutdown()
    }

    @Test
    fun reconfigurationDisconnectsWithPreviousConfig() = runTest {
        val transports = mutableListOf<FakeTransport>()
        val pub = MqttIntegrationPublisher(
            scope = backgroundScope,
            transportFactory = { FakeTransport().also { transports += it } },
        )
        val old = MqttConfig(
            enabled = true, host = "old.broker", port = 1883, tlsMode = TlsMode.NONE,
            baseTopic = "old/phone", haDiscoveryEnabled = false,
        )
        pub.configure(old)
        runCurrent()
        assertThat(transports).isNotEmpty()
        val oldTransport = transports.single()

        pub.configure(old.copy(enabled = false, baseTopic = "new/phone"))
        runCurrent()

        assertThat(oldTransport.published.map { it.topic }).contains("old/phone/availability")
        assertThat(oldTransport.published.map { it.topic }).doesNotContain("new/phone/availability")
        pub.shutdown()
    }

    @Test
    fun discoveryRemovalUsesPreviousConfigAfterReconfiguration() = runTest {
        val transports = mutableListOf<FakeTransport>()
        var discoveryTopics = emptySet<String>()
        val pub = MqttIntegrationPublisher(
            scope = backgroundScope,
            transportFactory = { FakeTransport().also { transports += it } },
            onDiscoveryTopicsChanged = { discoveryTopics = it },
        )
        val old = MqttConfig(
            enabled = true, host = "old.broker", port = 1883, tlsMode = TlsMode.NONE,
            baseTopic = "old/phone", minReadingIntervalMs = 0L,
        )
        pub.configure(old)
        runCurrent()
        val detector = DetectorPayload("radiacode", "RadiaCode", "RC-110", SensorKind.SCINTILLATOR)
        pub.enqueue(ReadingEvent(1_000L, 0.2, countRate_cps = 10.0, detector = detector))
        runCurrent()
        assertThat(discoveryTopics).isNotEmpty()
        pub.shutdown()

        pub.configure(old.copy(enabled = false, host = "new.broker", baseTopic = "new/phone"))
        runCurrent()

        assertThat(transports.size).isGreaterThan(1)
        assertThat(transports.last().connectedConfig).isEqualTo(old)
        pub.shutdown()
    }

    private class FakeTransport : MqttTransport {
        override var isConnected = false
        override var onMessage: ((String, ByteArray) -> Unit)? = null
        override var onDisconnected: ((Throwable?) -> Unit)? = null
        val published = mutableListOf<MqttOutbound>()
        var connectedConfig: MqttConfig? = null
        override suspend fun connect(config: MqttConfig) {
            connectedConfig = config
            isConnected = true
        }
        override suspend fun subscribe(topic: String, qos: Int) = Unit
        override suspend fun publish(message: MqttOutbound) { published += message }
        override suspend fun disconnect() { isConnected = false }
    }
}
