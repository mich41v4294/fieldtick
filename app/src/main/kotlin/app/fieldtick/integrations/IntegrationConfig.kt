package app.fieldtick.integrations

import app.fieldtick.detector.DetectorSensorKind
import app.fieldtick.detector.InstalledDrivers
import app.fieldtick.engine.AlarmItem
import app.fieldtick.engine.DeviceInfo
import app.fieldtick.engine.FindSummary
import app.fieldtick.engine.SurveyState
import app.fieldtick.integration.mqtt.MqttConfig
import app.fieldtick.integration.mqtt.MqttProtocolVersion
import app.fieldtick.integration.mqtt.MqttStatus
import app.fieldtick.integration.mqtt.TlsMode
import app.fieldtick.integration.schema.AlarmEvent
import app.fieldtick.integration.schema.AlarmEventKind
import app.fieldtick.integration.schema.DetectorPayload
import app.fieldtick.integration.schema.FindEvent
import app.fieldtick.integration.schema.LocationPayload
import app.fieldtick.integration.schema.LocationSource
import app.fieldtick.integration.schema.PrivacyOptions
import app.fieldtick.integration.schema.ReadingEvent
import app.fieldtick.integration.schema.SensorKind
import app.fieldtick.integration.schema.SessionEvent
import app.fieldtick.integration.schema.SessionEventKind
import app.fieldtick.integration.schema.WireAlarmLevel
import app.fieldtick.integration.schema.WireLinkState
import app.fieldtick.integration.schema.WireTrend
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.GeoFix
import app.fieldtick.model.LinkState
import app.fieldtick.model.Trend

/** Broadcast delivery mode for the Local Broadcast API. */
enum class BroadcastDeliveryMode {
    /** Implicit broadcast (Tasker / MacroDroid / Automate / HA Companion). */
    OPEN,
    /** Explicit `Intent.setPackage(pkg)` to each user-selected package (Android 14+ friendly). */
    ALLOW_LIST,
    /** Broadcast gated by custom permission `app.fieldtick.permission.RECEIVE_DATA`. */
    PERMISSION,
}

/** Persisted configuration for local Android broadcasts. */
data class BroadcastConfig(
    val enabled: Boolean = false,
    val deliveryMode: BroadcastDeliveryMode = BroadcastDeliveryMode.ALLOW_LIST,
    val allowedPackages: Set<String> = emptySet(),
    val minIntervalMs: Long = 1_000L,
    val emitReadings: Boolean = true,
    val emitAlarms: Boolean = true,
    val emitSessions: Boolean = true,
    /** OFF by default; never auto-public. */
    val emitFinds: Boolean = false,
    val privacy: PrivacyOptions = PrivacyOptions.STRICT,
)

/** Non-secret persisted MQTT settings. Username/password/custom CA live in [MqttCredentialStore]. */
data class MqttPrefsConfig(
    val enabled: Boolean = false,
    val host: String = "",
    val port: Int = 8883,
    val protocolVersion: MqttProtocolVersion = MqttProtocolVersion.V5,
    val tlsMode: TlsMode = TlsMode.SYSTEM_CA,
    val pinnedSha256: String = "",
    val clientId: String = "",
    val baseTopic: String = "",
    val qos: Int = 1,
    val retainState: Boolean = true,
    val minReadingIntervalMs: Long = 1_000L,
    val publishReadings: Boolean = true,
    val publishAlarms: Boolean = true,
    val publishSessions: Boolean = true,
    /** OFF by default; never auto-public. */
    val publishFinds: Boolean = false,
    val haDiscoveryEnabled: Boolean = true,
    val haDiscoveryPrefix: String = MqttConfig.DEFAULT_HA_PREFIX,
    val haExpireAfterSeconds: Int = MqttConfig.DEFAULT_HA_EXPIRE_AFTER_S,
    val privacy: PrivacyOptions = PrivacyOptions.STRICT,
)

/** Combined non-secret integration preferences (stored in dedicated backup-excluded DataStore). */
data class IntegrationPrefs(
    val installSalt: String = "",
    val phoneDeviceId: String = "",
    val broadcast: BroadcastConfig = BroadcastConfig(),
    val mqtt: MqttPrefsConfig = MqttPrefsConfig(),
    val haDiscoveryTopics: Set<String> = emptySet(),
)

/** Secret MQTT credentials stored encrypted in `noBackupFilesDir`. */
data class MqttSecrets(
    val username: String = "",
    val password: String = "",
    val customCaPem: String = "",
)

/** Live broadcast observability snapshot. */
data class BroadcastStatus(
    val enabled: Boolean = false,
    val sentCount: Long = 0,
    val rateLimitedCount: Long = 0,
    val lastSentMs: Long? = null,
    val lastError: String? = null,
)

