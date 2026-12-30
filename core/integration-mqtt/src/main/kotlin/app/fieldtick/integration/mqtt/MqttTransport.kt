package app.fieldtick.integration.mqtt

import app.fieldtick.model.coroutines.runCatchingCancellable
import com.hivemq.client.mqtt.MqttClient
import com.hivemq.client.mqtt.MqttClientSslConfig
import com.hivemq.client.mqtt.datatypes.MqttQos
import com.hivemq.client.mqtt.mqtt3.Mqtt3AsyncClient
import com.hivemq.client.mqtt.mqtt5.Mqtt5AsyncClient
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.ManagerFactoryParameters
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.TrustManagerFactorySpi
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeout

/** Outgoing MQTT message. */
data class MqttOutbound(
    val topic: String,
    val payload: ByteArray,
    val qos: Int,
    val retain: Boolean,
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is MqttOutbound && topic == other.topic && qos == other.qos && retain == other.retain && payload.contentEquals(other.payload))

    override fun hashCode(): Int = ((topic.hashCode() * 31 + payload.contentHashCode()) * 31 + qos) * 31 + retain.hashCode()
}

/** Small abstraction over the MQTT client so the publisher can be unit-tested deterministically. */
interface MqttTransport {
    val isConnected: Boolean
    var onMessage: ((topic: String, payload: ByteArray) -> Unit)?
    var onDisconnected: ((Throwable?) -> Unit)?

    suspend fun connect(config: MqttConfig)
    suspend fun subscribe(topic: String, qos: Int)
    suspend fun publish(message: MqttOutbound)
    suspend fun disconnect()
}

/** Factory creating a fresh [MqttTransport] for each connection lifecycle. */
fun interface MqttTransportFactory {
    fun create(config: MqttConfig): MqttTransport
}

/**
 * Production [MqttTransport] backed by HiveMQ MQTT Client 1.4.2.
 * Supports MQTT 3.1.1 and MQTT 5.0, TLS (system CA / custom CA PEM / leaf SHA-256 pinning),
 * username/password auth, retained LWT `availability` = `offline`, and HA birth subscriptions.
 */
class HiveMqttTransport(private val config: MqttConfig) : MqttTransport {
    private var v3: Mqtt3AsyncClient? = null
    private var v5: Mqtt5AsyncClient? = null
    private val connected = AtomicBoolean(false)

    override val isConnected: Boolean get() = connected.get()
    override var onMessage: ((topic: String, payload: ByteArray) -> Unit)? = null
    override var onDisconnected: ((Throwable?) -> Unit)? = null

    override suspend fun connect(config: MqttConfig) {
        val ssl = buildSslConfig(config)
        val lwtPayload = "offline".toByteArray(StandardCharsets.UTF_8)
        val timeout = config.connectTimeoutMs.coerceAtLeast(1_000L)
        if (config.protocolVersion == MqttProtocolVersion.V5) {
            val builder = MqttClient.builder()
                .useMqttVersion5()
                .identifier(config.clientId.ifBlank { "fieldtick" })
                .serverHost(config.host.trim())
                .serverPort(config.port)
                .addDisconnectedListener { ctx ->
                    val wasConnected = connected.getAndSet(false)
                    if (wasConnected) onDisconnected?.invoke(ctx.cause)
                }
            if (ssl != null) builder.sslConfig(ssl)
            val client = builder.buildAsync()
            v5 = client
            val connectBuilder = client.connectWith()
                .keepAlive(config.keepAliveSeconds.coerceIn(5, 65535))
                .cleanStart(config.cleanSession)
                .willPublish()
                .topic(config.availabilityTopic)
                .payload(lwtPayload)
                .qos(MqttQos.AT_LEAST_ONCE)
                .retain(true)
                .applyWillPublish()
            if (config.username.isNotBlank()) {
                connectBuilder.simpleAuth()
                    .username(config.username)
                    .password(config.password.toByteArray(StandardCharsets.UTF_8))
                    .applySimpleAuth()
            }
            withTimeout(timeout) { connectBuilder.send().await() }
            connected.set(true)
        } else {
            val builder = MqttClient.builder()
                .useMqttVersion3()
                .identifier(config.clientId.ifBlank { "fieldtick" })
                .serverHost(config.host.trim())
                .serverPort(config.port)
                .addDisconnectedListener { ctx ->
                    val wasConnected = connected.getAndSet(false)
                    if (wasConnected) onDisconnected?.invoke(ctx.cause)
                }
            if (ssl != null) builder.sslConfig(ssl)
            val client = builder.buildAsync()
            v3 = client
            val connectBuilder = client.connectWith()
                .keepAlive(config.keepAliveSeconds.coerceIn(5, 65535))
                .cleanSession(config.cleanSession)
                .willPublish()
                .topic(config.availabilityTopic)
                .payload(lwtPayload)
                .qos(MqttQos.AT_LEAST_ONCE)
                .retain(true)
                .applyWillPublish()
            if (config.username.isNotBlank()) {
                connectBuilder.simpleAuth()
                    .username(config.username)
                    .password(config.password.toByteArray(StandardCharsets.UTF_8))
                    .applySimpleAuth()
            }
            withTimeout(timeout) { connectBuilder.send().await() }
            connected.set(true)
        }
    }

