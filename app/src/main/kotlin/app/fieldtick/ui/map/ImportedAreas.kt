package app.fieldtick.ui.map

import app.fieldtick.map.IndexedCustomLayer
import app.fieldtick.model.CustomMapLayer
import app.fieldtick.model.coverage.Geo
import app.fieldtick.model.coverage.GeoPoint
import app.fieldtick.model.coverage.GeoPolygon

/** A polygon of an imported (GPX) layer that the sweep helper can use as its area. */
internal data class ImportedArea(val layerName: String, val name: String, val polygon: GeoPolygon) {
    /** The name to save it under. */
    val label: String get() = name.ifBlank { layerName }
}

/**
 * Finds the polygons of imported layers under a tapped point. Small layers keep their areas in memory
 * ([CustomMapLayer.areas]: first ring outer, further rings holes); big layers are read from their on-disk index (the
 * big-layers feature detects closed rings as areas). Visible layers only. Smallest polygon first, so the innermost of
 * nested areas wins.
 */
internal object ImportedAreas {
    /** Half-size (degrees) of the box queried in a layer index around the tap: about 2 m. */
    private const val PROBE_DEG = 0.00002
    private const val MAX_RING_POINTS = 500_000

    fun at(
        lat: Double,
        lon: Double,
        layers: List<CustomMapLayer>,
        indexed: List<IndexedCustomLayer>,
        hiddenLayerIds: Set<Long> = emptySet(),
    ): List<ImportedArea> {
        val tap = GeoPoint(lat, lon)
        val found = ArrayList<ImportedArea>()
        for (layer in layers) {
            if (layer.sourceId in hiddenLayerIds || layer.style.hidden) continue
            for (area in layer.areas) {
                val rings = area.rings.map { ring -> ring.filter { it.isValid }.map { GeoPoint(it.lat, it.lon) } }.filter { it.size >= 3 }
                if (rings.isEmpty()) continue
                val polygon = GeoPolygon(rings.first(), rings.drop(1))
                if (polygon.isUsable && Geo.contains(polygon, tap)) found += ImportedArea(layer.name, area.name, polygon)
            }
        }
        for (layer in indexed) {
            if (layer.id in hiddenLayerIds) continue
            val lines = runCatching {
                layer.index.lines(lon - PROBE_DEG, lat - PROBE_DEG, lon + PROBE_DEG, lat + PROBE_DEG, zoom = 22.0, maxPoints = MAX_RING_POINTS, pixelTolerance = 0.0)
            }.getOrDefault(emptyList())
            for (line in lines) {
                if (!line.isArea) continue
                val c = line.coords
                val ring = (0 until c.size / 2).map { GeoPoint(c[it * 2], c[it * 2 + 1]) }
                val polygon = GeoPolygon(ring)
                if (polygon.isUsable && Geo.contains(polygon, tap)) found += ImportedArea(layer.name, "", polygon)
            }
        }
        return found.sortedBy { Geo.areaM2(it.polygon) }
    }
}
