package app.fieldtick.integration.schema

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Stable v1 public integration contract for FieldTick (Local Broadcast API + MQTT / Home Assistant).
 *
 * Pure Kotlin JVM module with no Android or internal dependencies. Every unit-bearing field carries its unit
 * as a suffix (`_uSvh`, `_uSv`, `_cps`, `_pct`, `_m`, `_C`). Non-finite numbers (`NaN`, `±Infinity`) are
 * never emitted; optional unknown values serialize as JSON `null` or are omitted as documented in
 * `docs/integrations/SCHEMA.md` and enforced by `docs/integrations/schema/v1/`.
 */
object IntegrationSchema {
    const val VERSION: Int = 1

    const val SCHEMA_READING: String = "fieldtick.reading"
    const val SCHEMA_ALARM: String = "fieldtick.alarm"
    const val SCHEMA_SESSION: String = "fieldtick.session"
    const val SCHEMA_FIND: String = "fieldtick.find"

    private val ISO_UTC: DateTimeFormatter = DateTimeFormatter.ISO_INSTANT.withZone(ZoneOffset.UTC)

    fun formatIsoUtc(epochMs: Long): String = ISO_UTC.format(Instant.ofEpochMilli(epochMs))
}

/** Detector sensor physics classification on the wire. */
enum class SensorKind(val wireName: String) {
    GEIGER("geiger"),
    SCINTILLATOR("scintillator"),
    SEMICONDUCTOR("semiconductor"),
    UNKNOWN("unknown"),
}

/** Wire representation of link state. */
enum class WireLinkState(val wireName: String) {
    DISCONNECTED("disconnected"),
    SCANNING("scanning"),
    CONNECTING("connecting"),
    CONNECTED("connected"),
    RECONNECTING("reconnecting"),
    NO_DATA("no_data"),
}

/** Wire representation of alarm severity (ordered least → most urgent). */
enum class WireAlarmLevel(val wireName: String) {
    NONE("none"),
    NOTICE("notice"),
    WARNING("warning"),
    DANGER("danger"),
    CONNECTION_LOST("connection_lost"),
}

/** Wire representation of reading trend. */
enum class WireTrend(val wireName: String) {
    FALLING("falling"),
    STEADY("steady"),
    RISING("rising"),
}

/** Wire representation of an alarm lifecycle event. */
enum class AlarmEventKind(val wireName: String) {
    RAISED("raised"),
    ESCALATED("escalated"),
    DEESCALATED("deescalated"),
    REALERT("realert"),
    CLEARED("cleared"),
    ACKNOWLEDGED("acknowledged"),
}

/** Wire representation of a session lifecycle event. */
enum class SessionEventKind(val wireName: String) {
    STARTED("started"),
    RESUMED("resumed"),
    STOPPED("stopped"),
}

/** Origin of a location fix. */
enum class LocationSource(val wireName: String) {
    PHONE("phone"),
    DETECTOR("detector"),
}

/**
 * Detector metadata included on every integration event.
 *
 * [serial] is privacy-sensitive and MUST be omitted unless [PrivacyOptions.includeSerial] is `true`.
 */
data class DetectorPayload(
    val driver: String,
    val vendor: String,
    val model: String,
    val sensorKind: SensorKind,
    val firmware: String? = null,
    val serial: String? = null,
    val simulated: Boolean = false,
)

/**
 * Optional geographic position.
 *
 * Entirely excluded unless [PrivacyOptions.includeLocation] is `true`.
 */
data class LocationPayload(
    val lat: Double,
    val lon: Double,
    val accuracy_m: Double? = null,
    val alt_m: Double? = null,
    val source: LocationSource? = null,
    val coarsened_m: Int? = null,
)

/** Sealed supertype for all v1 FieldTick integration events. */
sealed interface IntegrationEvent {
    val schema: String
    val version: Int
    val timestampMs: Long
    val detector: DetectorPayload
    val location: LocationPayload?
    val sessionId: Long?

    val timestamp: String get() = IntegrationSchema.formatIsoUtc(timestampMs)
}

/** `fieldtick.reading` v1 — live measurement snapshot. */
data class ReadingEvent(
    override val timestampMs: Long,
    val doseRate_uSvh: Double?,
    val doseRateErr_pct: Double? = null,
    val doseRateDerived: Boolean = false,
    val countRate_cps: Double?,
    val countRateErr_pct: Double? = null,
    val dose_uSv: Double = 0.0,
    val deviceDose_uSv: Double? = null,
    val ratio_bg: Double? = null,
    val sigma: Double? = null,
    val trend: WireTrend = WireTrend.STEADY,
    val alarmLevel: WireAlarmLevel = WireAlarmLevel.NONE,
    val link: WireLinkState = WireLinkState.CONNECTED,
    val readingStale: Boolean = false,
    val battery_pct: Int? = null,
    val charging: Boolean? = null,
    val temperature_C: Double? = null,
    override val detector: DetectorPayload,
    override val location: LocationPayload? = null,
    override val sessionId: Long? = null,
) : IntegrationEvent {
    override val schema: String = IntegrationSchema.SCHEMA_READING
    override val version: Int = IntegrationSchema.VERSION
}

