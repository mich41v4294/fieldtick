package app.fieldtick.map

/** What the insertion logic needs to know about one style layer (the map library's layer objects stay out of the pure logic). */
data class StyleLayerRef(val id: String, val isSymbol: Boolean)

/**
 * Where a raster that sits on the base map (historic imagery, and any later raster source) goes in the layer stack, so that the
 * current roads and labels can stay readable on top of it:
 *
 * - bottom to top: base fills and water, the raster, the base style's roads / boundaries / labels, FieldTick's own content;
 * - with [keepBaseRoadsOnTop] false the raster goes above the whole base style, just below FieldTick's own content.
 *
 * One function, so every raster source (the ČÚZK years, the reprojected military survey) orders the same way.
 */
object RasterInsertion {
    /** OpenMapTiles style layers that carry the road network, rail, boundaries and ferries (the OpenFreeMap styles name them so). */
    private val LINE_PREFIXES = listOf("tunnel", "road", "bridge", "highway", "aeroway", "rail", "ferry", "boundary", "transit", "path")

    /** FieldTick's own layers in the composed style (hillshade, LiDAR, satellite...) are never the road anchor. */
    private const val OWN_PREFIX = "fieldtick-"

    fun isBaseRoadOrLabel(layer: StyleLayerRef): Boolean {
        if (layer.id.startsWith(OWN_PREFIX)) return false
        return layer.isSymbol || LINE_PREFIXES.any { layer.id.startsWith(it) }
    }

    /**
     * The id of the layer to add the raster **below**, or null to add it on top of the style. [layers] is the style's layer list
     * in drawing order (bottom first); [ownContentLayerId] is the first layer of FieldTick's own content (null or absent from
     * [layers] when the style has none yet).
     */
    fun anchorFor(layers: List<StyleLayerRef>, keepBaseRoadsOnTop: Boolean, ownContentLayerId: String?): String? {
        val ownIndex = ownContentLayerId?.let { id -> layers.indexOfFirst { it.id == id } }?.takeIf { it >= 0 }
        // Only layers below FieldTick's own content count: the raster never goes above it.
        val base = if (ownIndex != null) layers.subList(0, ownIndex) else layers
        val own = ownIndex?.let { layers[it].id }
        if (!keepBaseRoadsOnTop) return own
        return base.firstOrNull { isBaseRoadOrLabel(it) }?.id ?: own
    }

    /**
     * Overlays always draw above the historic imagery (it is a background): [anchor] (as [anchorFor] returns it) is lowered to the
     * lowest of the [overlayLayerIds] that the style already holds, so the raster goes below them whatever the install order was.
     * With no such layer the anchor stays as it is.
     */
    fun belowOverlays(layers: List<StyleLayerRef>, anchor: String?, overlayLayerIds: Set<String>): String? {
        val anchorIndex = anchor?.let { id -> layers.indexOfFirst { it.id == id } }?.takeIf { it >= 0 }
        val overlayIndex = layers.indexOfFirst { it.id in overlayLayerIds }.takeIf { it >= 0 } ?: return anchor
        return if (anchorIndex == null || overlayIndex < anchorIndex) layers[overlayIndex].id else anchor
    }
}
