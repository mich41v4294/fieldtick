package app.fieldtick.integrations

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import app.fieldtick.alarms.AlarmEventType
import app.fieldtick.alarms.AlarmKind
import app.fieldtick.engine.FindSummary
import app.fieldtick.engine.IntegrationSink
import app.fieldtick.engine.SurveyState
import app.fieldtick.integration.mqtt.ConnectionTestResult
import app.fieldtick.integration.mqtt.MqttIntegrationPublisher
import app.fieldtick.integration.schema.AlarmEventKind
import app.fieldtick.integration.schema.SessionEventKind
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AppSettings
import app.fieldtick.model.GeoFix
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Process-wide hub owning the Local Broadcast API sender and the MQTT / Home Assistant publisher.
 *
 * Implements [IntegrationSink] so [app.fieldtick.engine.SurveyEngine] has a single minimal hook
 * whose calls never block and never throw.
 */
class IntegrationHub(
    private val context: Context,
    private val scope: CoroutineScope,
    val prefsStore: IntegrationPrefsStore = IntegrationPrefsStore.get(context),
    val credentialStore: MqttCredentialStore = MqttCredentialStore.create(context),
    val broadcastSender: LocalBroadcastSender = LocalBroadcastSender(context),
    /** App settings supply the MQTT-only private-find opt-in; tests may omit it for the default OFF behavior. */
    private val settings: Flow<AppSettings> = emptyFlow(),
) : IntegrationSink {

    private val _prefs = MutableStateFlow(IntegrationPrefs())
    val prefs: StateFlow<IntegrationPrefs> = _prefs.asStateFlow()

    private val _secrets = MutableStateFlow(MqttSecrets())
    val secrets: StateFlow<MqttSecrets> = _secrets.asStateFlow()

    private val _localNetGranted = MutableStateFlow(isLocalNetworkPermissionGranted(context))

    val mqttPublisher = MqttIntegrationPublisher(
        scope = scope,
        onDiscoveryTopicsChanged = { topics ->
            scope.launch {
                runCatching { prefsStore.update { it.copy(haDiscoveryTopics = topics) } }
            }
        },
    )

    val status: StateFlow<IntegrationStatusSnapshot> = combine(
        broadcastSender.status,
        mqttPublisher.status,
        _localNetGranted,
    ) { bc, mq, localNet ->
        IntegrationStatusSnapshot(
            broadcast = bc,
            mqtt = mq,
            localNetworkPermissionGranted = localNet,
            localNetworkPermissionRequired = isLocalNetworkPermissionRequired(),
        )
    }.stateIn(scope, SharingStarted.Eagerly, IntegrationStatusSnapshot())

    @Volatile private var started = false
    @Volatile private var sharePrivateFindsViaMqtt = false
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    /** Initializes preferences, encrypted credentials, and network listener off the main thread. */
    fun start() {
        if (started) return
        started = true
        registerNetworkCallback()
        scope.launch {
            settings.collect { appSettings ->
                val enabled = appSettings.sharing.sharePrivateFindsViaMqtt
                if (enabled == sharePrivateFindsViaMqtt) return@collect
                sharePrivateFindsViaMqtt = enabled
                applyMqtt(_prefs.value, _secrets.value)
            }
        }
        scope.launch {
            val loadedSecrets = withContext(Dispatchers.IO) { credentialStore.load() }
            _secrets.value = loadedSecrets
            val initial = withContext(Dispatchers.IO) { prefsStore.ensureIdentity() }
            _prefs.value = initial
            applyAll(initial, loadedSecrets)
            prefsStore.prefs.collect { p ->
                _prefs.value = p
                applyAll(p, _secrets.value)
            }
        }
    }

    private fun applyAll(p: IntegrationPrefs, s: MqttSecrets) {
        broadcastSender.configure(p.broadcast)
        applyMqtt(p, s)
    }

    private fun applyMqtt(p: IntegrationPrefs, s: MqttSecrets) {
        mqttPublisher.configure(buildMqttConfig(p, s, sharePrivateFindsViaMqtt))
    }

    suspend fun updateBroadcast(transform: (BroadcastConfig) -> BroadcastConfig) {
        val next = withContext(Dispatchers.IO) {
            prefsStore.update { it.copy(broadcast = transform(it.broadcast)) }
        }
        _prefs.value = next
        broadcastSender.configure(next.broadcast)
    }

    suspend fun updateMqtt(transform: (MqttPrefsConfig) -> MqttPrefsConfig) {
        val next = withContext(Dispatchers.IO) {
            prefsStore.update { it.copy(mqtt = transform(it.mqtt)) }
        }
        _prefs.value = next
        applyMqtt(next, _secrets.value)
    }

    suspend fun updateSecrets(next: MqttSecrets) {
        withContext(Dispatchers.IO) { credentialStore.save(next) }
        _secrets.value = next
        applyMqtt(_prefs.value, next)
    }

    fun refreshPermissions() {
        _localNetGranted.value = isLocalNetworkPermissionGranted(context)
    }

    fun testBroadcast(): BroadcastTestResult = broadcastSender.sendTestBroadcast(_prefs.value.broadcast)

    suspend fun testMqttConnection(
        candidatePrefs: MqttPrefsConfig = _prefs.value.mqtt,
        candidateSecrets: MqttSecrets = _secrets.value,
    ): ConnectionTestResult = withContext(Dispatchers.IO) {
        val merged = _prefs.value.copy(mqtt = candidatePrefs)
        mqttPublisher.testConnection(buildMqttConfig(merged, candidateSecrets, sharePrivateFindsViaMqtt))
    }

    /** Removes HA discovery entities cleanly, disables MQTT, and deletes stored credentials. */
    suspend fun forgetMqttAndClear(): Boolean = withContext(Dispatchers.IO) {
        val cleared = mqttPublisher.forgetDiscoveryAndClear()
        credentialStore.clear()
        _secrets.value = MqttSecrets()
        val next = prefsStore.update {
            it.copy(
                mqtt = MqttPrefsConfig(),
                haDiscoveryTopics = emptySet(),
            )
        }
        _prefs.value = next
        applyMqtt(next, MqttSecrets())
        cleared
    }

    /** Lists candidate packages that advertise a receiver for `app.fieldtick.action.READING` (plus known automation apps). */
    fun discoverReceiverPackages(): List<Pair<String, String>> {
        val pm = context.packageManager
        val found = linkedMapOf<String, String>()
        runCatching {
            val intent = android.content.Intent(LocalBroadcastSender.ACTION_READING)
            @Suppress("DEPRECATION")
            val receivers = pm.queryBroadcastReceivers(intent, 0)
            for (info in receivers) {
                val pkg = info.activityInfo?.packageName ?: continue
                if (pkg == context.packageName) continue
                val label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(pkg)
                found[pkg] = label
            }
        }
        for (known in KNOWN_AUTOMATION_PACKAGES) {
            if (known in found) continue
            runCatching {
                val ai = pm.getApplicationInfo(known, 0)
                found[known] = pm.getApplicationLabel(ai).toString()
            }
        }
        return found.entries.sortedBy { it.value.lowercase() }.map { it.key to it.value }
    }

    // ---- IntegrationSink (never blocks, never throws) -------------------------------------------

    override fun onReading(state: SurveyState, fix: GeoFix?, fixFromDetector: Boolean) {
        runCatching {
            val ev = IntegrationEventMapper.reading(state, fix, fixFromDetector) ?: return
            broadcastSender.emit(ev)
            mqttPublisher.enqueue(ev, state.device?.storageKey ?: ev.detector.model)
        }.onFailure { Log.w(TAG, "integration reading failed", it) }
    }

    override fun onAlarmEvent(
        state: SurveyState,
        event: AlarmEventType,
        kind: AlarmKind,
        level: AlarmLevel,
        previousLevel: AlarmLevel,
        active: Boolean,
        acknowledged: Boolean,
        message: String,
        timestampMs: Long,
        fix: GeoFix?,
        fixFromDetector: Boolean,
    ) {
        runCatching {
            val wireEvent = when (event) {
                AlarmEventType.RAISED -> AlarmEventKind.RAISED
                AlarmEventType.ESCALATED -> AlarmEventKind.ESCALATED
                AlarmEventType.DEESCALATED -> AlarmEventKind.DEESCALATED
                AlarmEventType.REALERT -> AlarmEventKind.REALERT
                AlarmEventType.CLEARED -> AlarmEventKind.CLEARED
            }
            val ev = IntegrationEventMapper.alarm(
                state, wireEvent, kind.name, level, previousLevel, active, acknowledged, message, timestampMs, fix, fixFromDetector,
            )
            broadcastSender.emit(ev)
            mqttPublisher.enqueue(ev, state.device?.storageKey ?: ev.detector.model)
        }.onFailure { Log.w(TAG, "integration alarm failed", it) }
    }

    override fun onAlarmAcknowledged(
        state: SurveyState,
        level: AlarmLevel,
        timestampMs: Long,
        fix: GeoFix?,
        fixFromDetector: Boolean,
    ) {
        runCatching {
            val ev = IntegrationEventMapper.alarm(
                state, AlarmEventKind.ACKNOWLEDGED, "all", level, level, level != AlarmLevel.NONE, true,
                state.alarms.top?.text.orEmpty(), timestampMs, fix, fixFromDetector,
            )
            broadcastSender.emit(ev)
            mqttPublisher.enqueue(ev, state.device?.storageKey ?: ev.detector.model)
        }.onFailure { Log.w(TAG, "integration ack failed", it) }
    }

    override fun onSessionEvent(
        state: SurveyState,
        event: String,
        sessionId: Long,
        startedAtMs: Long?,
        timestampMs: Long,
        fix: GeoFix?,
        fixFromDetector: Boolean,
    ) {
        runCatching {
            val kind = when (event) {
                "started" -> SessionEventKind.STARTED
                "resumed" -> SessionEventKind.RESUMED
                else -> SessionEventKind.STOPPED
            }
            val ev = IntegrationEventMapper.session(state, kind, sessionId, startedAtMs, timestampMs, fix, fixFromDetector)
            broadcastSender.emit(ev)
            mqttPublisher.enqueue(ev, state.device?.storageKey ?: ev.detector.model)
        }.onFailure { Log.w(TAG, "integration session failed", it) }
    }

    override fun onFind(state: SurveyState, find: FindSummary, fixFromDetector: Boolean) {
        // Find publishing is opt-in per transport, but a private find is never implicitly shared by
        // either one. The engine propagates the persisted Find.isPrivate flag in FindSummary; making
        // the find public is the explicit share action.
        if (find.isPrivate) return
        runCatching {
            val ev = IntegrationEventMapper.find(state, find, fixFromDetector)
            broadcastSender.emit(ev)
            // Do not return early for private finds: local broadcasts keep their existing behavior.
            // The publisher applies the same MQTT-only privacy opt-in for direct callers as well.
            if (!find.isPrivate || sharePrivateFindsViaMqtt) {
                mqttPublisher.enqueue(ev, state.device?.storageKey ?: ev.detector.model)
            }
        }.onFailure { Log.w(TAG, "integration find failed", it) }
    }

    private fun registerNetworkCallback() {
        runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
            val active = cm.activeNetwork
            val caps = active?.let { cm.getNetworkCapabilities(it) }
            mqttPublisher.setNetworkAvailable(caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true || caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true || caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true)
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    mqttPublisher.setNetworkAvailable(true)
                }

                override fun onLost(network: Network) {
                    val still = cm.activeNetwork != null
                    mqttPublisher.setNetworkAvailable(still)
                }
            }
            cm.registerDefaultNetworkCallback(cb)
            networkCallback = cb
        }
    }

    companion object {
        private const val TAG = "IntegrationHub"
        /** Android 17 (API 37) runtime permission required for LAN TCP/UDP traffic (e.g. local MQTT brokers). */
        const val PERMISSION_ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

        val KNOWN_AUTOMATION_PACKAGES = listOf(
            "net.dinglisch.android.taskerm",
            "com.arlosoft.macrodroid",
            "com.llamalab.automate",
            "io.homeassistant.companion.android",
            "io.homeassistant.companion.android.minimal",
        )

        fun isLocalNetworkPermissionRequired(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= 37

        fun isLocalNetworkPermissionGranted(context: Context, sdk: Int = Build.VERSION.SDK_INT): Boolean =
            if (!isLocalNetworkPermissionRequired(sdk)) {
                true
            } else {
                ContextCompat.checkSelfPermission(context, PERMISSION_ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
            }
    }
}