/** `fieldtick.alarm` v1 — alarm transition or acknowledgement. */
data class AlarmEvent(
    override val timestampMs: Long,
    val event: AlarmEventKind,
    val alarmLevel: WireAlarmLevel,
    val previousLevel: WireAlarmLevel? = null,
    val kind: String,
    val active: Boolean,
    val acknowledged: Boolean = false,
    val message: String,
    val doseRate_uSvh: Double? = null,
    val doseRateDerived: Boolean = false,
    val countRate_cps: Double? = null,
    val ratio_bg: Double? = null,
    val sigma: Double? = null,
    override val detector: DetectorPayload,
    override val location: LocationPayload? = null,
    override val sessionId: Long? = null,
) : IntegrationEvent {
    override val schema: String = IntegrationSchema.SCHEMA_ALARM
    override val version: Int = IntegrationSchema.VERSION
}

/** `fieldtick.session` v1 — recording session start / resume / stop. */
data class SessionEvent(
    override val timestampMs: Long,
    val event: SessionEventKind,
    override val sessionId: Long,
    val startedAtMs: Long? = null,
    val samples: Int = 0,
    val dose_uSv: Double = 0.0,
    val distance_m: Double = 0.0,
    val maxDoseRate_uSvh: Double = 0.0,
    val maxCountRate_cps: Double = 0.0,
    override val detector: DetectorPayload,
    override val location: LocationPayload? = null,
) : IntegrationEvent {
    override val schema: String = IntegrationSchema.SCHEMA_SESSION
    override val version: Int = IntegrationSchema.VERSION
    val startedAt: String? get() = startedAtMs?.let(IntegrationSchema::formatIsoUtc)
}

/** `fieldtick.find` v1 — user-marked find (OFF by default on every integration transport). */
data class FindEvent(
    override val timestampMs: Long,
    val findId: Long,
    val peakDoseRate_uSvh: Double,
    val peakCountRate_cps: Double,
    val ratio_bg: Double? = null,
    val note: String? = null,
    override val detector: DetectorPayload,
    override val location: LocationPayload? = null,
    override val sessionId: Long? = null,
    /** Delivery-only metadata; the stable v1 JSON payload does not serialize this flag. */
    val isPrivate: Boolean = false,
) : IntegrationEvent {
    override val schema: String = IntegrationSchema.SCHEMA_FIND
    override val version: Int = IntegrationSchema.VERSION
}

/**
 * Privacy filter applied before ANY event leaves FieldTick.
 *
 * Defaults are conservative: detector serial and location are excluded unless explicitly opted in.
 * When location is opted in, [locationCoarsenMeters] defaults to 500 m (snapped deterministically to a
 * grid cell centre, matching FieldTick's public sharing blur).
 */
data class PrivacyOptions(
    val includeSerial: Boolean = false,
    val includeLocation: Boolean = false,
    val locationCoarsenMeters: Int = DEFAULT_COARSEN_M,
) {
    /** Applies this privacy policy to [event], returning a new event safe to serialize and emit. */
    @Suppress("UNCHECKED_CAST")
    fun <T : IntegrationEvent> applyTo(event: T): T {
        val det = if (includeSerial) {
            event.detector.copy(serial = event.detector.serial?.takeIf { it.isNotBlank() })
        } else {
            event.detector.copy(serial = null)
        }
        val loc = if (includeLocation && event.location != null) {
            LocationCoarsener.coarsen(event.location!!, locationCoarsenMeters)
        } else {
            null
        }
        return when (event) {
            is ReadingEvent -> event.copy(detector = det, location = loc)
            is AlarmEvent -> event.copy(detector = det, location = loc)
            is SessionEvent -> event.copy(detector = det, location = loc)
            is FindEvent -> event.copy(detector = det, location = loc)
        } as T
    }

    companion object {
        const val DEFAULT_COARSEN_M: Int = 500
        val STRICT: PrivacyOptions = PrivacyOptions(includeSerial = false, includeLocation = false, locationCoarsenMeters = DEFAULT_COARSEN_M)
    }
}

/**
 * Deterministic coordinate coarsening matching FieldTick's `CoordinateBlur.blur`:
 * latitude is snapped to a cell centre first, then longitude is sized with `cos(snappedLat)` so
 * repeated points inside a cell always emit the exact same coordinate.
 */
