package app.fieldtick.map

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

/** One WGS84 coordinate in a user-created geographic dataset. */
data class UserMapPoint(val lat: Double, val lon: Double) {
    val isValid: Boolean get() = LatLon(lat, lon).isValid
}

/**
 * Generic user content; mining shafts, adits, hiking routes and any other dataset use these same
 * feature types. [properties] retains source metadata instead of forcing it into a mining schema.
 */
sealed interface UserMapFeature {
    val id: String
    val name: String?
    val properties: Map<String, String>

    data class Point(
        override val id: String,
        override val name: String?,
        override val properties: Map<String, String> = emptyMap(),
        val at: UserMapPoint,
    ) : UserMapFeature

    data class Area(
        override val id: String,
        override val name: String?,
        override val properties: Map<String, String> = emptyMap(),
        val rings: List<List<UserMapPoint>>,
    ) : UserMapFeature

    data class Route(
        override val id: String,
        override val name: String?,
        override val properties: Map<String, String> = emptyMap(),
        val points: List<UserMapPoint>,
    ) : UserMapFeature

    data class Track(
        override val id: String,
        override val name: String?,
        override val properties: Map<String, String> = emptyMap(),
        val segments: List<List<UserMapPoint>>,
    ) : UserMapFeature
}

/** A collection imported from GPX, GeoJSON, or another user dataset. */
data class UserMapContent(
    val name: String? = null,
    val features: List<UserMapFeature> = emptyList(),
) {
    /** Generic GeoJSON for the existing MapLibre overlay/plugin contract. */
    fun toGeoJson(): String = buildJsonObject {
        put("type", "FeatureCollection")
        put(
            "features",
            buildJsonArray {
                for (feature in features) add(feature.toJson())
            },
        )
    }.toString()

    private fun UserMapFeature.toJson(): JsonObject {
        val geometry = UserMapContentParser.geometry(this)
        return buildJsonObject {
            put("type", "Feature")
            put("id", id)
            put("geometry", geometry)
            put(
                "properties",
                buildJsonObject {
                    for ((key, value) in properties) put(key, value)
                    if (name != null) put("name", name)
                },
            )
        }
    }
}

/** Secure, dependency-light parsers for the two interchange formats used by user map imports. */
object UserMapContentParser {
    fun parse(text: String): UserMapContent =
        if (text.trimStart().removePrefix("\uFEFF").trimStart().startsWith("<")) parseGpx(text) else parseGeoJson(text)

