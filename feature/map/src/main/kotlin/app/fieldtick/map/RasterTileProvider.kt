package app.fieldtick.map

import app.fieldtick.geo.GeoBounds

/**
 * What the national LiDAR hillshades ([LidarProvider]) and the optional satellite/terrain/tourist layers
 * ([MapLayerProvider]) have in common: one proxied raster (or raster-DEM) source with a layer on top, its coverage and zoom
 * range, attribution and offline policy. The style composer, the offline planners and the map plugins
 * ([app.fieldtick.map.ui.RasterOverlayPlugin]) work against this one model.
 */
interface RasterTileProvider {
    val sourceId: String
    val layerId: String

    /** Request-pruning bounds, not a claim that every pixel inside is populated. */
    val coverage: GeoBounds
    val minZoom: Int
    val maxZoom: Int
    val tileProvider: TileProvider
    val sourceType: TileSourceType

    /** False when the provider's terms disallow automatic offline harvesting. */
    val offlineAllowed: Boolean
    val attribution: Attribution

    val attributionHtml: String get() = "<a href=\"${attribution.url}\">${attribution.text}</a>"

    /** The stable proxied XYZ template MapLibre requests tiles from. */
    fun tileTemplate(base: String): String

    fun tileSourceSpec(): TileSourceSpec = TileSourceSpec(
        id = sourceId,
        provider = tileProvider,
        type = sourceType,
        tileSize = 256,
        minZoom = minZoom,
        maxZoom = maxZoom,
        coverage = coverage,
        offlineAllowed = offlineAllowed,
    )

    fun covers(bounds: GeoBounds): Boolean = coverage.intersects(bounds)
}
