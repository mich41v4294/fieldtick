package app.fieldtick.integration.mqtt

import app.fieldtick.codec.JsonWriter
import app.fieldtick.integration.schema.AlarmEvent
import app.fieldtick.integration.schema.DetectorPayload
import app.fieldtick.integration.schema.FindEvent
import app.fieldtick.integration.schema.IntegrationEvent
import app.fieldtick.integration.schema.IntegrationIds
import app.fieldtick.integration.schema.IntegrationJson
import app.fieldtick.integration.schema.ReadingEvent
import app.fieldtick.integration.schema.SessionEvent
import app.fieldtick.integration.schema.WireAlarmLevel
import app.fieldtick.integration.schema.WireLinkState
import app.fieldtick.model.coroutines.runCatchingCancellable
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Manages the MQTT publishing lifecycle, Home Assistant auto-discovery, offline buffering,
 * exponential backoff reconnection, rate limiting, and privacy filtering.
 *
 * Non-blocking contract: [enqueue] never suspends and never blocks the calling thread (`SurveyEngine`).
 */
class MqttIntegrationPublisher(
    private val scope: CoroutineScope,
    private val transportFactory: MqttTransportFactory = MqttTransportFactory { HiveMqttTransport(it) },
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val monotonicMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val onDiscoveryTopicsChanged: ((Set<String>) -> Unit)? = null,
    initialKnownDiscoveryTopics: Set<String> = emptySet(),
) {
    private val _status = MutableStateFlow(MqttStatus())
    val status: StateFlow<MqttStatus> = _status.asStateFlow()

    @Volatile private var config: MqttConfig = MqttConfig()
    @Volatile private var networkAvailable: Boolean = true
    @Volatile private var queue = BoundedEventQueue<MqttOutbound>(MqttConfig().queueCapacity)
    @Volatile private var rateLimiter = EventRateLimiter(MqttConfig().minReadingIntervalMs)
    @Volatile private var activeTransport: MqttTransport? = null
    /** Config of the last successfully opened connection, retained for cleanup after reconfiguration. */
    @Volatile private var activeConfig: MqttConfig? = null

    private val knownDetectors = ConcurrentHashMap<String, DetectorPayload>()
    private val discoveryTopics = ConcurrentHashMap.newKeySet<String>().apply { addAll(initialKnownDiscoveryTopics) }
    private val wakeup = Channel<Unit>(Channel.CONFLATED)
    private var workerJob: Job? = null
    @Volatile private var reconnectRequested = false
    @Volatile private var birthRepublishRequested = false
    @Volatile private var removalRequested = false
    @Volatile private var lastPublishedMs: Long? = null
    @Volatile private var publishedCount = 0L

    /** Applies a new [MqttConfig]. Reconnects if broker settings changed; removes HA discovery when disabled. */
    fun configure(next: MqttConfig) {
        val prev = config
        // If a connection never opened, still retain the config which owned any discovery topics.
        if (prev.enabled && activeConfig == null) activeConfig = prev
        config = next
        if (prev.queueCapacity != next.queueCapacity) {
            queue = BoundedEventQueue(next.queueCapacity.coerceAtLeast(1))
        }
        if (prev.minReadingIntervalMs != next.minReadingIntervalMs) {
            rateLimiter = EventRateLimiter(next.minReadingIntervalMs)
        }
        if (!next.enabled) {
            if (prev.enabled && prev.haDiscoveryEnabled && discoveryTopics.isNotEmpty()) {
                removalRequested = true
            }
            _status.update {
                it.copy(
                    connectionState = MqttConnectionState.DISABLED,
                    brokerUri = next.brokerUri(),
                    queuedCount = queue.size,
                    droppedCount = queue.droppedCount,
                    discoveryPublished = false,
                    lastError = null,
                )
            }
            signal()
            ensureWorker()
            return
        }
        val err = next.validate()
        if (err != null) {
            _status.update {
                it.copy(connectionState = MqttConnectionState.ERROR, brokerUri = next.brokerUri(), lastError = err)
            }
            return
        }
        val brokerChanged = prev.host != next.host || prev.port != next.port ||
            prev.protocolVersion != next.protocolVersion || prev.tlsMode != next.tlsMode ||
            prev.customCaPem != next.customCaPem || prev.pinnedSha256 != next.pinnedSha256 ||
            prev.username != next.username || prev.password != next.password ||
            prev.clientId != next.clientId || prev.baseTopic != next.baseTopic ||
            prev.haDiscoveryPrefix != next.haDiscoveryPrefix ||
            prev.haDiscoveryEnabled != next.haDiscoveryEnabled ||
            prev.privacy != next.privacy || prev.publishFinds != next.publishFinds ||
            prev.sharePrivateFindsViaMqtt != next.sharePrivateFindsViaMqtt
        if (brokerChanged || !prev.enabled) {
            reconnectRequested = true
            rateLimiter.reset()
        }
        if (prev.haDiscoveryEnabled && !next.haDiscoveryEnabled && discoveryTopics.isNotEmpty()) {
            removalRequested = true
        }
        _status.update {
            it.copy(
                brokerUri = next.brokerUri(),
                connectionState = if (!networkAvailable) MqttConnectionState.OFFLINE_NO_NETWORK else it.connectionState,
            )
        }
        ensureWorker()
        signal()
    }

    /** Updates network reachability so reconnection pauses cleanly when offline. */
    fun setNetworkAvailable(available: Boolean) {
        if (networkAvailable == available) return
        networkAvailable = available
        if (config.enabled) {
            _status.update {
                it.copy(
                    connectionState = if (!available) MqttConnectionState.OFFLINE_NO_NETWORK else it.connectionState,
                )
            }
        }
        signal()
    }

    /**
     * Enqueues a FieldTick v1 [event] for MQTT delivery. Never blocks.
     * - Applies per-type toggles and privacy rules BEFORE buffering.
     * - Rate limits routine readings; alarms bypass rate limiting and are queued immediately.
     */
    fun enqueue(event: IntegrationEvent, storageKey: String = event.detector.serial ?: event.detector.model): Boolean {
        val cfg = config
        if (!cfg.enabled) return false
        when (event) {
            is ReadingEvent -> {
                if (!cfg.publishReadings) return false
                if (!rateLimiter.allow(monotonicMs())) return false
            }
            is AlarmEvent -> if (!cfg.publishAlarms) return false
            is SessionEvent -> if (!cfg.publishSessions) return false
            is FindEvent -> {
                if (!cfg.publishFinds) return false
                if (event.isPrivate && !cfg.sharePrivateFindsViaMqtt) return false
            }
        }
        val safe = cfg.privacy.applyTo(event)
        val detId = IntegrationIds.detectorId(safe.detector.driver, safe.detector.model, storageKey, cfg.installSalt)
        val isNewDetector = knownDetectors.put(detId, safe.detector) == null
        val qos = cfg.clampedQos
        val json = IntegrationJson.encode(safe, cfg.privacy).toByteArray(StandardCharsets.UTF_8)
        when (safe) {
            is ReadingEvent -> {
                enqueueOutbound(MqttOutbound(HomeAssistantDiscovery.readingTopic(cfg, detId), json, qos, cfg.retainState))
                val statusJson = buildStatusJson(safe).toByteArray(StandardCharsets.UTF_8)
                enqueueOutbound(MqttOutbound(HomeAssistantDiscovery.statusTopic(cfg, detId), statusJson, qos, cfg.retainState))
                safe.location?.let { loc ->
                    val locJson = buildLocationJson(loc.lat, loc.lon, loc.accuracy_m).toByteArray(StandardCharsets.UTF_8)
                    enqueueOutbound(MqttOutbound(HomeAssistantDiscovery.locationTopic(cfg, detId), locJson, qos, cfg.retainState))
                }
            }
            is AlarmEvent -> {
                // Alarms are event notifications: QoS 1, non-retained so reconnecting clients don't replay stale alerts.
                enqueueOutbound(MqttOutbound(HomeAssistantDiscovery.alarmTopic(cfg, detId), json, 1, retain = false))
            }
            is SessionEvent -> {
                enqueueOutbound(MqttOutbound(HomeAssistantDiscovery.sessionTopic(cfg), json, qos, cfg.retainState))
            }
            is FindEvent -> {
                enqueueOutbound(MqttOutbound(HomeAssistantDiscovery.findTopic(cfg, detId), json, qos, cfg.retainState))
                safe.location?.let { loc ->
                    val locJson = buildLocationJson(loc.lat, loc.lon, loc.accuracy_m).toByteArray(StandardCharsets.UTF_8)
                    enqueueOutbound(MqttOutbound(HomeAssistantDiscovery.locationTopic(cfg, detId), locJson, qos, cfg.retainState))
                }
            }
        }
        if (isNewDetector && cfg.haDiscoveryEnabled) {
            birthRepublishRequested = true
        }
        signal()
        return true
    }

    /**
     * Publishes empty retained discovery payloads for every known entity so Home Assistant removes them.
     * Suspends until sent (or times out if unreachable).
     */
    suspend fun forgetDiscoveryAndClear(timeoutMs: Long = 8_000L): Boolean {
        val topics = discoveryTopics.toList()
        if (topics.isEmpty()) return true
        val cfg = activeConfig ?: config
        if (cfg.validate() != null) {
            discoveryTopics.clear()
            onDiscoveryTopicsChanged?.invoke(emptySet())
            return false
        }
        val t = activeTransport?.takeIf { it.isConnected }
        return withTimeoutOrNull(timeoutMs) {
            val client = t ?: transportFactory.create(cfg).also { it.connect(cfg) }
            try {
                for (msg in HomeAssistantDiscovery.removalMessages(topics)) {
                    client.publish(MqttOutbound(msg.topic, ByteArray(0), qos = 1, retain = true))
                }
                if (t == null) {
                    client.publish(MqttOutbound(cfg.availabilityTopic, "offline".toByteArray(StandardCharsets.UTF_8), qos = 1, retain = true))
                    client.disconnect()
                }
                discoveryTopics.clear()
                onDiscoveryTopicsChanged?.invoke(emptySet())
                _status.update { it.copy(discoveryPublished = false) }
                true
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (t == null) runCatchingCancellable { client.disconnect() }
                false
            }
        } ?: false
    }

    /** Tests connectivity to [candidate] using a fresh short-lived client without disturbing the live link. */
    suspend fun testConnection(candidate: MqttConfig): ConnectionTestResult {
        val err = candidate.validate()
        if (err != null) {
            return ConnectionTestResult(false, 0L, candidate.protocolVersion, candidate.useTls, err, errorKind = "validation")
        }
        val start = monotonicMs()
        val testCfg = candidate.copy(clientId = "${candidate.clientId.ifBlank { "fieldtick" }}-test-${start and 0xFFFF}")
        val transport = transportFactory.create(testCfg)
        return try {
            transport.connect(testCfg)
            val latency = (monotonicMs() - start).coerceAtLeast(0L)
            transport.disconnect()
            ConnectionTestResult(
                ok = true,
                latencyMs = latency,
                protocolVersion = candidate.protocolVersion,
                tlsActive = candidate.useTls,
                detail = "Connected to ${candidate.brokerUri()} (${latency} ms)",
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            runCatchingCancellable { transport.disconnect() }
            val latency = (monotonicMs() - start).coerceAtLeast(0L)
            val msg = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            ConnectionTestResult(
                ok = false,
                latencyMs = latency,
                protocolVersion = candidate.protocolVersion,
                tlsActive = candidate.useTls,
                detail = msg,
                errorKind = e.javaClass.simpleName,
            )
        }
    }

    /** Gracefully disconnects, publishes `offline` availability, and stops the worker coroutine. */
    suspend fun shutdown() {
        val job = workerJob
        workerJob = null
        job?.cancel()
        activeTransport?.let { t ->
            val connectionCfg = activeConfig ?: config
            runCatchingCancellable {
                if (t.isConnected) {
                    t.publish(MqttOutbound(connectionCfg.availabilityTopic, "offline".toByteArray(StandardCharsets.UTF_8), 1, true))
                }
                t.disconnect()
            }
        }
        activeTransport = null
    }

    private fun enqueueOutbound(msg: MqttOutbound) {
        queue.offer(msg)
        _status.update { it.copy(queuedCount = queue.size, droppedCount = queue.droppedCount) }
    }

    private fun signal() {
        wakeup.trySend(Unit)
    }

    private fun ensureWorker() {
        if (workerJob?.isActive == true) return
        workerJob = scope.launch { workerLoop() }
    }

    private suspend fun workerLoop() {
        var attempt = 0
        while (scope.isActive) {
            val cfg = config
            if (!cfg.enabled) {
                val cleanupCfg = activeConfig ?: cfg
                if (removalRequested && discoveryTopics.isNotEmpty() && networkAvailable && cleanupCfg.validate() == null) {
                    removalRequested = false
                    runCatchingCancellable { removeDiscoveryWith(cleanupCfg) }
                }
                disconnectQuietly(publishOffline = true, cfg = cleanupCfg)
                _status.update {
                    it.copy(connectionState = MqttConnectionState.DISABLED, queuedCount = queue.size, droppedCount = queue.droppedCount)
                }
                wakeup.receive()
                continue
            }
            if (!networkAvailable) {
                disconnectQuietly(publishOffline = false, cfg = activeConfig ?: cfg)
                _status.update { it.copy(connectionState = MqttConnectionState.OFFLINE_NO_NETWORK, queuedCount = queue.size) }
                wakeup.receive()
                continue
            }
            if (reconnectRequested) {
                reconnectRequested = false
                disconnectQuietly(publishOffline = true, cfg = activeConfig ?: cfg)
                attempt = 0
            }
            var transport = activeTransport
            if (transport == null || !transport.isConnected) {
                _status.update {
                    it.copy(connectionState = MqttConnectionState.CONNECTING, brokerUri = cfg.brokerUri(), reconnectAttempt = attempt)
                }
                try {
                    val fresh = transportFactory.create(cfg)
                    fresh.onMessage = { topic, payload ->
                        if (topic == cfg.haBirthTopic && payload.toString(StandardCharsets.UTF_8).trim().equals("online", ignoreCase = true)) {
                            birthRepublishRequested = true
                            signal()
                        }
                    }
                    fresh.onDisconnected = { cause ->
                        activeTransport = null
                        _status.update {
                            it.copy(
                                connectionState = if (config.enabled) MqttConnectionState.BACKING_OFF else MqttConnectionState.DISABLED,
                                lastError = cause?.message ?: it.lastError,
                            )
                        }
                        signal()
                    }
                    fresh.connect(cfg)
                    activeConfig = cfg
                    activeTransport = fresh
                    transport = fresh
                    attempt = 0
                    // Announce online availability immediately (matches retained LWT).
                    fresh.publish(MqttOutbound(cfg.availabilityTopic, "online".toByteArray(StandardCharsets.UTF_8), 1, retain = true))
                    if (cfg.haDiscoveryEnabled) {
                        runCatchingCancellable { fresh.subscribe(cfg.haBirthTopic, 1) }
                        publishDiscovery(fresh, cfg)
                    } else if (removalRequested) {
                        removalRequested = false
                        removeDiscoveryOn(fresh)
                    }
                    _status.update {
                        it.copy(
                            connectionState = MqttConnectionState.CONNECTED,
                            lastError = null,
                            reconnectAttempt = 0,
                            queuedCount = queue.size,
                        )
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    activeTransport = null
                    val backoff = BackoffPolicy(cfg.backoffBaseMs, cfg.backoffMaxMs, cfg.backoffJitter).nextDelayMs(attempt)
                    attempt++
                    _status.update {
                        it.copy(
                            connectionState = MqttConnectionState.BACKING_OFF,
                            lastError = e.message?.takeIf { m -> m.isNotBlank() } ?: e.javaClass.simpleName,
                            reconnectAttempt = attempt,
                            queuedCount = queue.size,
                            droppedCount = queue.droppedCount,
                        )
                    }
                    withTimeoutOrNull(backoff) { wakeup.receive() }
                    continue
                }
            }
            if (removalRequested) {
                removalRequested = false
                runCatchingCancellable { removeDiscoveryOn(transport) }
            }
            if (birthRepublishRequested && cfg.haDiscoveryEnabled) {
                birthRepublishRequested = false
                runCatchingCancellable { publishDiscovery(transport, cfg) }
                    .onFailure { e -> _status.update { it.copy(lastError = "discovery: ${e.message}") } }
            }
            // Drain queued outbound messages without blocking the producer.
            var drainFailed = false
            while (true) {
                val msg = queue.poll() ?: break
                try {
                    transport.publish(msg)
                    publishedCount++
                    lastPublishedMs = clockMs()
                    _status.update {
                        it.copy(
                            publishedCount = publishedCount,
                            lastPublishedMs = lastPublishedMs,
                            queuedCount = queue.size,
                            droppedCount = queue.droppedCount,
                        )
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    queue.pushFrontIfSpace(msg)
                    activeTransport = null
                    runCatchingCancellable { transport.disconnect() }
                    _status.update {
                        it.copy(
                            connectionState = MqttConnectionState.BACKING_OFF,
                            lastError = e.message?.takeIf { m -> m.isNotBlank() } ?: e.javaClass.simpleName,
                            queuedCount = queue.size,
                            droppedCount = queue.droppedCount,
                        )
                    }
                    drainFailed = true
                    break
                }
            }
            if (drainFailed) {
                val backoff = BackoffPolicy(cfg.backoffBaseMs, cfg.backoffMaxMs, cfg.backoffJitter).nextDelayMs(attempt)
                attempt++
                withTimeoutOrNull(backoff) { wakeup.receive() }
                continue
            }
            // Wait until the next event, config change, birth message, or disconnect.
            wakeup.receive()
        }
    }

    private suspend fun publishDiscovery(transport: MqttTransport, cfg: MqttConfig) {
        if (knownDetectors.isEmpty()) return
        val newTopics = LinkedHashSet<String>()
        for ((detId, det) in knownDetectors) {
            for (msg in HomeAssistantDiscovery.buildMessages(cfg, detId, det)) {
                transport.publish(MqttOutbound(msg.topic, msg.payload.toByteArray(StandardCharsets.UTF_8), 1, retain = true))
                newTopics += msg.topic
            }
        }
        // Clean up any previously published topics that are no longer active (e.g. location/finds turned off).
        val stale = discoveryTopics - newTopics
        for (msg in HomeAssistantDiscovery.removalMessages(stale)) {
            transport.publish(MqttOutbound(msg.topic, ByteArray(0), 1, retain = true))
        }
        discoveryTopics.clear()
        discoveryTopics.addAll(newTopics)
        onDiscoveryTopicsChanged?.invoke(discoveryTopics.toSet())
        _status.update { it.copy(discoveryPublished = true) }
    }

    private suspend fun removeDiscoveryOn(transport: MqttTransport) {
        for (msg in HomeAssistantDiscovery.removalMessages(discoveryTopics)) {
            transport.publish(MqttOutbound(msg.topic, ByteArray(0), 1, retain = true))
        }
        discoveryTopics.clear()
        onDiscoveryTopicsChanged?.invoke(emptySet())
        _status.update { it.copy(discoveryPublished = false) }
    }

    private suspend fun removeDiscoveryWith(cfg: MqttConfig) {
        val existing = activeTransport?.takeIf { it.isConnected }
        val connectionCfg = activeConfig ?: cfg
        val t = existing ?: transportFactory.create(connectionCfg).also { it.connect(connectionCfg) }
        try {
            removeDiscoveryOn(t)
        } finally {
            if (existing == null) {
                runCatchingCancellable { t.disconnect() }
            }
        }
    }

    private suspend fun disconnectQuietly(publishOffline: Boolean, cfg: MqttConfig) {
        val t = activeTransport ?: return
        val connectionCfg = activeConfig ?: cfg
        activeTransport = null
        runCatchingCancellable {
            if (publishOffline && t.isConnected) {
                t.publish(MqttOutbound(connectionCfg.availabilityTopic, "offline".toByteArray(StandardCharsets.UTF_8), 1, retain = true))
            }
            t.disconnect()
        }
    }

    companion object {
        internal fun buildStatusJson(r: ReadingEvent): String = JsonWriter.buffered().apply {
            obj {
                field("timestamp", r.timestamp)
                field("timestampMs", r.timestampMs)
                field("link", r.link.wireName)
                field("readingStale", r.readingStale)
                field("alarmLevel", r.alarmLevel.wireName)
                field("alarmActive", r.alarmLevel != WireAlarmLevel.NONE && r.link != WireLinkState.DISCONNECTED)
                r.battery_pct?.let { field("battery_pct", it) }
                r.charging?.let { field("charging", it) }
                optionalNumber("temperature_C", r.temperature_C, 2)
                r.sessionId?.let { field("sessionId", it) }
            }
        }.toString()

        internal fun buildLocationJson(lat: Double, lon: Double, accuracyM: Double?): String = JsonWriter.buffered().apply {
            obj {
                number("latitude", lat, 6)
                number("longitude", lon, 6)
                optionalNumber("gps_accuracy", accuracyM, 1)
            }
        }.toString()
    }
}