    fun parseGpx(text: String): UserMapContent {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            isExpandEntityReferences = false
        }
        val root = factory.newDocumentBuilder().parse(text.byteInputStream()).documentElement
        require(localName(root) == "gpx") { "Not a GPX document" }
        val features = mutableListOf<UserMapFeature>()
        for (element in root.children()) {
            when (localName(element)) {
                "wpt" -> readPoint(element)?.let { point ->
                    features += UserMapFeature.Point(
                        id = "gpx-wpt-${features.size}", name = element.childText("name"),
                        properties = gpxProperties(element), at = point,
                    )
                }
                "rte" -> {
                    val points = element.children("rtept").mapNotNull(::readPoint).takeIf { it.isNotEmpty() }
                    if (points != null) features += UserMapFeature.Route(
                        id = "gpx-rte-${features.size}", name = element.childText("name"),
                        properties = gpxProperties(element), points = points,
                    )
                }
                "trk" -> {
                    val segments = element.children("trkseg").map { segment ->
                        segment.children("trkpt").mapNotNull(::readPoint)
                    }.filter { it.isNotEmpty() }.takeIf { it.isNotEmpty() }
                    if (segments != null) features += UserMapFeature.Track(
                        id = "gpx-trk-${features.size}", name = element.childText("name"),
                        properties = gpxProperties(element), segments = segments,
                    )
                }
            }
        }
        val metadataName = root.children("metadata").firstOrNull()?.childText("name")
        return UserMapContent(name = metadataName ?: root.childText("name"), features = features)
    }

    fun parseGeoJson(text: String): UserMapContent {
        val root = Json.parseToJsonElement(text).jsonObject
        val type = root.string("type")
        val elements = when (type) {
            "FeatureCollection" -> root["features"]?.jsonArray?.toList().orEmpty()
            "Feature" -> listOf(root)
            else -> listOf(root) // a bare geometry is also accepted
        }
        val features = elements.flatMapIndexed { index, element ->
            val obj = element as? JsonObject ?: return@flatMapIndexed emptyList()
            val properties = obj.properties()
            val id = obj["id"]?.string() ?: properties["id"] ?: "geojson-$index"
            val name = properties["name"] ?: properties["title"]
            if (obj.string("type") == "Feature") {
                parseGeometry(obj["geometry"] as? JsonObject, id, name, properties)
            } else {
                parseGeometry(obj, id, name, properties)
            }
        }
        return UserMapContent(name = root.string("name"), features = features)
    }

    private fun parseGeometry(
        geometry: JsonObject?,
        id: String,
        name: String?,
        properties: Map<String, String>,
    ): List<UserMapFeature> {
        if (geometry == null) return emptyList()
        fun point(array: JsonElement?): UserMapPoint? {
            val coordinates = array as? JsonArray ?: return null
            if (coordinates.size < 2) return null
            val lon = coordinates[0].string()?.toDoubleOrNull() ?: return null
            val lat = coordinates[1].string()?.toDoubleOrNull() ?: return null
            return UserMapPoint(lat, lon).takeIf { it.isValid }
        }
        fun points(array: JsonElement?): List<UserMapPoint> =
            (array as? JsonArray)?.mapNotNull(::point).orEmpty()
        fun ring(array: JsonElement?): List<UserMapPoint>? {
            val result = points(array)
            if (result.size < 4) return null
            return if (result.first() == result.last()) result else result + result.first()
        }
        return when (geometry.string("type")) {
            "Point" -> point(geometry["coordinates"])?.let {
                listOf(UserMapFeature.Point(id, name, properties, it))
            }.orEmpty()
            "MultiPoint" -> (geometry["coordinates"] as? JsonArray).orEmpty().mapIndexedNotNull { index, array ->
                point(array)?.let { UserMapFeature.Point("$id-$index", name, properties, it) }
            }
            "LineString" -> points(geometry["coordinates"]).takeIf { it.size >= 2 }?.let {
                listOf(UserMapFeature.Route(id, name, properties, it))
            }.orEmpty()
            "MultiLineString" -> (geometry["coordinates"] as? JsonArray).orEmpty()
                .map(::points).filter { it.size >= 2 }.takeIf { it.isNotEmpty() }?.let {
                    listOf(UserMapFeature.Track(id, name, properties, it))
                }.orEmpty()
            "Polygon" -> (geometry["coordinates"] as? JsonArray).orEmpty()
                .mapNotNull(::ring).takeIf { it.isNotEmpty() }?.let {
                    listOf(UserMapFeature.Area(id, name, properties, it))
                }.orEmpty()
            "MultiPolygon" -> (geometry["coordinates"] as? JsonArray).orEmpty().mapIndexed { index, polygon ->
                val rings = (polygon as? JsonArray).orEmpty().mapNotNull(::ring)
                if (rings.isEmpty()) null else UserMapFeature.Area("$id-$index", name, properties, rings)
            }.filterNotNull()
            "GeometryCollection" -> (geometry["geometries"] as? JsonArray).orEmpty().flatMap { child ->
                parseGeometry(child as? JsonObject, id, name, properties)
            }
            else -> emptyList()
        }
    }

    private fun readPoint(element: Element): UserMapPoint? {
        val lat = element.getAttribute("lat").toDoubleOrNull() ?: return null
        val lon = element.getAttribute("lon").toDoubleOrNull() ?: return null
        return UserMapPoint(lat, lon).takeIf { it.isValid }
    }

    private fun gpxProperties(element: Element): Map<String, String> {
        val result = linkedMapOf<String, String>()
        for (child in element.children()) {
            if (localName(child) !in setOf("trkseg", "rtept", "extensions")) {
                result[localName(child)] = child.textContent.trim()
            }
        }
        for (extensions in element.children("extensions")) {
            for (child in extensions.descendants()) {
                if (child.childNodes.length == 1 && child.firstChild?.nodeType == org.w3c.dom.Node.TEXT_NODE) {
                    result["extension.${localName(child)}"] = child.textContent.trim()
                }
            }
        }
        return result
    }

    private fun JsonObject.properties(): Map<String, String> =
        (this["properties"] as? JsonObject)?.entries?.associate { (key, value) ->
            key to value.string().orEmpty()
        }.orEmpty()

    private fun JsonElement?.string(): String? = (this as? JsonPrimitive)?.let { primitive ->
        if (primitive.isString) primitive.content else primitive.toString()
    }

    private fun JsonObject.string(key: String): String? = this[key].string()

    fun geometry(feature: UserMapFeature): JsonObject = when (feature) {
        is UserMapFeature.Point -> pointGeometry(listOf(feature.at))
        is UserMapFeature.Route -> lineGeometry(feature.points)
        is UserMapFeature.Track -> multiLineGeometry(feature.segments)
        is UserMapFeature.Area -> polygonGeometry(feature.rings)
    }

    private fun pointGeometry(points: List<UserMapPoint>): JsonObject = buildJsonObject {
        put("type", "Point")
        put("coordinates", coordinate(points.single()))
    }

    private fun lineGeometry(points: List<UserMapPoint>): JsonObject = buildJsonObject {
        put("type", "LineString")
        put("coordinates", coordinates(points))
    }

    private fun multiLineGeometry(segments: List<List<UserMapPoint>>): JsonObject = buildJsonObject {
        put("type", "MultiLineString")
        put("coordinates", buildJsonArray { for (segment in segments) add(coordinates(segment)) })
    }

    private fun polygonGeometry(rings: List<List<UserMapPoint>>): JsonObject = buildJsonObject {
        put("type", "Polygon")
        put("coordinates", buildJsonArray { for (ring in rings) add(coordinates(ring)) })
    }

    private fun coordinates(points: List<UserMapPoint>): JsonArray = buildJsonArray {
        for (point in points) add(coordinate(point))
    }

    private fun coordinate(point: UserMapPoint): JsonArray = buildJsonArray {
        add(JsonPrimitive(point.lon)); add(JsonPrimitive(point.lat))
    }

    private fun localName(element: Element): String = element.localName ?: element.tagName.substringAfter(':')

    private fun Element.children(name: String? = null): List<Element> {
        val result = mutableListOf<Element>()
        for (index in 0 until childNodes.length) {
            val child = childNodes.item(index) as? Element ?: continue
            if (name == null || localName(child) == name) result += child
        }
        return result
    }

    private fun Element.descendants(): List<Element> = children().flatMap { listOf(it) + it.descendants() }

    private fun Element.childText(name: String): String? =
        children(name).firstOrNull()?.textContent?.trim()?.ifEmpty { null }
}
