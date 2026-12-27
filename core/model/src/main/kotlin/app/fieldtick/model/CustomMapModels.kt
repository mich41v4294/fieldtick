package app.fieldtick.model

/**
 * Format-neutral geographic content used by imported map layers.
 *
 * GPX is only one possible source.  These types deliberately contain no detector, find, mining or
 * session concepts: a layer can contain any mixture of points, areas, routes and tracks.  Coordinates
 * are WGS84 decimal degrees, elevations are metres, speeds are metres/second and timestamps are UTC
 * epoch milliseconds.  Unknown extension values and their XML are retained even when the renderer
 * does not have a corresponding visual treatment.
 */

data class CustomMapLink(
    val href: String,
    val text: String = "",
    val type: String = "",
)

data class CustomMapBounds(
    val minLat: Double,
    val minLon: Double,
    val maxLat: Double,
    val maxLon: Double,
) {
    val isValid: Boolean
        get() = minLat.isFinite() && minLon.isFinite() && maxLat.isFinite() && maxLon.isFinite() &&
            minLat in -90.0..90.0 && maxLat in -90.0..90.0 &&
            minLon in -180.0..180.0 && maxLon in -180.0..180.0 && minLat <= maxLat && minLon <= maxLon

    companion object {
        fun of(points: Iterable<CustomMapPoint>): CustomMapBounds? {
            var minLat = Double.POSITIVE_INFINITY
            var minLon = Double.POSITIVE_INFINITY
            var maxLat = Double.NEGATIVE_INFINITY
            var maxLon = Double.NEGATIVE_INFINITY
            var any = false
            for (p in points) {
                if (!p.isValid) continue
                any = true
                minLat = minOf(minLat, p.lat)
                minLon = minOf(minLon, p.lon)
                maxLat = maxOf(maxLat, p.lat)
                maxLon = maxOf(maxLon, p.lon)
            }
            return if (any) CustomMapBounds(minLat, minLon, maxLat, maxLon) else null
        }
    }
}

/** Visual and grouping metadata defined by GPX extensions. Values remain strings until rendering. */
data class CustomMapStyle(
    val color: String? = null,
    val width: String? = null,
    val lineStyle: String? = null,
    val showArrows: Boolean? = null,
    val showStartFinish: Boolean? = null,
    val icon: String? = null,
    val background: String? = null,
    val coloringType: String? = null,
    val colorPalette: String? = null,
    val hidden: Boolean = false,
    val pinned: Boolean? = null,
    val extensions: Map<String, String> = emptyMap(),
)

/** A GPX waypoint, route point or track point, including all core position/description fields. */
data class CustomMapPoint(
    val lat: Double,
    val lon: Double,
    val elevationM: Double? = null,
    val timestampMs: Long? = null,
    val magneticVariationDeg: Double? = null,
    val geoidHeightM: Double? = null,
    val name: String = "",
    val comment: String = "",
    val description: String = "",
    val source: String = "",
    val symbol: String = "",
    val type: String = "",
    val links: List<CustomMapLink> = emptyList(),
    val fix: String? = null,
    val satellites: Int? = null,
    val hdop: Double? = null,
    val vdop: Double? = null,
    val pdop: Double? = null,
    val ageOfDgpsDataS: Double? = null,
    val dgpsId: Int? = null,
    val speedMps: Double? = null,
    val headingDeg: Double? = null,
    val style: CustomMapStyle = CustomMapStyle(),
    val extensions: Map<String, String> = emptyMap(),
    /** Semantic XML for nested/unknown extensions; simple extension values are also in [extensions]. */
    val extensionXml: String = "",
) {
    val isValid: Boolean
        get() = lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0
}

enum class CustomMapPathKind { ROUTE, TRACK }

/** One continuous line. Track segments are never joined across a GPX segment boundary. */
data class CustomMapSegment(
    val points: List<CustomMapPoint> = emptyList(),
    val extensions: Map<String, String> = emptyMap(),
    /** OSMAND calculated-route segment/type attributes, retained for forward compatibility. */
    val routeSegments: List<Map<String, String>> = emptyList(),
    val routeTypes: List<Map<String, String>> = emptyList(),
    val extensionXml: String = "",
)

data class CustomMapPath(
    val kind: CustomMapPathKind,
    val name: String = "",
    val comment: String = "",
    val description: String = "",
    val source: String = "",
    val number: Long? = null,
    val type: String = "",
    val links: List<CustomMapLink> = emptyList(),
    val segments: List<CustomMapSegment> = emptyList(),
    val style: CustomMapStyle = CustomMapStyle(),
    val extensions: Map<String, String> = emptyMap(),
    val extensionXml: String = "",
)

/**
 * An areal feature represented by extension polygons. Core GPX 1.1 has no native polygon element;
 * [GpxReader] recognizes common OSMAND/extension polygon shapes and retains other XML unchanged.
 */
data class CustomMapArea(
    val name: String = "",
    val description: String = "",
    val rings: List<List<CustomMapPoint>> = emptyList(),
    val style: CustomMapStyle = CustomMapStyle(),
    val extensions: Map<String, String> = emptyMap(),
    val extensionXml: String = "",
)

data class CustomMapMetadata(
    val name: String = "",
    val description: String = "",
    val authorName: String = "",
    val authorEmail: String = "",
    val authorLink: CustomMapLink? = null,
    val copyrightAuthor: String = "",
    val copyrightYear: String = "",
    val copyrightLicense: String = "",
    val links: List<CustomMapLink> = emptyList(),
    val createdAtMs: Long? = null,
    val keywords: String = "",
    val bounds: CustomMapBounds? = null,
    val extensions: Map<String, String> = emptyMap(),
    val extensionXml: String = "",
)

/** A complete imported GPX document as reusable custom map content. */
data class CustomMapLayer(
    val name: String = "",
    val description: String = "",
    val creator: String = "",
    val metadata: CustomMapMetadata = CustomMapMetadata(),
    val waypoints: List<CustomMapPoint> = emptyList(),
    val routes: List<CustomMapPath> = emptyList(),
    val tracks: List<CustomMapPath> = emptyList(),
    val areas: List<CustomMapArea> = emptyList(),
    val pointGroups: Map<String, CustomMapStyle> = emptyMap(),
    val style: CustomMapStyle = CustomMapStyle(),
    val extensions: Map<String, String> = emptyMap(),
    val extensionXml: String = "",
    /** Human-readable features preserved in the source but not rendered/used by this app. */
    val unsupportedFeatures: List<String> = emptyList(),
    /** Database id of the stored layer this model was read from (0 = not stored); lets the map address one layer. */
    val sourceId: Long = 0L,
) {
    val segmentCount: Int
        get() = routes.sumOf { it.segments.size } + tracks.sumOf { it.segments.size }

    val pathPointCount: Int
        get() = (routes + tracks).sumOf { path -> path.segments.sumOf { it.points.size } }

    val totalPointCount: Int
        get() = waypoints.size + pathPointCount + areas.sumOf { area -> area.rings.sumOf { it.size } }

    fun bounds(): CustomMapBounds? = CustomMapBounds.of(
        buildList {
            addAll(waypoints)
            for (path in routes + tracks) for (segment in path.segments) addAll(segment.points)
            for (area in areas) for (ring in area.rings) addAll(ring)
        },
    )
}
