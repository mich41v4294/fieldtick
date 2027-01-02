package app.fieldtick.map.protectedareas

import app.fieldtick.geo.WebMercator
import java.util.Locale

/**
 * The Czech protected-area overlay: AOPK ČR (Nature Conservation Agency) WMS services, **CC BY 4.0**, credit "© AOPK ČR".
 * Both services are ArcGIS Server WMS 1.3.0 on gis.nature.cz and answer EPSG:3857 GetMap (checked 2027-01-01 against the
 * capabilities, which list only EPSG:4326/5514 but serve Web Mercator too). Tiles are requested only while the layer is on.
 */
enum class ProtectedAreaSource(
    val id: String,
    /** WMS endpoint without a query string. */
    val endpoint: String,
    /** WMS layer ids, comma-separated. */
    val layers: String,
    val opacity: Float,
) {
    /** ChranUzemi: 1 = large-scale protected areas (national parks, CHKO), 7 = small-scale protected areas (polygons). */
    SPECIALLY_PROTECTED(
        id = "zchu",
        endpoint = "https://gis.nature.cz/arcgis/services/UzemniOchrana/ChranUzemi/MapServer/WMSServer",
        layers = "1,7",
        opacity = 0.65f,
    ),

    /** Natura2000: 1 = Sites of Community Importance (EVL), 2 = Special Protection Areas (bird areas, PO). */
    NATURA_2000(
        id = "natura",
        endpoint = "https://gis.nature.cz/arcgis/services/UzemniOchrana/Natura2000/MapServer/WMSServer",
        layers = "1,2",
        opacity = 0.45f,
    ),
    ;

    val sourceId: String get() = "fieldtick-protected-$id"
    val layerId: String get() = "$sourceId-layer"
    val virtualPath: String get() = "protected/$id"

    /** WMS 1.3.0 GetMap for slippy tile z/x/y in EPSG:3857 (transparent PNG). */
    fun tileUrl(z: Int, x: Int, y: Int): String {
        val b = WebMercator.tileBounds(z, x, y)
        val (minX, minY) = WebMercator.toMeters(b.south, b.west)
        val (maxX, maxY) = WebMercator.toMeters(b.north, b.east)
        val bbox = listOf(minX, minY, maxX, maxY).joinToString(",") { String.format(Locale.ROOT, "%.3f", it) }
        return "$endpoint?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap&LAYERS=$layers&STYLES=&CRS=EPSG:3857" +
            "&BBOX=$bbox&WIDTH=256&HEIGHT=256&FORMAT=image/png&TRANSPARENT=TRUE"
    }

    companion object {
        /** Request-pruning zoom window: below z7 the areas are specks; above z17 MapLibre over-zooms. */
        const val MIN_ZOOM = 7
        const val MAX_ZOOM = 17
        const val ATTRIBUTION_URL = "https://data.nature.cz/"
        fun byId(id: String?): ProtectedAreaSource? = entries.firstOrNull { it.id == id }
    }
}
