package app.fieldtick.ui.integrations

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.R
import app.fieldtick.integration.mqtt.MqttConnectionState
import app.fieldtick.integration.mqtt.MqttProtocolVersion
import app.fieldtick.integration.mqtt.TlsMode
import app.fieldtick.integration.schema.PrivacyOptions
import app.fieldtick.integrations.BroadcastConfig
import app.fieldtick.integrations.BroadcastDeliveryMode
import app.fieldtick.integrations.IntegrationHub
import app.fieldtick.integrations.IntegrationPrefs
import app.fieldtick.integrations.IntegrationStatusSnapshot
import app.fieldtick.integrations.MqttPrefsConfig
import app.fieldtick.integrations.MqttSecrets
import app.fieldtick.model.AppSettings
import app.fieldtick.settings.BroadcastModeUi
import app.fieldtick.settings.BroadcastSettingsUi
import app.fieldtick.settings.IntegrationsDiagnosticsUi
import app.fieldtick.settings.IntegrationsUiState
import app.fieldtick.settings.MqttProtoUi
import app.fieldtick.settings.MqttSettingsUi
import app.fieldtick.settings.MqttStatusUi
import app.fieldtick.settings.MqttTlsModeUi
import app.fieldtick.settings.ReceiverAppOption
import app.fieldtick.settings.TestResultUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** ViewModel backing Settings › Integrations. */
class IntegrationsViewModel(
    private val hub: IntegrationHub,
    appSettings: Flow<AppSettings>,
    private val messageText: (Int) -> String,
) : ViewModel() {

    private data class Transient(
        val apps: List<ReceiverAppOption> = emptyList(),
        val testingBroadcast: Boolean = false,
        val broadcastTest: TestResultUi? = null,
        val testingMqtt: Boolean = false,
        val mqttTest: TestResultUi? = null,
        val forgetting: Boolean = false,
    )

    private val transient = MutableStateFlow(Transient())
    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = _messages.receiveAsFlow()

    init {
        hub.start()
        refreshApps()
        hub.refreshPermissions()
    }

    val state: StateFlow<IntegrationsUiState> = combine(
        hub.prefs,
        hub.secrets,
        hub.status,
        transient,
        appSettings,
    ) { prefs, secrets, status, tr, settings ->
        IntegrationsUiState(
            gloveMode = settings.display.gloveMode,
            broadcast = prefs.broadcast.toUi(),
            mqtt = prefs.mqtt.toUi(secrets, prefs),
            status = status.toDiagnosticsUi(),
            availableApps = tr.apps,
            localNetworkPermissionRequired = status.localNetworkPermissionRequired,
            localNetworkPermissionGranted = status.localNetworkPermissionGranted,
            testingBroadcast = tr.testingBroadcast,
            broadcastTestResult = tr.broadcastTest,
            testingMqtt = tr.testingMqtt,
            mqttTestResult = tr.mqttTest,
            forgettingMqtt = tr.forgetting,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), IntegrationsUiState())

    fun refreshPermissions() = hub.refreshPermissions()

    fun refreshApps() {
        viewModelScope.launch {
            val apps = withContext(Dispatchers.IO) {
                runCatching { hub.discoverReceiverPackages() }.getOrDefault(emptyList())
                    .map { (pkg, label) -> ReceiverAppOption(pkg, label) }
            }
            transient.update { it.copy(apps = apps) }
        }
    }

    fun updateBroadcast(ui: BroadcastSettingsUi) {
        viewModelScope.launch {
            hub.updateBroadcast { ui.toDomain() }
        }
    }

    fun updateMqtt(ui: MqttSettingsUi) {
        viewModelScope.launch {
            hub.updateMqtt { ui.toDomain() }
        }
    }

    fun updateUsername(username: String) {
        viewModelScope.launch {
            val cur = hub.secrets.value
            hub.updateSecrets(cur.copy(username = username))
        }
    }

    fun updatePassword(password: String) {
        viewModelScope.launch {
            val cur = hub.secrets.value
            hub.updateSecrets(cur.copy(password = password))
        }
    }

    fun updateCustomCa(pem: String) {
        viewModelScope.launch {
            val cur = hub.secrets.value
            hub.updateSecrets(cur.copy(customCaPem = pem.trim()))
        }
    }

    fun testBroadcast() {
        if (transient.value.testingBroadcast) return
        transient.update { it.copy(testingBroadcast = true, broadcastTest = null) }
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { hub.testBroadcast() }
            transient.update {
                it.copy(
                    testingBroadcast = false,
                    broadcastTest = TestResultUi(res.ok, res.detail),
                )
            }
        }
    }

    fun testMqttConnection() {
        if (transient.value.testingMqtt) return
        transient.update { it.copy(testingMqtt = true, mqttTest = null) }
        viewModelScope.launch {
            val res = hub.testMqttConnection()
            transient.update {
                it.copy(
                    testingMqtt = false,
                    mqttTest = TestResultUi(res.ok, localizedValidationDetail(res.errorKind, res.detail)),
                )
            }
        }
    }

    /** The core MQTT module reports validation problems in English; show them in the app language. */
    private fun localizedValidationDetail(errorKind: String?, detail: String): String {
        if (errorKind != "validation") return localizedConnected(detail)
        val res = when (detail) {
            "Broker host is empty" -> R.string.ft_mqtt_err_host_empty
            "Port must be between 1 and 65535" -> R.string.ft_mqtt_err_port
            "Base topic is empty" -> R.string.ft_mqtt_err_topic_empty
            "Base topic cannot contain wildcards" -> R.string.ft_mqtt_err_topic_wildcard
            "Custom CA PEM is empty" -> R.string.ft_mqtt_err_ca_empty
            "Pinned SHA-256 fingerprint is empty" -> R.string.ft_mqtt_err_pin_empty
            else -> return detail
        }
        return messageText(res)
    }

    /** "Connected to mqtts://host:8883 (42 ms)" from the core module, in the app language. */
    private fun localizedConnected(detail: String): String {
        val m = Regex("""Connected to (\S+) \((\d+) ms\)""").matchEntire(detail) ?: return detail
        return messageText(R.string.ft_mqtt_connected).format(m.groupValues[1], m.groupValues[2].toInt())
    }

    fun forgetMqtt() {
        if (transient.value.forgetting) return
        transient.update { it.copy(forgetting = true) }
        viewModelScope.launch {
            val cleared = hub.forgetMqttAndClear()
            transient.update { it.copy(forgetting = false, mqttTest = null) }
            _messages.trySend(
                messageText(if (cleared) R.string.ft_integrations_cleared else R.string.ft_integrations_clear_failed),
            )
        }
    }

    companion object {
        fun factory(app: FieldTickApp): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                IntegrationsViewModel(
                    hub = app.graph.integrations,
                    appSettings = app.graph.settings,
                    messageText = app::getString,
                )
            }
        }
    }
}

