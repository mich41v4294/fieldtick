package app.fieldtick.map

import app.fieldtick.export.PointDetails
import app.fieldtick.export.layerindex.LayerIndex

/** A big custom layer served from its on-disk spatial index instead of an in-memory model. */
class IndexedCustomLayer(val id: Long, val name: String, val index: LayerIndex)

/** A layer whose index is being built (first display of a big layer); [progress] is 0..1. */
data class IndexingLayer(val id: Long, val name: String, val progress: Float)

/** What the tap details of a custom waypoint show: its parsed [details] (title, fields, photos, links), layer and position. */
data class CustomPointInfo(val layerName: String, val details: PointDetails, val lat: Double, val lon: Double) {
    /** The point's title ("" when it has nothing name-like). */
    val name: String get() = details.title
}

/** GeoJSON of the viewport slice of indexed layers. Pure, so it is unit-testable without the map engine. */
object IndexedLayerGeoJson {
    const val P_COUNT = "custom_count"
    /** Id of the pre-rendered count badge image of a cluster (see [ClusterLabels]). */
    const val P_LABEL = "custom_label"
    const val KIND_CLUSTER = "cluster"
    const val KIND_POINT = "point"
    const val KIND_LINE = "line"
    const val KIND_AREA = "area"

    /** Most line vertices of one layer drawn per frame: the tolerance grows until the viewport fits (a pan stays smooth). */
    const val LINE_VERTEX_BUDGET = 15_000
    private const val ID_PREFIX = "ix:"

    /** [labelKeys]: ids of the count badge images the cluster features refer to. */
    class Rendered(val json: String, val features: Int, val labelKeys: Set<String> = emptySet())

    fun featureId(layerId: Long, recordId: Int): String = "$ID_PREFIX$layerId:$recordId"

    /** `(layerId, recordId)` of an id made by [featureId], else null. */
    fun parseId(id: String?): Pair<Long, Int>? {
        if (id == null || !id.startsWith(ID_PREFIX)) return null
        val parts = id.substring(ID_PREFIX.length).split(':')
        if (parts.size != 2) return null
        return (parts[0].toLongOrNull() ?: return null) to (parts[1].toIntOrNull() ?: return null)
    }

    fun point(layers: List<IndexedCustomLayer>, id: String?): CustomPointInfo? {
        val (layerId, record) = parseId(id) ?: return null
        val layer = layers.firstOrNull { it.id == layerId } ?: return null
        val label = layer.index.label(record) ?: return null
        return CustomPointInfo(layer.name, label.record.details(), label.lat, label.lon)
    }