object LocationCoarsener {
    const val METERS_PER_DEGREE: Double = 6_371_008.8 * PI / 180.0

    fun coarsen(location: LocationPayload, meters: Int): LocationPayload? {
        if (!location.lat.isFinite() || !location.lon.isFinite()) return null
        if (location.lat !in -90.0..90.0 || location.lon !in -180.0..180.0) return null
        val acc = location.accuracy_m?.takeIf { it.isFinite() && it >= 0.0 }
        val alt = location.alt_m?.takeIf { it.isFinite() }
        if (meters <= 0) {
            return location.copy(
                lat = roundTo(location.lat, 6),
                lon = roundTo(location.lon, 6),
                accuracy_m = acc?.let { roundTo(it, 1) },
                alt_m = alt?.let { roundTo(it, 1) },
                coarsened_m = null,
            )
        }
        val dLat = meters / METERS_PER_DEGREE
        val sLat = ((floor(location.lat / dLat) + 0.5) * dLat).coerceIn(-90.0 + dLat / 2.0, 90.0 - dLat / 2.0)
        val cosLat = max(cos(Math.toRadians(sLat)), 1e-6)
        val dLon = (meters / (METERS_PER_DEGREE * cosLat)).coerceAtMost(360.0)
        var sLon = (floor((location.lon + 180.0) / dLon) + 0.5) * dLon - 180.0
        if (sLon > 180.0) sLon -= 360.0
        if (sLon < -180.0) sLon += 360.0
        val decimals = when {
            meters >= 5_000 -> 2
            meters >= 500 -> 4
            meters >= 100 -> 5
            else -> 6
        }
        // Altitude is omitted when coarsening to avoid pinpointing terrain features inside a blurred cell.
        val effectiveAcc = acc?.let { max(it, meters / 2.0) } ?: (meters / 2.0)
        return location.copy(
            lat = roundTo(sLat, decimals),
            lon = roundTo(sLon, decimals),
            accuracy_m = roundTo(effectiveAcc, 1),
            alt_m = null,
            coarsened_m = meters,
        )
    }

    private fun roundTo(value: Double, decimals: Int): Double {
        val factor = 10.0.pow(decimals)
        return (value * factor).roundToLong() / factor
    }
}

/** Maps FieldTick driver ids / sensor descriptions to [SensorKind]. */
object SensorKindClassifier {
    fun classify(driverId: String, sensorDescription: String? = null): SensorKind {
        val desc = sensorDescription?.lowercase(Locale.ROOT).orEmpty()
        if (desc.isNotEmpty()) {
            when {
                desc.contains("gm") || desc.contains("geiger") || desc.contains("sbm") || desc.contains("lnd") -> return SensorKind.GEIGER
                desc.contains("csi") || desc.contains("gagg") || desc.contains("nai") || desc.contains("scint") || desc.contains("lyso") -> return SensorKind.SCINTILLATOR
                desc.contains("pin") || desc.contains("cdte") || desc.contains("czt") || desc.contains("semicond") || desc.contains("silicon") -> return SensorKind.SEMICONDUCTOR
            }
        }
        return when (driverId.lowercase(Locale.ROOT)) {
            "radiacode", "raysid", "simulator" -> SensorKind.SCINTILLATOR
            "bgeigie", "multigeiger" -> SensorKind.GEIGER
            "atom", "kc761", "scinticore" -> SensorKind.UNKNOWN
            else -> SensorKind.UNKNOWN
        }
    }
}

/** Stable, privacy-safe MQTT/Home Assistant identifier helpers. */
object IntegrationIds {
    /** Sanitizes an arbitrary label to MQTT/HA-safe lowercase `[a-z0-9_-]`. */
    fun slug(raw: String, maxLen: Int = 32): String {
        val cleaned = raw.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9_-]+"), "_")
            .trim('_', '-')
            .take(maxLen)
        return cleaned.ifEmpty { "device" }
    }

    /**
     * Generates a stable, privacy-safe identifier for a detector without exposing its hardware serial.
     * Combine with a per-install salt so identifiers cannot be correlated across installs.
     */
    fun detectorId(driver: String, model: String, storageKey: String, installSalt: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$installSalt|$driver|$storageKey".toByteArray(StandardCharsets.UTF_8))
        val shortHash = digest.take(4).joinToString("") { "%02x".format(it) }
        return "${slug(driver, 12)}_${slug(model, 12)}_$shortHash"
    }

    /** Generates a short stable device-id for the phone instance itself (`fieldtick/<device-id>`). */
    fun phoneDeviceId(installSalt: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("phone|$installSalt".toByteArray(StandardCharsets.UTF_8))
        return "ft_" + digest.take(6).joinToString("") { "%02x".format(it) }
    }
}