    override suspend fun subscribe(topic: String, qos: Int) {
        val mqttQos = MqttQos.fromCode(qos.coerceIn(0, 1)) ?: MqttQos.AT_LEAST_ONCE
        val c5 = v5
        if (c5 != null) {
            withTimeout(config.connectTimeoutMs.coerceAtLeast(1_000L)) {
                c5.subscribeWith()
                    .topicFilter(topic)
                    .qos(mqttQos)
                    .callback { pub ->
                        val bytes = ByteArray(pub.payload.map { it.remaining() }.orElse(0))
                        pub.payload.ifPresent { buf -> buf.duplicate().get(bytes) }
                        onMessage?.invoke(pub.topic.toString(), bytes)
                    }
                    .send()
                    .await()
            }
            return
        }
        val c3 = v3 ?: error("Not connected")
        withTimeout(config.connectTimeoutMs.coerceAtLeast(1_000L)) {
            c3.subscribeWith()
                .topicFilter(topic)
                .qos(mqttQos)
                .callback { pub ->
                    val bytes = ByteArray(pub.payload.map { it.remaining() }.orElse(0))
                    pub.payload.ifPresent { buf -> buf.duplicate().get(bytes) }
                    onMessage?.invoke(pub.topic.toString(), bytes)
                }
                .send()
                .await()
        }
    }

    override suspend fun publish(message: MqttOutbound) {
        val mqttQos = MqttQos.fromCode(message.qos.coerceIn(0, 1)) ?: MqttQos.AT_LEAST_ONCE
        val c5 = v5
        if (c5 != null) {
            withTimeout(config.connectTimeoutMs.coerceAtLeast(1_000L)) {
                c5.publishWith()
                    .topic(message.topic)
                    .payload(message.payload)
                    .qos(mqttQos)
                    .retain(message.retain)
                    .send()
                    .await()
            }
            return
        }
        val c3 = v3 ?: error("Not connected")
        withTimeout(config.connectTimeoutMs.coerceAtLeast(1_000L)) {
            c3.publishWith()
                .topic(message.topic)
                .payload(message.payload)
                .qos(mqttQos)
                .retain(message.retain)
                .send()
                .await()
        }
    }

    override suspend fun disconnect() {
        val wasConnected = connected.getAndSet(false)
        if (!wasConnected && v5 == null && v3 == null) return
        val c5 = v5
        v5 = null
        val c3 = v3
        v3 = null
        runCatchingCancellable {
            if (c5 != null) withTimeout(5_000L) { c5.disconnect().await() }
            if (c3 != null) withTimeout(5_000L) { c3.disconnect().await() }
        }
    }

    companion object {
        fun buildSslConfig(config: MqttConfig): MqttClientSslConfig? = when (config.tlsMode) {
            TlsMode.NONE -> null
            TlsMode.SYSTEM_CA -> MqttClientSslConfig.builder().build()
            TlsMode.CUSTOM_CA -> {
                val tmf = TlsSupport.buildCustomCaTrustManagerFactory(config.customCaPem.orEmpty())
                MqttClientSslConfig.builder().trustManagerFactory(tmf).build()
            }
            TlsMode.PINNED_LEAF_SHA256 -> {
                val pinned = TlsSupport.buildPinnedTrustManager(config.pinnedSha256.orEmpty())
                // Pinned self-signed certs on LAN brokers often use IP addresses or custom CNs;
                // the exact leaf SHA-256 fingerprint match is the cryptographic identity check.
                MqttClientSslConfig.builder()
                    .trustManagerFactory(SingleTrustManagerFactory(pinned))
                    .hostnameVerifier { _, _ -> true }
                    .build()
            }
        }
    }
}

/** Minimal [TrustManagerFactory] wrapper for a single pinned [X509TrustManager]. */
private class SingleTrustManagerFactory(private val tm: X509TrustManager) :
    TrustManagerFactory(
        object : TrustManagerFactorySpi() {
            override fun engineInit(ks: KeyStore?) = Unit
            override fun engineInit(spec: ManagerFactoryParameters?) = Unit
            override fun engineGetTrustManagers(): Array<javax.net.ssl.TrustManager> = arrayOf(tm)
        },
        null,
        "FieldTickPinned",
    )
