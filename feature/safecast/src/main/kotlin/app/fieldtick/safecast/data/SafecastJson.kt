package app.fieldtick.safecast.data

import app.fieldtick.community.data.CommunityNames
import app.fieldtick.community.data.CommunityPoint
import app.fieldtick.community.data.CommunityPointDetail
import app.fieldtick.community.data.CommunityRouteDetail
import app.fieldtick.community.data.CommunitySearchHit
import app.fieldtick.community.data.RecordKind
import app.fieldtick.community.data.RouteSample
import app.fieldtick.map.GeoBounds
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** One bGeigie import's metadata (`/bgeigie_imports/{id}.json`). */
data class SafecastImport(
    val id: Long,
    val name: String?,
    val description: String?,
    val cities: String?,
    val credits: String?,
    val createdMs: Long?,
    val measurementsCount: Int?,
)

/**
 * Lenient parsers for api.safecast.org JSON.
 *
 * Measurements (`Measurement#serializable_hash`): `id, value, height, user_id, unit, device_id,
 * location_name, original_id, captured_at, devicetype_id, sensor_id, channel_id, station_id,
 * measurement_import_id, latitude, longitude`, as a bare array (no envelope). Numbers may be
 * integers or doubles; ids may be null. Readings with unusable coordinates, negative values or a
 * unit that is not a dose rate are skipped; one bad item never fails the list.
 * `captured_at` is UTC (ISO-8601 from Rails; the `yyyy/MM/dd HH:mm:ss Z` display form is accepted too).
 */
object SafecastJson {
    private val json = Json { isLenient = true; ignoreUnknownKeys = true }

    fun parse(text: String): JsonElement = json.parseToJsonElement(text.trimStart('\uFEFF'))

    /** Readings of a list answer; [clip] drops what lies outside the box asked for (circle query). */
    fun measurements(text: String, clip: GeoBounds? = null): List<CommunityPoint> {
        val arr = when (val root = parse(text)) {
            is JsonArray -> root
            is JsonObject -> (root["measurements"] as? JsonArray) ?: (root["data"] as? JsonArray) ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        return arr.mapNotNull { (it as? JsonObject)?.let(::measurement) }.filter { p ->
            clip == null || (p.lat >= clip.south && p.lat <= clip.north && p.lon >= clip.west && p.lon <= clip.east)
        }
    }

    fun measurement(o: JsonObject): CommunityPoint? = runCatching {
        val id = o.long("id") ?: return null
        val lat = o.double("latitude") ?: return null
        val lon = o.double("longitude") ?: return null
        if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0 || (lat == 0.0 && lon == 0.0)) return null
        val value = o.double("value")?.takeIf { it.isFinite() && it >= 0 } ?: return null
        val deviceId = o.long("device_id")
        val reading = SafecastUnits.reading(value, o.string("unit"), deviceId) ?: return null
        val importId = o.long("measurement_import_id")
        CommunityPoint(
            id = id,
            lat = lat,
            lon = lon,
            reading = reading,
            title = CommunityNames.normalise(o.string("location_name")),
            imageUrl = null,
            thumbUrl = null,
            createdMs = time(o.string("captured_at")),
            device = SafecastUnits.deviceName(deviceId) ?: if (importId != null) "bGeigie" else null,
            temporary = false,
            obsolete = false,
            routeId = importId,
            author = o.long("user_id")?.let { "#$it" },
        )
    }.getOrNull()

    fun pointDetail(p: CommunityPoint): CommunityPointDetail = CommunityPointDetail(
        id = p.id, title = p.title, reading = p.reading, createdMs = p.createdMs, comment = null,
        lat = p.lat, lon = p.lon, elevationM = null, device = p.device, radiation = null, measureLength = null,
        locationName = p.title, authorNick = p.author, labels = emptyList(), photos = emptyList(),
        temporary = false, obsolete = false, routeId = p.routeId,
    )

    /** `/measurements/{id}.json`: a single object. */
    fun singleMeasurement(text: String): CommunityPoint? = (parse(text) as? JsonObject)?.let(::measurement)

    fun import(text: String): SafecastImport? {
        val o = parse(text) as? JsonObject ?: return null
        val id = o.long("id") ?: return null
        return SafecastImport(
            id = id,
            name = o.string("name")?.takeIf { it.isNotBlank() } ?: o.string("source")?.substringAfterLast('/'),
            description = o.string("description")?.takeIf { it.isNotBlank() },
            cities = o.string("cities")?.takeIf { it.isNotBlank() },
            credits = o.string("credits")?.takeIf { it.isNotBlank() },
            createdMs = time(o.string("created_at")),
            measurementsCount = o.long("measurements_count")?.toInt(),
        )
    }