    fun viewport(
        layers: List<IndexedCustomLayer>,
        west: Double, south: Double, east: Double, north: Double,
        zoom: Double,
        budget: Int = LayerIndex.DEFAULT_BUDGET,
        decimalSeparator: Char = '.',
    ): Rendered {
        if (layers.isEmpty()) return Rendered(GeoJsonBuilder.EMPTY, 0)
        val b = GeoJsonBuilder(64 * 1024)
        val labelKeys = HashSet<String>()
        val perLayer = (budget / layers.size).coerceAtLeast(500)
        for (layer in layers) {
            val index = layer.index
            if (index.hidden) continue
            val palette = index.palette
            for (line in index.lines(west, south, east, north, zoom, maxPoints = LINE_VERTEX_BUDGET)) {
                val raw = palette.getOrNull(line.colorId)?.takeIf { it.isNotEmpty() }
                val fallback = when {
                    line.isArea -> CustomMapGeoJson.DEFAULT_AREA
                    line.isRoute -> CustomMapGeoJson.DEFAULT_ROUTE
                    else -> CustomMapGeoJson.DEFAULT_TRACK
                }
                val n = line.coords.size / 2
                if (line.isArea) {
                    b.polygon(
                        List(n) { LatLon(line.coords[it * 2], line.coords[it * 2 + 1]) },
                        mapOf(
                            CustomMapGeoJson.P_ID to "ixa:${layer.id}",
                            CustomMapGeoJson.P_SRC to layer.id.toString(),
                            CustomMapGeoJson.P_LAYER to layer.name,
                            CustomMapGeoJson.P_KIND to KIND_AREA,
                            OverlayGeoJson.P_COLOR to CustomMapGeoJson.colorHex(raw, fallback),
                            OverlayGeoJson.P_OPACITY to CustomMapGeoJson.alpha(raw),
                            CustomMapGeoJson.P_WIDTH to 1.5f,
                        ),
                    )
                    continue
                }
                val lats = DoubleArray(n) { line.coords[it * 2] }
                val lons = DoubleArray(n) { line.coords[it * 2 + 1] }
                b.lineString(
                    lats, lons,
                    props = mapOf(
                        CustomMapGeoJson.P_ID to "ixl:${layer.id}",
                        CustomMapGeoJson.P_LAYER to layer.name,
                        CustomMapGeoJson.P_KIND to KIND_LINE,
                        OverlayGeoJson.P_COLOR to CustomMapGeoJson.colorHex(raw, fallback),
                        OverlayGeoJson.P_OPACITY to CustomMapGeoJson.alpha(raw),
                        CustomMapGeoJson.P_WIDTH to 3f,
                        CustomMapGeoJson.P_LINE_STYLE to "solid",
                    ),
                )
            }
            val clusterColor = CustomMapGeoJson.colorHex(
                palette.getOrNull(index.dominantColorId)?.takeIf { it.isNotEmpty() }, CustomMapGeoJson.DEFAULT_POINT,
            )
            val r = index.query(west, south, east, north, zoom, perLayer)
            for (hit in r.hits) {
                val raw = if (hit.isCluster) null else palette.getOrNull(hit.colorId)?.takeIf { it.isNotEmpty() }
                val color = CustomMapGeoJson.colorHex(raw, CustomMapGeoJson.DEFAULT_POINT)
                if (hit.isCluster) {
                    val label = ClusterLabels.key(hit.count, clusterColor, decimalSeparator)
                    labelKeys += label
                    b.point(
                        hit.lat, hit.lon,
                        mapOf(
                            CustomMapGeoJson.P_ID to "ixc:${layer.id}",
                            CustomMapGeoJson.P_LAYER to layer.name,
                            CustomMapGeoJson.P_KIND to KIND_CLUSTER,
                            P_COUNT to hit.count,
                            P_LABEL to label,
                            OverlayGeoJson.P_COLOR to clusterColor,
                            OverlayGeoJson.P_OPACITY to 1.0,
                        ),
                    )
                } else {
                    b.point(
                        hit.lat, hit.lon,
                        mapOf(
                            CustomMapGeoJson.P_ID to featureId(layer.id, hit.id),
                            CustomMapGeoJson.P_LAYER to layer.name,
                            CustomMapGeoJson.P_KIND to KIND_POINT,
                            OverlayGeoJson.P_COLOR to color,
                            OverlayGeoJson.P_OPACITY to CustomMapGeoJson.alpha(raw),
                        ),
                    )
                }
            }
        }
        return Rendered(b.build(), b.featureCount, labelKeys)
    }
}

/**
 * The tap details of a waypoint picked in the map search. [ref] is the search item's id: `"<layer sourceId>:<waypoint
 * index>"` for a layer held in memory, `"<layer id>#<record id>"` for an indexed one. Null when the layer or point is gone.
 */
object CustomPointLookup {
    fun fromSearchRef(ref: String?, layers: List<app.fieldtick.model.CustomMapLayer>, indexed: List<IndexedCustomLayer>): CustomPointInfo? {
        if (ref.isNullOrEmpty()) return null
        val hash = ref.indexOf('#')
        if (hash > 0) {
            val layerId = ref.substring(0, hash).toLongOrNull() ?: return null
            val record = ref.substring(hash + 1).toIntOrNull() ?: return null
            return IndexedLayerGeoJson.point(indexed, IndexedLayerGeoJson.featureId(layerId, record))
        }
        val colon = ref.lastIndexOf(':')
        if (colon <= 0) return null
        val sourceId = ref.substring(0, colon).toLongOrNull() ?: return null
        val index = ref.substring(colon + 1).toIntOrNull() ?: return null
        val layer = layers.firstOrNull { it.sourceId == sourceId } ?: return null
        val w = layer.waypoints.getOrNull(index) ?: return null
        val details = app.fieldtick.export.PointRecord.of(w.name, w.description, w.comment, w.type, w.links, w.extensions).details()
        return CustomPointInfo(layer.name, details, w.lat, w.lon)
    }
}