/** Combined live status shown in Settings › Integrations and Diagnostics. */
data class IntegrationStatusSnapshot(
    val broadcast: BroadcastStatus = BroadcastStatus(),
    val mqtt: MqttStatus = MqttStatus(),
    val localNetworkPermissionGranted: Boolean = true,
    val localNetworkPermissionRequired: Boolean = false,
)

/** Detailed result of clicking "Test broadcast". */
data class BroadcastTestResult(
    val ok: Boolean,
    val deliveredTargets: Int,
    val mode: BroadcastDeliveryMode,
    val detail: String,
)

/** Pure mappers from FieldTick domain/engine state to stable v1 schema events. */
object IntegrationEventMapper {
    fun toDetector(d: DeviceInfo?): DetectorPayload {
        if (d == null) {
            return DetectorPayload(
                driver = "unknown",
                vendor = "",
                model = "unknown",
                sensorKind = SensorKind.UNKNOWN,
            )
        }
        return DetectorPayload(
            driver = d.driverId,
            vendor = d.vendor,
            model = d.model.ifBlank { "unknown" },
            sensorKind = InstalledDrivers.sensorKindOf(d.driverId).toWire(),
            firmware = d.firmware.takeIf { it.isNotBlank() },
            serial = d.serial.takeIf { it.isNotBlank() },
            simulated = d.simulated,
        )
    }

    private fun DetectorSensorKind.toWire(): SensorKind = when (this) {
        DetectorSensorKind.GEIGER -> SensorKind.GEIGER
        DetectorSensorKind.SCINTILLATOR -> SensorKind.SCINTILLATOR
        DetectorSensorKind.SEMICONDUCTOR -> SensorKind.SEMICONDUCTOR
        DetectorSensorKind.UNKNOWN -> SensorKind.UNKNOWN
    }

    fun toLocation(fix: GeoFix?, fromDetector: Boolean): LocationPayload? {
        if (fix == null || !fix.lat.isFinite() || !fix.lon.isFinite()) return null
        return LocationPayload(
            lat = fix.lat,
            lon = fix.lon,
            accuracy_m = fix.accuracyM.toDouble().takeIf { it.isFinite() && it >= 0.0 && it < 9_000.0 },
            alt_m = fix.altitudeM?.takeIf { it.isFinite() },
            source = if (fromDetector) LocationSource.DETECTOR else LocationSource.PHONE,
        )
    }

    fun toWireLink(link: LinkState): WireLinkState = when (link) {
        LinkState.DISCONNECTED -> WireLinkState.DISCONNECTED
        LinkState.SCANNING -> WireLinkState.SCANNING
        LinkState.CONNECTING -> WireLinkState.CONNECTING
        LinkState.CONNECTED -> WireLinkState.CONNECTED
        LinkState.RECONNECTING -> WireLinkState.RECONNECTING
        LinkState.NO_DATA -> WireLinkState.NO_DATA
    }

    fun toWireAlarm(level: AlarmLevel): WireAlarmLevel = when (level) {
        AlarmLevel.NONE -> WireAlarmLevel.NONE
        AlarmLevel.NOTICE -> WireAlarmLevel.NOTICE
        AlarmLevel.WARNING -> WireAlarmLevel.WARNING
        AlarmLevel.DANGER -> WireAlarmLevel.DANGER
        AlarmLevel.CONNECTION_LOST -> WireAlarmLevel.CONNECTION_LOST
    }

    fun toWireTrend(trend: Trend): WireTrend = when (trend) {
        Trend.FALLING -> WireTrend.FALLING
        Trend.STEADY -> WireTrend.STEADY
        Trend.RISING -> WireTrend.RISING
    }

    fun reading(state: SurveyState, fix: GeoFix?, fromDetector: Boolean): ReadingEvent? {
        val r = state.reading ?: return null
        val dev = state.device
        return ReadingEvent(
            timestampMs = r.wallMs,
            doseRate_uSvh = r.doseRateMicroSvH.takeIf { it.isFinite() && it >= 0.0 },
            doseRateDerived = dev?.doseRateDerived == true,
            countRate_cps = r.cps.takeIf { it.isFinite() && it >= 0.0 },
            countRateErr_pct = r.cpsErrPct.takeIf { it.isFinite() && it >= 0.0 },
            dose_uSv = state.sessionDoseMicroSv.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
            deviceDose_uSv = dev?.deviceDoseMicroSv?.takeIf { it.isFinite() && it >= 0.0 },
            ratio_bg = (r.smoothedRatio ?: r.ratio)?.takeIf { it.isFinite() && it >= 0.0 },
            sigma = r.sigma?.takeIf { it.isFinite() },
            trend = toWireTrend(r.trend),
            alarmLevel = toWireAlarm(state.alarms.level),
            link = toWireLink(state.link.state),
            readingStale = state.link.readingStale,
            battery_pct = dev?.batteryPct?.takeIf { it in 0..100 },
            charging = dev?.charging,
            temperature_C = dev?.temperatureC?.takeIf { it.isFinite() },
            detector = toDetector(dev),
            location = toLocation(fix, fromDetector),
            sessionId = state.recording.activeSessionId,
        )
    }