    /** Search answer of `/bgeigie_imports.json?q=` as route hits (no coordinates in the list). */
    fun importHits(text: String): List<CommunitySearchHit> {
        val arr = parse(text) as? JsonArray ?: return emptyList()
        return arr.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val id = o.long("id") ?: return@mapNotNull null
            if (o.bool("rejected") == true) return@mapNotNull null
            val title = listOfNotNull(o.string("name")?.takeIf { it.isNotBlank() }, o.string("cities")?.takeIf { it.isNotBlank() })
                .joinToString(" · ").ifEmpty { "bGeigie #$id" }
            CommunitySearchHit(RecordKind.ROUTE, id, title, null, null)
        }
    }

    /** One import as a route: its readings (one page, capture order) plus optional metadata. */
    fun routeDetail(id: Long, measurementsText: String, meta: SafecastImport?): CommunityRouteDetail =
        routeDetailFromPoints(id, measurements(measurementsText), meta)

    /**
     * Build the same route from readings already loaded in a viewport. This is also the offline
     * fallback when the import endpoints cannot be reached; the normal detail request still prefers
     * the complete import response.
     */
    fun routeFromPoints(id: Long, points: List<CommunityPoint>, meta: SafecastImport? = null): CommunityRouteDetail =
        routeDetailFromPoints(id, points.filter { it.routeId == id }, meta)

    private fun routeDetailFromPoints(id: Long, points: List<CommunityPoint>, meta: SafecastImport?): CommunityRouteDetail {
        val pts = points.sortedBy { it.createdMs ?: 0L }
        // NaN is the map's existing "unknown value" marker; keep the geometry instead of dropping
        // a drive whose detector has no documented µSv/h conversion.
        val samples = pts.map { p -> RouteSample(p.lat, p.lon, p.reading.microSvH ?: Double.NaN, p.createdMs) }
        val vals = samples.map { it.microSvH }.filter { it.isFinite() }
        val t0 = samples.firstNotNullOfOrNull { it.timeMs }
        val t1 = samples.lastOrNull { it.timeMs != null }?.timeMs
        return CommunityRouteDetail(
            id = id,
            name = meta?.name ?: "bGeigie #$id",
            description = meta?.description,
            createdMs = t0 ?: meta?.createdMs,
            authorNick = meta?.credits,
            device = pts.firstNotNullOfOrNull { it.device } ?: "bGeigie",
            locationName = meta?.cities,
            minMicroSvH = vals.minOrNull(),
            maxMicroSvH = vals.maxOrNull(),
            avgMicroSvH = if (vals.isEmpty()) null else vals.average(),
            durationS = if (t0 != null && t1 != null && t1 > t0) (t1 - t0) / 1000.0 else null,
            pointsCount = samples.size,
            samples = samples,
            // One page only: say so instead of presenting a partial max as the drive's max.
            truncatedFrom = meta?.measurementsCount?.takeIf { it > samples.size },
        )
    }

    private val SLASHED = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm:ss Z")
    private val SPACED = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    /** Epoch ms of a Safecast timestamp (UTC when no zone is given), or null. */
    fun time(s: String?): Long? {
        val t = s?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        runCatching { return OffsetDateTime.parse(t).toInstant().toEpochMilli() }
        runCatching { return Instant.parse(t).toEpochMilli() }
        runCatching { return OffsetDateTime.parse(t, SLASHED).toInstant().toEpochMilli() }
        runCatching { return LocalDateTime.parse(t.take(19), SPACED).toInstant(ZoneOffset.UTC).toEpochMilli() }
        runCatching { return LocalDateTime.parse(t.take(19)).toInstant(ZoneOffset.UTC).toEpochMilli() }
        return null
    }

    // ---- lenient field access ----------------------------------------------------------------------

    private fun JsonObject.prim(k: String): JsonPrimitive? = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }

    private fun JsonObject.string(k: String): String? = prim(k)?.content

    private fun JsonObject.double(k: String): Double? = prim(k)?.content?.replace(',', '.')?.toDoubleOrNull()

    private fun JsonObject.long(k: String): Long? = prim(k)?.content?.let { it.toLongOrNull() ?: it.toDoubleOrNull()?.toLong() }

    private fun JsonObject.bool(k: String): Boolean? = prim(k)?.content?.lowercase()?.let { it == "true" || it == "1" }
}