internal fun IntegrationStatusSnapshot.toDiagnosticsUi(): IntegrationsDiagnosticsUi = IntegrationsDiagnosticsUi(
    broadcastEnabled = broadcast.enabled,
    broadcastSentCount = broadcast.sentCount,
    broadcastRateLimitedCount = broadcast.rateLimitedCount,
    broadcastLastError = broadcast.lastError,
    mqttState = when (mqtt.connectionState) {
        MqttConnectionState.DISABLED -> MqttStatusUi.DISABLED
        MqttConnectionState.OFFLINE_NO_NETWORK -> MqttStatusUi.OFFLINE
        MqttConnectionState.CONNECTING -> MqttStatusUi.CONNECTING
        MqttConnectionState.CONNECTED -> MqttStatusUi.CONNECTED
        MqttConnectionState.BACKING_OFF -> MqttStatusUi.BACKING_OFF
        MqttConnectionState.ERROR -> MqttStatusUi.ERROR
    },
    // No host configured yet: the URI would read "mqtts://:8883".
    mqttBrokerUri = mqtt.brokerUri.takeUnless { it.contains("://:") }.orEmpty(),
    mqttPublishedCount = mqtt.publishedCount,
    mqttQueuedCount = mqtt.queuedCount,
    mqttDroppedCount = mqtt.droppedCount,
    mqttReconnectAttempt = mqtt.reconnectAttempt,
    mqttDiscoveryPublished = mqtt.discoveryPublished,
    mqttLastError = mqtt.lastError,
)

private fun BroadcastConfig.toUi() = BroadcastSettingsUi(
    enabled = enabled,
    mode = when (deliveryMode) {
        BroadcastDeliveryMode.ALLOW_LIST -> BroadcastModeUi.ALLOW_LIST
        BroadcastDeliveryMode.OPEN -> BroadcastModeUi.OPEN
        BroadcastDeliveryMode.PERMISSION -> BroadcastModeUi.PERMISSION
    },
    allowedPackages = allowedPackages,
    minIntervalMs = minIntervalMs,
    emitReadings = emitReadings,
    emitAlarms = emitAlarms,
    emitSessions = emitSessions,
    emitFinds = emitFinds,
    includeSerial = privacy.includeSerial,
    includeLocation = privacy.includeLocation,
    coarsenMeters = privacy.locationCoarsenMeters,
)

