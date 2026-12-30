package app.fieldtick.data.db

import androidx.room.Embedded
import androidx.room.Relation
import app.fieldtick.detector.DEFAULT_DRIVER

/** Session row plus derived counts, for the sessions list. */
data class SessionSummary(
    @Embedded val session: Session,
    val findCount: Int,
    val eventCount: Int,
)

/**
 * One chart bucket from [SampleDao.downsample]: an envelope (min/avg/max) of all samples whose
 * `wallMs` falls in the bucket. Plot `wallMs` (start of the first sample in the bucket) on X.
 */
data class ChartPoint(
    val bucket: Long,
    val wallMs: Long,
    val cpsAvg: Double,
    val cpsMin: Double,
    val cpsMax: Double,
    val doseAvg: Double,
    val doseMin: Double,
    val doseMax: Double,
    val n: Int,
)

/** Spatial aggregation of samples on a lat/lon grid, for heat maps. */
data class HeatCell(
    val cellLat: Long,
    val cellLon: Long,
    /** Centroid of the samples in the cell. */
    val lat: Double,
    val lon: Double,
    val doseMax: Double,
    val doseAvg: Double,
    val cpsMax: Double,
    val cpsAvg: Double,
    val n: Int,
)

/** Recomputation input for session stats. */
data class SessionAggregate(
    val n: Int,
    val maxWallMs: Long?,
    val maxDose: Double?,
    val maxCps: Double?,
)

/** A find with its (optional) linked rock measurement. */
data class FindWithRock(
    @Embedded val find: Find,
    @Relation(parentColumn = "rockMeasurementId", entityColumn = "id")
    val rock: RockMeasurement?,
)

/** List-screen projection of a spectrum (no counts BLOB decoding). */
data class SpectrumSummary(
    val id: Long,
    val uuid: String,
    val sessionId: Long?,
    val findId: Long?,
    val startWallMs: Long,
    val endWallMs: Long,
    val realTimeS: Double,
    val liveTimeS: Double?,
    val channels: Int,
    val totalCounts: Long,
    val deviceSerial: String,
    val deviceModel: String,
    val name: String,
    val note: String,
    val isBackground: Boolean,
    /** Detector driver id (schema v4). */
    val deviceDriver: String = DEFAULT_DRIVER,
    /** Per-device lookup key (schema v4); match backgrounds on this, not on [deviceSerial]. */
    val deviceKey: String = "",
)

/** A shared trip some finds were merged from (for the map's per-trip switches). */
data class OriginTrip(val uuid: String, val label: String)

/** A session merged from a shared trip (for drawing its track on the map). */
data class OriginSession(val id: Long, val tripUuid: String, val label: String)

/** A row id with its stable UUID (dedupe lookups for trip imports). */
data class UuidId(val id: Long, val uuid: String)

/** One event's time and payload (see [EventDao.payloadsOfKind]). */
data class EventPayloadRow(val sessionId: Long, val wallMs: Long, val payload: String)
