package app.fieldtick.zhava.data

import app.fieldtick.community.data.*
import app.fieldtick.map.LatLon

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/**
 * Lenient parsers for the Žhavá místa JSON API.
 *
 * Their PHP backend is loosely typed and the web client copes with that, so we do too:
 * - numbers may arrive as strings ("0.85"), sometimes with a decimal comma;
 * - flags may be `1`, `"1"`, `true`;
 * - envelopes differ per endpoint (`{result:"ok",data}`, `{status:"ok",items}`, `{list}`, flat…);
 * - `/points` is an object-map keyed by id, an array, or `{points:[…]}`;
 * - unknown fields are ignored, malformed items are skipped (never fail the whole list).
 *
 * Privacy: items flagged private are always dropped (it is not proven the server filters them for
 * anonymous callers). Timestamps without zone are interpreted as Europe/Prague local time.
 */
object ZhavaJson {
    private val json = Json { isLenient = true; ignoreUnknownKeys = true }
    val PRAGUE: ZoneId = ZoneId.of("Europe/Prague")

    fun parse(text: String): JsonElement = json.parseToJsonElement(text.trimStart('\uFEFF'))

    // ---- endpoints -------------------------------------------------------------------------------

    fun points(text: String): List<CommunityPoint> {
        val root = parse(text)
        val items: List<JsonElement> = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["points"] as? JsonArray)
                ?: (root["items"] as? JsonArray)
                ?: (root["data"] as? JsonArray)
                ?: root.values.filterIsInstance<JsonObject>()
            else -> emptyList()
        }
        return items.mapNotNull { (it as? JsonObject)?.let(::point) }.distinctBy { it.id }
    }

    internal fun point(o: JsonObject): CommunityPoint? {
        if (o.isPrivate()) return null
        val id = o.long("id") ?: return null
        val lat = o.double("lat", "latitude") ?: return null
        val lon = o.double("lng", "lon", "longitude") ?: return null
        if (!validLatLon(lat, lon)) return null
        val value = o.double("value") ?: return null
        if (value < 0) return null
        val image = ZhavaUrls.absolute(o.string("image", "photo"))
        val thumb = ZhavaUrls.absolute(o.string("thumb")) ?: image?.let { ZhavaUrls.resized(it, 320, 180) }
        return CommunityPoint(
            id = id,
            lat = lat,
            lon = lon,
            reading = DoseUnits.reading(value, o.string("unit", "unit_title")),
            title = o.string("title", "name")?.takeIf { it.isNotBlank() },
            imageUrl = image,
            thumbUrl = thumb,
            createdMs = time(o["created"] ?: o["time"] ?: o["date"]),
            device = deviceName(o["device"] ?: o["device_name"]),
            temporary = o.flag("flag_temporary"),
            obsolete = o.flag("flag_obsolete"),
        )
    }

    fun stations(text: String): List<CommunityStation> {
        val root = parse(text)
        val list: List<JsonElement> = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["list"] as? JsonArray) ?: (root["items"] as? JsonArray) ?: (root["data"] as? JsonArray) ?: emptyList()
            else -> emptyList()
        }
        return list.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            if (o.isPrivate()) return@mapNotNull null
            // The web map hides Raysid-network stations; we follow their choice.
            if (o.string("type")?.equals("raysid", ignoreCase = true) == true) return@mapNotNull null
            val id = o.long("id") ?: return@mapNotNull null
            val lat = o.double("lat", "latitude") ?: return@mapNotNull null
            val lon = o.double("lng", "lon", "longitude") ?: return@mapNotNull null
            if (!validLatLon(lat, lon)) return@mapNotNull null
            val v = o["value"]
            val (latest, latestMs) = when (v) {
                is JsonObject -> {
                    val x = v.double("value")
                    (x?.let { DoseUnits.reading(it, v.string("unit")) }) to time(v["time"] ?: v["timestamp"])
                }
                is JsonPrimitive -> (v.doubleOrNull()?.let { DoseUnits.reading(it, o.string("unit")) }) to time(o["time"])
                else -> null to null
            }
            CommunityStation(
                id = id,
                code = o.string("code"),
                name = o.string("name", "title") ?: o.string("code") ?: "#$id",
                lat = lat,
                lon = lon,
                type = o.string("type"),
                detector = o.string("detector"),
                altitudeM = o.double("altitude", "elevation"),
                ownerNick = nick(o["user"]),
                latest = latest,
                latestMs = latestMs,
            )
        }
    }

    fun routes(text: String): List<CommunityRoute> {
        val root = parse(text)
        val items = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["items"] as? JsonArray) ?: (root["routes"] as? JsonArray) ?: (root["data"] as? JsonArray) ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        return items.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            if (o.isPrivate()) return@mapNotNull null
            val type = o.string("type")
            if (type != null && type != "route" && type != "track") return@mapNotNull null
            val id = o.long("id") ?: return@mapNotNull null
            CommunityRoute(
                id = id,
                name = o.string("name", "title")?.takeIf { it.isNotBlank() } ?: "#$id",
                minMicroSvH = o.double("min", "min_value"),
                maxMicroSvH = o.double("max", "max_value"),
                count = o.long("counts", "points_count")?.toInt(),
                device = deviceName(o["device"]),
                createdMs = time(o["created"]),
                authorNick = nick(o["nickname"]) ?: nick(o["user"]),
            )
        }.distinctBy { it.id }
    }

    fun pointDetail(text: String, requestedId: Long): CommunityPointDetail? {
        val root = parse(text) as? JsonObject ?: return null
        if (root.isError()) return null
        val o = (root["data"] as? JsonObject) ?: (root["item"] as? JsonObject) ?: root
        if (o.isPrivate()) return null
        val value = o.double("value")
        val labels = (o["labels"] as? JsonArray).orEmpty().mapNotNull { l ->
            when (l) {
                is JsonObject -> l.string("name", "title")?.let { CommunityLabel(it, color(l.string("color"))) }
                is JsonPrimitive -> l.contentOrNullSafe()?.let { CommunityLabel(it, null) }
                else -> null
            }
        }
        return CommunityPointDetail(
            id = o.long("id") ?: requestedId,
            title = o.string("title", "name")?.takeIf { it.isNotBlank() },
            reading = value?.let { DoseUnits.reading(it, o.string("unit", "unit_title")) },
            createdMs = time(o["created"] ?: o["time"]),
            comment = (o.string("comment") ?: o.string("message") ?: o.string("description"))?.let(::plainText)?.takeIf { it.isNotBlank() },
            lat = o.double("lat"),
            lon = o.double("lng", "lon"),
            elevationM = o.double("elevation", "altitude"),
            device = deviceName(o["device"]),
            radiation = nameOf(o["radiation"]),
            measureLength = nameOf(o["length"]),
            locationName = o.string("location_name") ?: nameOf(o["location"]),
            authorNick = nick(o["user"]) ?: nick(o["owner"]) ?: nick(o["nickname"]),
            labels = labels,
            photos = photos(o["documents"] ?: o["photos"] ?: o["images"], o.string("image")),
            temporary = o.flag("flag_temporary"),
            obsolete = o.flag("flag_obsolete"),
        )
    }

    fun routeDetail(text: String, requestedId: Long): CommunityRouteDetail? {
        val root = parse(text) as? JsonObject ?: return null
        if (root.isError()) return null
        val o = (root["data"] as? JsonObject)?.takeIf { it.containsKey("id") || it.containsKey("compact_points") } ?: root
        if (o.isPrivate()) return null
        val values = o["values"] as? JsonObject
        val stats = values?.get("stats") as? JsonObject
        val raw = (o["compact_points"] as? JsonArray)?.takeIf { it.isNotEmpty() }
            ?: (values?.get("list") as? JsonArray)
            ?: (root["points"] as? JsonArray)
            ?: JsonArray(emptyList())
        val samples = raw.mapNotNull(::routeSample)
        return CommunityRouteDetail(
            id = o.long("id") ?: requestedId,
            name = o.string("name", "title")?.takeIf { it.isNotBlank() } ?: "#$requestedId",
            description = o.string("description")?.let(::plainText)?.takeIf { it.isNotBlank() },
            createdMs = time(o["created"]),
            authorNick = nick(o["user"]) ?: nick(o["nickname"]),
            device = deviceName(o["device"]),
            locationName = nameOf(o["location"]),
            minMicroSvH = o.double("min") ?: values?.double("min") ?: samples.minOfOrNull { it.microSvH },
            maxMicroSvH = o.double("max") ?: values?.double("max") ?: samples.maxOfOrNull { it.microSvH },
            avgMicroSvH = stats?.double("avg_uSv_h"),
            durationS = stats?.double("seconds"),
            pointsCount = o.long("points_count", "counts")?.toInt(),
            samples = samples,
        )
    }

    /** `[lat, lng, value, time]` or `{lat|latitude, lng|longitude, value|val|v, time}`. */
    internal fun routeSample(el: JsonElement): RouteSample? {
        val (lat, lon, v, t) = when (el) {
            is JsonArray -> {
                if (el.size < 3) return null
                listOf(el[0].doubleOrNull(), el[1].doubleOrNull(), el[2].doubleOrNull(), el.getOrNull(3))
            }
            is JsonObject -> listOf(
                el.double("lat", "latitude"), el.double("lng", "lon", "longitude"), el.double("value", "val", "v"),
                el["time"] ?: el["timestamp"] ?: el["created"],
            )
            else -> return null
        }
        val la = lat as? Double ?: return null
        val lo = lon as? Double ?: return null
        val va = v as? Double ?: return null
        if (!validLatLon(la, lo) || va < 0) return null
        return RouteSample(la, lo, va, time(t as? JsonElement))
    }

    fun stationHistory(text: String, stationId: Long): CommunityStationHistory {
        val root = parse(text)
        val arr = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["data"] as? JsonArray) ?: (root["list"] as? JsonArray) ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        val samples = arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val t = time(o["timestamp"] ?: o["time"] ?: o["created"]) ?: return@mapNotNull null
            val v = o.double("value") ?: return@mapNotNull null
            if (v < 0) null else StationSample(t, DoseUnits.reading(v, o.string("unit")).microSvH ?: v)
        }.sortedBy { it.timeMs }
        return CommunityStationHistory(stationId, samples)
    }

    fun spectrum(text: String, requestedId: Long): CommunitySpectrum? {
        val root = parse(text) as? JsonObject ?: return null
        if (root.isError()) return null
        val o = (root["item"] as? JsonObject) ?: (root["data"] as? JsonObject) ?: root
        if (o.isPrivate()) return null
        val chart = (o["chart_data"] as? JsonArray).orEmpty().mapNotNull { el ->
            when (el) {
                is JsonObject -> {
                    val e = el.double("energy", "x", "kev") ?: return@mapNotNull null
                    val c = el.double("counts", "count", "y") ?: return@mapNotNull null
                    e to c
                }
                is JsonArray -> {
                    val e = el.getOrNull(0)?.doubleOrNull() ?: return@mapNotNull null
                    val c = el.getOrNull(1)?.doubleOrNull() ?: return@mapNotNull null
                    e to c
                }
                else -> null
            }
        }
        return CommunitySpectrum(
            id = o.long("id") ?: requestedId,
            name = o.string("name", "title")?.takeIf { it.isNotBlank() } ?: "#$requestedId",
            description = o.string("description")?.let(::plainText)?.takeIf { it.isNotBlank() },
            device = deviceName(o["device"]),
            createdMs = time(o["created"]),
            measurementTimeS = o.double("measurement_time"),
            lat = o.double("lat"),
            lon = o.double("lng", "lon"),
            laboratory = o.string("laboratory"),
            energiesKeV = chart.map { it.first }.toDoubleArray(),
            counts = chart.map { it.second }.toDoubleArray(),
        )
    }

    /**
     * `/areas` ("zájmové oblasti"): a bulk list of `{id, name, description, polygon:[{lat,lng}…], created, user,
     * public, status}`. Only approved, public areas with a usable outer ring are kept; the polygon is normally one
     * flat ring, but nested rings (outer first, then holes) are understood too. The server sends no type field.
     */
    fun areas(text: String): List<CommunityArea> {
        val root = parse(text)
        val items: List<JsonElement> = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["areas"] as? JsonArray)
                ?: (root["items"] as? JsonArray)
                ?: (root["data"] as? JsonArray)
                ?: root.values.filterIsInstance<JsonObject>()
            else -> emptyList()
        }
        return items.mapNotNull { (it as? JsonObject)?.let(::area) }.distinctBy { it.id }
    }

    internal fun area(o: JsonObject): CommunityArea? {
        if (o.isPrivate()) return null
        o.string("status")?.let { if (!it.equals("approved", ignoreCase = true)) return null }
        val id = o.long("id") ?: return null
        val rings = rings(o["polygon"] ?: o["points"] ?: o["coordinates"]) ?: return null
        return CommunityArea(
            id = id,
            name = o.string("name", "title")?.takeIf { it.isNotBlank() } ?: "#$id",
            description = o.string("description", "text"),
            rings = rings,
            createdMs = time(o["created"]),
            authorNick = o.string("user", "author"),
        )
    }

    /** Normalised rings (open, ≥ 3 distinct valid vertices); null when there is no usable outer ring. */
    internal fun rings(el: JsonElement?): List<List<LatLon>>? {
        var e = el
        // Some PHP backends send the polygon as an encoded JSON string.
        if (e is JsonPrimitive && e !is JsonNull && e.content.trimStart().startsWith("[")) e = runCatching { parse(e.content) }.getOrNull()
        val arr = e as? JsonArray ?: return null
        if (arr.isEmpty()) return null
        // [{lat,lng}…] or [[lat,lng]…] is one ring; an array of such arrays is a list of rings.
        val first = arr.first()
        val nested = first is JsonArray && first.firstOrNull().let { it is JsonObject || it is JsonArray }
        val rawRings: List<JsonArray> = if (nested) arr.filterIsInstance<JsonArray>() else listOf(arr)
        val rings = rawRings.map { ring(it) }
        val outer = rings.firstOrNull() ?: return null
        if (outer.isEmpty()) return null
        return listOf(outer) + rings.drop(1).filter { it.isNotEmpty() }
    }

    private fun ring(arr: JsonArray): List<LatLon> {
        val pts = ArrayList<LatLon>(arr.size)
        for (v in arr) {
            val lat: Double?
            val lon: Double?
            when (v) {
                is JsonObject -> { lat = v.double("lat", "latitude"); lon = v.double("lng", "lon", "longitude") }
                is JsonArray -> { lat = v.getOrNull(0)?.doubleOrNull(); lon = v.getOrNull(1)?.doubleOrNull() }
                else -> continue
            }
            if (lat == null || lon == null || !validLatLon(lat, lon)) continue
            val p = LatLon(lat, lon)
            if (pts.lastOrNull() != p) pts += p
        }
        if (pts.size >= 2 && pts.first() == pts.last()) pts.removeAt(pts.size - 1)
        return if (pts.size >= 3) pts else emptyList()
    }

    fun search(text: String): List<CommunitySearchHit> {
        val root = parse(text)
        val arr = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["results"] as? JsonArray) ?: (root["items"] as? JsonArray) ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            if (o.isPrivate()) return@mapNotNull null
            val kind = when (o.string("type")?.lowercase()) {
                "point" -> RecordKind.POINT
                "route", "track" -> RecordKind.ROUTE
                "monitoring", "monitor", "station" -> RecordKind.STATION
                "specter", "spectrum" -> RecordKind.SPECTRUM
                "area" -> RecordKind.AREA
                "item" -> RecordKind.ITEM
                else -> return@mapNotNull null
            }
            val id = o.long("id") ?: return@mapNotNull null
            val lat = o.double("lat")
            val lon = o.double("lng", "lon")
            val ok = lat != null && lon != null && validLatLon(lat, lon)
            CommunitySearchHit(kind, id, o.string("title", "name")?.takeIf { it.isNotBlank() } ?: "#$id", lat.takeIf { ok }, lon.takeIf { ok })
        }
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private fun photos(el: JsonElement?, fallbackImage: String?): List<CommunityPhoto> {
        val out = ArrayList<CommunityPhoto>()
        for (d in (el as? JsonArray).orEmpty()) {
            val p = when (d) {
                is JsonPrimitive -> d.contentOrNullSafe()?.let { ZhavaUrls.absolute(it) }?.let { CommunityPhoto(ZhavaUrls.resized(it, 320, 180), ZhavaUrls.resized(it, 600, 400)) }
                is JsonObject -> {
                    val original = ZhavaUrls.absolute(srcOf(d["original"]) ?: d.string("url", "src", "image"))
                    val thumb = ZhavaUrls.absolute(srcOf(d["thumb"]))
                    val big = ZhavaUrls.absolute(srcOf(d["big"]))
                    val base = original ?: big ?: thumb
                    base?.let {
                        CommunityPhoto(
                            thumbUrl = thumb ?: ZhavaUrls.resized(it, 320, 180),
                            largeUrl = big ?: ZhavaUrls.resized(it, 600, 400),
                            isVideo = d.flag("is_video"),
                        )
                    }
                }
                else -> null
            }
            if (p != null && out.none { it.largeUrl == p.largeUrl }) out += p
        }
        if (out.isEmpty()) {
            ZhavaUrls.absolute(fallbackImage)?.let { out += CommunityPhoto(ZhavaUrls.resized(it, 320, 180), ZhavaUrls.resized(it, 600, 400)) }
        }
        return out.filterNot { it.isVideo }
    }

    private fun srcOf(el: JsonElement?): String? = when (el) {
        is JsonPrimitive -> el.contentOrNullSafe()
        is JsonObject -> el.string("src", "url")
        else -> null
    }

    /** `"x"`, `{name|title|nickname}` → name. */
    private fun nameOf(el: JsonElement?): String? = when (el) {
        is JsonPrimitive -> el.contentOrNullSafe()?.takeIf { it.isNotBlank() }
        is JsonObject -> el.string("name", "title", "nickname")
        else -> null
    }

    private fun deviceName(el: JsonElement?): String? = nameOf(el)?.takeUnless { it.toDoubleOrNull() != null }

    /** Only the public nickname/login, never a real name or e-mail. */
    private fun nick(el: JsonElement?): String? = when (el) {
        is JsonPrimitive -> el.contentOrNullSafe()?.takeIf { it.isNotBlank() && '@' !in it }
        is JsonObject -> (el.string("nickname") ?: el.string("login"))?.takeIf { '@' !in it }
        else -> null
    }

    private fun color(s: String?): Int? {
        val h = s?.trim()?.removePrefix("#") ?: return null
        if (h.length != 6) return null
        return h.toLongOrNull(16)?.let { (0xFF000000 or it).toInt() }
    }

    /** Strips HTML (comments may contain markup) to plain text. */
    internal fun plainText(s: String): String = s
        .replace(Regex("(?i)<br\\s*/?>|</p>|</div>"), "\n")
        .replace(Regex("<[^>]*>"), "")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&#39;", "'")
        .replace(Regex("[ \\t]+"), " ")
        .replace(Regex("\\n\\s*\\n+"), "\n")
        .trim()

    private val FRACTION = Regex("(\\d:\\d{2})\\.\\d+$")

    private val LOCAL_FORMATS = listOf(
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"),
        DateTimeFormatter.ofPattern("d. M. yyyy HH:mm:ss"),
        DateTimeFormatter.ofPattern("d. M. yyyy H:mm:ss"),
        DateTimeFormatter.ofPattern("d. M. yyyy HH:mm"),
        DateTimeFormatter.ofPattern("d.M.yyyy HH:mm:ss"),
    )

    /**
     * Unix seconds/ms (number or numeric string), ISO-8601 with zone, or zone-less local time
     * (Europe/Prague). Unparseable → null.
     */
    fun time(el: JsonElement?): Long? {
        val p = el as? JsonPrimitive ?: return null
        if (p is JsonNull) return null
        val s = p.content.trim()
        if (s.isEmpty() || s == "0000-00-00 00:00:00") return null
        s.toDoubleOrNull()?.let { n ->
            if (!n.isFinite() || n <= 0) return null
            return if (n > 1e11) n.toLong() else (n * 1000).toLong()
        }
        runCatching { return OffsetDateTime.parse(s).toInstant().toEpochMilli() }
        runCatching { return Instant.parse(s).toEpochMilli() }
        // Drop fractional seconds only ("…:00.000"); a plain substringBefore('.') would also cut
        // Czech dotted dates ("1. 5. 2026 12:00") down to "1".
        val local = s.replace('T', ' ').replace(FRACTION, "$1")
        for (f in LOCAL_FORMATS) {
            try {
                return LocalDateTime.parse(local, f).atZone(PRAGUE).toInstant().toEpochMilli()
            } catch (_: DateTimeParseException) {
            }
        }
        return try {
            LocalDate.parse(s.take(10)).atStartOfDay(PRAGUE).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
            null
        }
    }

    private fun validLatLon(lat: Double, lon: Double) =
        lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0 && !(lat == 0.0 && lon == 0.0)

    private fun JsonObject.isError(): Boolean {
        val r = (string("result") ?: string("status") ?: string("state"))?.lowercase()
        return r == "error" || r == "fail" || (containsKey("error") && !containsKey("id") && !containsKey("data"))
    }

    private fun JsonObject.isPrivate(): Boolean =
        flag("private") || (this["map"] as? JsonObject)?.flag("private") == true ||
            (containsKey("public") && !flag("public"))

    internal fun JsonObject.flag(key: String): Boolean {
        val p = this[key] as? JsonPrimitive ?: return false
        if (p is JsonNull) return false
        return when (p.content.trim().lowercase()) {
            "1", "true", "yes", "on" -> true
            else -> false
        }
    }

    internal fun JsonObject.string(vararg keys: String): String? {
        for (k in keys) {
            val p = this[k] as? JsonPrimitive ?: continue
            if (p is JsonNull) continue
            val s = p.content.trim()
            if (s.isNotEmpty() && s != "null") return s
        }
        return null
    }

    internal fun JsonObject.double(vararg keys: String): Double? {
        for (k in keys) this[k]?.doubleOrNull()?.let { return it }
        return null
    }

    internal fun JsonObject.long(vararg keys: String): Long? {
        for (k in keys) {
            val d = this[k]?.doubleOrNull() ?: continue
            if (d == Math.floor(d) && d >= 0) return d.toLong()
        }
        return null
    }

    internal fun JsonElement.doubleOrNull(): Double? {
        val p = this as? JsonPrimitive ?: return null
        if (p is JsonNull) return null
        val s = p.content.trim().replace(',', '.')
        return s.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    private fun JsonPrimitive.contentOrNullSafe(): String? = if (this is JsonNull) null else content.trim().takeIf { it.isNotEmpty() }

    private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()
}