    fun alarm(
        state: SurveyState,
        event: AlarmEventKind,
        kind: String,
        level: AlarmLevel,
        previousLevel: AlarmLevel?,
        active: Boolean,
        acknowledged: Boolean,
        message: String,
        timestampMs: Long,
        fix: GeoFix?,
        fromDetector: Boolean,
    ): AlarmEvent {
        val r = state.reading
        return AlarmEvent(
            timestampMs = timestampMs,
            event = event,
            alarmLevel = toWireAlarm(level),
            previousLevel = previousLevel?.let(::toWireAlarm),
            kind = kind.lowercase(),
            active = active,
            acknowledged = acknowledged,
            message = message,
            doseRate_uSvh = r?.doseRateMicroSvH?.takeIf { it.isFinite() && it >= 0.0 },
            doseRateDerived = state.device?.doseRateDerived == true,
            countRate_cps = r?.cps?.takeIf { it.isFinite() && it >= 0.0 },
            ratio_bg = (r?.smoothedRatio ?: r?.ratio)?.takeIf { it.isFinite() && it >= 0.0 },
            sigma = r?.sigma?.takeIf { it.isFinite() },
            detector = toDetector(state.device),
            location = toLocation(fix, fromDetector),
            sessionId = state.recording.activeSessionId,
        )
    }

    fun session(
        state: SurveyState,
        event: SessionEventKind,
        sessionId: Long,
        startedAtMs: Long?,
        timestampMs: Long,
        fix: GeoFix?,
        fromDetector: Boolean,
    ): SessionEvent {
        val rec = state.recording
        return SessionEvent(
            timestampMs = timestampMs,
            event = event,
            sessionId = sessionId,
            startedAtMs = startedAtMs,
            samples = rec.samples.coerceAtLeast(0),
            dose_uSv = rec.sessionDoseMicroSv.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
            distance_m = rec.distanceM.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
            maxDoseRate_uSvh = rec.maxDoseRateMicroSvH.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
            maxCountRate_cps = rec.maxCps.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
            detector = toDetector(state.device),
            location = toLocation(fix, fromDetector),
        )
    }

    fun find(state: SurveyState, find: FindSummary, fromDetector: Boolean): FindEvent {
        val loc = if (find.lat != null && find.lon != null && find.lat!!.isFinite() && find.lon!!.isFinite()) {
            LocationPayload(
                lat = find.lat!!,
                lon = find.lon!!,
                source = if (fromDetector) LocationSource.DETECTOR else LocationSource.PHONE,
            )
        } else {
            null
        }
        return FindEvent(
            timestampMs = find.wallMs,
            findId = find.id,
            peakDoseRate_uSvh = find.peakDoseRateMicroSvH.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
            peakCountRate_cps = find.peakCps.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
            ratio_bg = find.ratio?.takeIf { it.isFinite() && it >= 0.0 },
            note = find.note.takeIf { it.isNotBlank() },
            detector = toDetector(state.device),
            location = loc,
            sessionId = state.recording.activeSessionId,
            isPrivate = find.isPrivate,
        )
    }
}

/** Merges non-secret [IntegrationPrefs] and decrypted [MqttSecrets] into a live [MqttConfig]. */
fun buildMqttConfig(
    prefs: IntegrationPrefs,
    secrets: MqttSecrets,
    sharePrivateFindsViaMqtt: Boolean = false,
): MqttConfig {
    val m = prefs.mqtt
    val phoneId = prefs.phoneDeviceId.ifBlank { "ft_phone" }
    val baseTopic = m.baseTopic.ifBlank { "fieldtick/$phoneId" }
    val clientId = m.clientId.ifBlank { "fieldtick-$phoneId" }
    return MqttConfig(
        enabled = m.enabled,
        host = m.host,
        port = m.port,
        protocolVersion = m.protocolVersion,
        tlsMode = m.tlsMode,
        customCaPem = secrets.customCaPem.takeIf { it.isNotBlank() },
        pinnedSha256 = m.pinnedSha256.takeIf { it.isNotBlank() },
        username = secrets.username,
        password = secrets.password,
        clientId = clientId,
        baseTopic = baseTopic,
        qos = m.qos,
        retainState = m.retainState,
        minReadingIntervalMs = m.minReadingIntervalMs,
        publishReadings = m.publishReadings,
        publishAlarms = m.publishAlarms,
        publishSessions = m.publishSessions,
        publishFinds = m.publishFinds,
        sharePrivateFindsViaMqtt = sharePrivateFindsViaMqtt,
        haDiscoveryEnabled = m.haDiscoveryEnabled,
        haDiscoveryPrefix = m.haDiscoveryPrefix,
        haExpireAfterSeconds = m.haExpireAfterSeconds,
        phoneDeviceId = phoneId,
        installSalt = prefs.installSalt.ifBlank { phoneId },
        privacy = m.privacy,
    )
}
