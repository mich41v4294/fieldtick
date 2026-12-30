package app.fieldtick.map

import app.fieldtick.geo.LocalProjection
import app.fieldtick.model.Argb

/**
 * Builds the GeoJSON payloads for every overlay source. Property names here are the contract with
 * the layer definitions in `MapOverlays` (MapLibre side).
 */
object OverlayGeoJson {
    const val P_COLOR = "color"
    const val P_BAND = "band"
    const val P_OPACITY = "opacity"
    const val P_ID = "id"
    const val P_SELECTED = "selected"
    const val P_HEADING = "heading"
    const val P_STALE = "stale"
    const val P_COUNT = "count"
    const val P_KIND = "kind"
    /** Find marker shape ([FindShape] name, lower case) and ramp colour bucket: together they pick the marker image. */
    const val P_SHAPE = "shape"
    const val P_BUCKET = "bucket"

    /**
     * Heat cells as rectangles. Opacity grows with sample count (1 sample = faint, ≥ 6 = solid):
     * a single fast-sweep sample should not look as certain as a cell you stood on.
     */
    fun heatCells(cells: List<HeatCell>, scale: DoseColorScale, maxCells: Int = 20_000): String {
        if (cells.isEmpty()) return GeoJsonBuilder.EMPTY
        // Keep the hottest cells if over budget (input is sorted coolest→hottest by the aggregator,
        // but do not rely on it).
        val list = if (cells.size > maxCells) cells.sortedBy { it.meanDoseRateMicroSvH }.takeLast(maxCells) else cells
        val b = GeoJsonBuilder(list.size * 220)
        for (c in list) {
            b.rectangle(
                c.bounds,
                mapOf(
                    P_COLOR to Argb.hex(scale.heatColorArgb(c.meanDoseRateMicroSvH)),
                    P_OPACITY to heatOpacity(c.sampleCount),
                    P_BAND to scale.band(c.meanDoseRateMicroSvH).ordinal,
                    P_COUNT to c.sampleCount,
                ),
            )
        }
        return b.build()
    }

    fun heatOpacity(count: Int): Double = when {
        count <= 0 -> 0.0
        count >= 6 -> 0.72
        else -> 0.22 + (count - 1) * 0.1
    }

    fun finds(finds: List<MapFind>, selectedId: String?, scale: DoseColorScale): String {
        if (finds.isEmpty()) return GeoJsonBuilder.EMPTY
        val b = GeoJsonBuilder(finds.size * 180)
        // Selected last so it draws on top.
        for (f in finds.sortedBy { it.id == selectedId }) {
            if (!LatLon(f.lat, f.lon).isValid) continue
            val band = FindStyle.band(f, scale)
            b.point(
                f.lat, f.lon,
                mapOf(
                    P_ID to f.id,
                    P_COLOR to Argb.hex(FindStyle.colorArgb(f, scale)),
                    P_SHAPE to FindStyle.shapeOf(f, scale).name.lowercase(),
                    P_BUCKET to FindStyle.bucket(f, scale),
                    P_SELECTED to (f.id == selectedId),
                ),
            )
        }
        return b.build()
    }

    /** Accuracy disc (polygon, metres-true at every zoom) + the position point. */
    fun position(p: MapPosition?): Pair<String, String> {
        if (p == null || !LatLon(p.lat, p.lon).isValid) return GeoJsonBuilder.EMPTY to GeoJsonBuilder.EMPTY
        val acc = GeoJsonBuilder(2048)
        val r = p.accuracyM.toDouble()
        if (r.isFinite() && r > 0.5) {
            acc.polygon(LocalProjection(p.lat, p.lon).circle(p.lat, p.lon, r.coerceAtMost(5_000.0)), mapOf(P_STALE to p.stale))
        }
        val heading = p.headingDeg?.toDouble()?.takeIf { it.isFinite() }
        val pt = GeoJsonBuilder(256).point(
            p.lat, p.lon,
            mapOf(
                P_HEADING to (heading?.let { GeoMath.normalizeDeg(it) } ?: 0.0),
                P_KIND to if (heading != null) "heading" else "dot",
                P_STALE to p.stale,
            ),
        )
        return acc.build() to pt.build()
    }

    fun detector(d: DetectorLastKnown?): String {
        if (d == null || !LatLon(d.lat, d.lon).isValid) return GeoJsonBuilder.EMPTY
        return GeoJsonBuilder(256).point(d.lat, d.lon, mapOf(P_KIND to "detector")).build()
    }

    /** Dashed guide line from the current position to a navigation target. */
    fun guide(from: MapPosition?, to: LatLon?): String {
        if (from == null || to == null || !to.isValid || !LatLon(from.lat, from.lon).isValid) return GeoJsonBuilder.EMPTY
        return GeoJsonBuilder(256).lineString(listOf(LatLon(from.lat, from.lon), to)).build()
    }
}
