package app.fieldtick.integration.mqtt

import app.fieldtick.integration.schema.PrivacyOptions

/** MQTT protocol version supported by the client. */
enum class MqttProtocolVersion { V3_1_1, V5 }

/** TLS verification mode for broker connections. */
enum class TlsMode {
    /** Plaintext TCP (only recommended on a trusted loopback/LAN; UI shows a warning). */
    NONE,
    /** Standard TLS validated against the system trust store. */
    SYSTEM_CA,
    /** TLS validated against a user-supplied custom CA PEM certificate. */
    CUSTOM_CA,
    /** TLS requiring the server leaf certificate SHA-256 fingerprint to match [MqttConfig.pinnedSha256]. */
    PINNED_LEAF_SHA256,
}

/** Complete configuration for the MQTT publisher. Credentials are supplied separately in memory. */
data class MqttConfig(
    val enabled: Boolean = false,
    val host: String = "",
    val port: Int = 8883,
    val protocolVersion: MqttProtocolVersion = MqttProtocolVersion.V5,
    val tlsMode: TlsMode = TlsMode.SYSTEM_CA,
    val customCaPem: String? = null,
    val pinnedSha256: String? = null,
    val username: String = "",
    val password: String = "",
    val clientId: String = "fieldtick",
    val baseTopic: String = "fieldtick/phone",
    val qos: Int = 1,
    val retainState: Boolean = true,
    val keepAliveSeconds: Int = 30,
    val cleanSession: Boolean = true,
    val minReadingIntervalMs: Long = 1_000L,
    val queueCapacity: Int = 200,
    val publishReadings: Boolean = true,
    val publishAlarms: Boolean = true,
    val publishSessions: Boolean = true,
    val publishFinds: Boolean = false,
    val haDiscoveryEnabled: Boolean = true,
    val haDiscoveryPrefix: String = DEFAULT_HA_PREFIX,
    val haExpireAfterSeconds: Int = DEFAULT_HA_EXPIRE_AFTER_S,
    val phoneDeviceId: String = "fieldtick_phone",
    val phoneDeviceName: String = "FieldTick",
    val installSalt: String = "fieldtick",
    val privacy: PrivacyOptions = PrivacyOptions.STRICT,
    val backoffBaseMs: Long = 1_000L,
    val backoffMaxMs: Long = 60_000L,
    val backoffJitter: Double = 0.25,
    val connectTimeoutMs: Long = 10_000L,
    /** Additional opt-in required for finds whose persisted privacy flag is private. */
    val sharePrivateFindsViaMqtt: Boolean = false,
) {
    val sanitizedBaseTopic: String get() = baseTopic.trim().trim('/')
    val sanitizedHaPrefix: String get() = haDiscoveryPrefix.trim().trim('/').ifEmpty { DEFAULT_HA_PREFIX }
    val availabilityTopic: String get() = "$sanitizedBaseTopic/availability"
    val haBirthTopic: String get() = "$sanitizedHaPrefix/status"
    val clampedQos: Int get() = qos.coerceIn(0, 1)
    val useTls: Boolean get() = tlsMode != TlsMode.NONE

    fun brokerUri(): String {
        val scheme = if (useTls) "mqtts" else "mqtt"
        return "$scheme://${host.trim()}:$port"
    }

    /** Basic configuration validation (returns error message or null when valid). */
    fun validate(): String? {
        if (host.isBlank()) return "Broker host is empty"
        if (port !in 1..65535) return "Port must be between 1 and 65535"
        if (sanitizedBaseTopic.isEmpty()) return "Base topic is empty"
        if (sanitizedBaseTopic.contains('+') || sanitizedBaseTopic.contains('#')) return "Base topic cannot contain wildcards"
        if (tlsMode == TlsMode.CUSTOM_CA && customCaPem.isNullOrBlank()) return "Custom CA PEM is empty"
        if (tlsMode == TlsMode.PINNED_LEAF_SHA256 && TlsSupport.normalizeFingerprint(pinnedSha256).isEmpty()) {
            return "Pinned SHA-256 fingerprint is empty"
        }
        return null
    }

    companion object {
        const val DEFAULT_HA_PREFIX = "homeassistant"
        const val DEFAULT_HA_EXPIRE_AFTER_S = 120
    }
}

/** High-level connection lifecycle reported to Settings and Diagnostics. */
enum class MqttConnectionState {
    DISABLED,
    OFFLINE_NO_NETWORK,
    CONNECTING,
    CONNECTED,
    BACKING_OFF,
    ERROR,
}

/** Live observability snapshot for the MQTT publisher. */
data class MqttStatus(
    val connectionState: MqttConnectionState = MqttConnectionState.DISABLED,
    val brokerUri: String = "",
    val queuedCount: Int = 0,
    val publishedCount: Long = 0,
    val droppedCount: Long = 0,
    val lastPublishedMs: Long? = null,
    val lastError: String? = null,
    val discoveryPublished: Boolean = false,
    val reconnectAttempt: Int = 0,
)

/** Outcome of an explicit "Test connection" action from Settings. */
data class ConnectionTestResult(
    val ok: Boolean,
    val latencyMs: Long,
    val protocolVersion: MqttProtocolVersion,
    val tlsActive: Boolean,
    val detail: String,
    val errorKind: String? = null,
)
