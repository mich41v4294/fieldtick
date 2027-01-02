package app.fieldtick.bfs.data

import app.fieldtick.bfs.R
import app.fieldtick.community.data.CommunityPoint
import app.fieldtick.community.data.CommunityPointDetail
import app.fieldtick.community.data.DoseUnits
import app.fieldtick.community.data.LenientTime
import app.fieldtick.community.data.PointFact
import app.fieldtick.community.data.PointFlag
import app.fieldtick.community.data.CommunityNames
import app.fieldtick.geo.Coordinates
import app.fieldtick.json.double
import app.fieldtick.json.int
import app.fieldtick.json.str
import app.fieldtick.map.GeoBounds
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** One probe as drawn on the map plus everything its sheet shows (so a tap needs no request). */
data class BfsStation(val point: CommunityPoint, val detail: CommunityPointDetail, val operating: Boolean, val validated: Boolean)

/**
 * Lenient parser for the BfS WFS GeoJSON answer (`opendata:odlinfo_odl_1h_latest`).
 *
 * Properties: `id` ("DEZ3181"), `kenn`, `plz`, `name`, `site_status` (1 = in operation), `site_status_text`,
 * `height_above_sea` (m), `start_measure` / `end_measure` (UTC ISO-8601), `value` (total, µSv/h),
 * `value_cosmic`, `value_terrestrial`, `unit`, `validated` (1 = validated, 2 = not yet), `duration` ("1h").
 * Coordinates are `[lon, lat]`. One bad feature never fails the list; a probe without a usable
 * position, id or value is skipped.
 */
object BfsJson {
    private val json = Json { isLenient = true; ignoreUnknownKeys = true }

    /** Station number out of "DEZ3181" (digits only, so it fits the shared Long id). */
    fun stationNumber(id: String?): Long? = id?.filter { it.isDigit() }?.takeIf { it.isNotEmpty() && it.length <= 15 }?.toLongOrNull()

    fun stations(text: String, clip: GeoBounds? = null): List<BfsStation> {
        val root = json.parseToJsonElement(text.trimStart('\uFEFF')) as? JsonObject ?: return emptyList()
        val features = root["features"] as? JsonArray ?: return emptyList()
        return features.mapNotNull { (it as? JsonObject)?.let(::station) }.filter { s ->
            clip == null || (s.point.lat >= clip.south && s.point.lat <= clip.north && s.point.lon >= clip.west && s.point.lon <= clip.east)
        }
    }

    fun station(feature: JsonObject): BfsStation? = runCatching {
        val props = feature["properties"] as? JsonObject ?: return null
        val coords = ((feature["geometry"] as? JsonObject)?.get("coordinates") as? JsonArray) ?: return null
        val lon = (coords.getOrNull(0) as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull() ?: return null
        val lat = (coords.getOrNull(1) as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull() ?: return null
        if (!Coordinates.isUsable(lat, lon)) return null
        val id = stationNumber(props.str("id")) ?: return null
        val value = props.double("value")?.takeIf { it.isFinite() && it >= 0 } ?: return null
        val unit = props.str("unit")
        val reading = DoseUnits.reading(value, unit)
        // A reading in a unit that is not convertible would not colour; the service always says µSv/h.
        if (reading.microSvH == null) return null
        val factor = DoseUnits.factor(unit) ?: 1.0
        val operating = props.int("site_status") == 1
        val validated = props.int("validated") != 2
        val name = CommunityNames.normalise(props.str("name"))
        val plz = props.str("plz")?.trim()?.takeIf { it.isNotEmpty() }
        val startMs = props.str("start_measure")?.let(LenientTime::iso)
        val endMs = props.str("end_measure")?.let(LenientTime::iso)
        val height = props.double("height_above_sea")
        val point = CommunityPoint(
            id = id, lat = lat, lon = lon, reading = reading, title = name, imageUrl = null, thumbUrl = null,
            createdMs = endMs, device = null, temporary = false, obsolete = !operating,
        )
        val facts = buildList {
            props.double("value_cosmic")?.takeIf { it.isFinite() && it >= 0 }?.let { add(PointFact(R.string.bfs_fact_cosmic, microSvH = it * factor)) }
            props.double("value_terrestrial")?.takeIf { it.isFinite() && it >= 0 }?.let { add(PointFact(R.string.bfs_fact_terrestrial, microSvH = it * factor)) }
            if (startMs != null && endMs != null && endMs > startMs) add(PointFact(R.string.bfs_fact_window, fromMs = startMs, toMs = endMs))
        }
        val flags = buildList {
            add(if (operating) PointFlag(R.string.bfs_flag_operating) else PointFlag(R.string.bfs_flag_not_operating, warning = true))
            add(if (validated) PointFlag(R.string.bfs_flag_validated) else PointFlag(R.string.bfs_flag_unvalidated, warning = true))
        }
        val detail = CommunityPointDetail(
            id = id,
            title = listOfNotNull(name, plz).joinToString(" · ").ifEmpty { null },
            reading = reading, createdMs = endMs, comment = null, lat = lat, lon = lon,
            elevationM = height?.takeIf { it.isFinite() },
            device = null, radiation = null,
            measureLength = props.str("duration")?.let(::duration),
            locationName = null, authorNick = null, labels = emptyList(), photos = emptyList(),
            temporary = false, obsolete = false, facts = facts, flags = flags,
        )
        BfsStation(point, detail, operating, validated)
    }.getOrNull()

    /** "1h" → "1\u00A0h", "10min" → "10\u00A0min"; anything else as published. */
    private fun duration(raw: String): String? {
        val m = Regex("""^\s*(\d+)\s*(h|min|d)\s*$""", RegexOption.IGNORE_CASE).matchEntire(raw) ?: return raw.trim().ifEmpty { null }
        return m.groupValues[1] + "\u00A0" + m.groupValues[2].lowercase()
    }
}