private fun BroadcastSettingsUi.toDomain() = BroadcastConfig(
    enabled = enabled,
    deliveryMode = when (mode) {
        BroadcastModeUi.ALLOW_LIST -> BroadcastDeliveryMode.ALLOW_LIST
        BroadcastModeUi.OPEN -> BroadcastDeliveryMode.OPEN
        BroadcastModeUi.PERMISSION -> BroadcastDeliveryMode.PERMISSION
    },
    allowedPackages = allowedPackages,
    minIntervalMs = minIntervalMs,
    emitReadings = emitReadings,
    emitAlarms = emitAlarms,
    emitSessions = emitSessions,
    emitFinds = emitFinds,
    privacy = PrivacyOptions(
        includeSerial = includeSerial,
        includeLocation = includeLocation,
        locationCoarsenMeters = coarsenMeters,
    ),
)

private fun MqttPrefsConfig.toUi(secrets: MqttSecrets, prefs: IntegrationPrefs) = MqttSettingsUi(
    enabled = enabled,
    host = host,
    port = port,
    protocol = if (protocolVersion == MqttProtocolVersion.V5) MqttProtoUi.V5 else MqttProtoUi.V3_1_1,
    tlsMode = when (tlsMode) {
        TlsMode.SYSTEM_CA -> MqttTlsModeUi.SYSTEM_CA
        TlsMode.CUSTOM_CA -> MqttTlsModeUi.CUSTOM_CA
        TlsMode.PINNED_LEAF_SHA256 -> MqttTlsModeUi.PINNED_SHA256
        TlsMode.NONE -> MqttTlsModeUi.NONE
    },
    pinnedSha256 = pinnedSha256,
    usernameSet = secrets.username.isNotBlank(),
    passwordSet = secrets.password.isNotBlank(),
    customCaSet = secrets.customCaPem.isNotBlank(),
    clientId = clientId.ifBlank { prefs.phoneDeviceId.takeIf { it.isNotBlank() }?.let { "fieldtick-$it" }.orEmpty() },
    baseTopic = baseTopic.ifBlank { prefs.phoneDeviceId.takeIf { it.isNotBlank() }?.let { "fieldtick/$it" }.orEmpty() },
    qos = qos,
    retainState = retainState,
    minIntervalMs = minReadingIntervalMs,
    publishReadings = publishReadings,
    publishAlarms = publishAlarms,
    publishSessions = publishSessions,
    publishFinds = publishFinds,
    includeSerial = privacy.includeSerial,
    includeLocation = privacy.includeLocation,
    coarsenMeters = privacy.locationCoarsenMeters,
    haDiscoveryEnabled = haDiscoveryEnabled,
    haDiscoveryPrefix = haDiscoveryPrefix,
    haExpireAfterSeconds = haExpireAfterSeconds,
)

private fun MqttSettingsUi.toDomain() = MqttPrefsConfig(
    enabled = enabled,
    host = host,
    port = port,
    protocolVersion = if (protocol == MqttProtoUi.V5) MqttProtocolVersion.V5 else MqttProtocolVersion.V3_1_1,
    tlsMode = when (tlsMode) {
        MqttTlsModeUi.SYSTEM_CA -> TlsMode.SYSTEM_CA
        MqttTlsModeUi.CUSTOM_CA -> TlsMode.CUSTOM_CA
        MqttTlsModeUi.PINNED_SHA256 -> TlsMode.PINNED_LEAF_SHA256
        MqttTlsModeUi.NONE -> TlsMode.NONE
    },
    pinnedSha256 = pinnedSha256,
    clientId = clientId,
    baseTopic = baseTopic,
    qos = qos,
    retainState = retainState,
    minReadingIntervalMs = minIntervalMs,
    publishReadings = publishReadings,
    publishAlarms = publishAlarms,
    publishSessions = publishSessions,
    publishFinds = publishFinds,
    haDiscoveryEnabled = haDiscoveryEnabled,
    haDiscoveryPrefix = haDiscoveryPrefix,
    haExpireAfterSeconds = haExpireAfterSeconds,
    privacy = PrivacyOptions(
        includeSerial = includeSerial,
        includeLocation = includeLocation,
        locationCoarsenMeters = coarsenMeters,
    ),
)
