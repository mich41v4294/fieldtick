package app.fieldtick.map.geology

/**
 * Geological map sources. Only [MACROSTRAT] is shipped (CC BY 4.0, global). The national services are kept here, off, so the
 * decision and the endpoints are not lost; [shipped] is false until the owner has written permission or an explicit open
 * licence for web-service use in an app (see docs/MAP_LAYER_SOURCES.md). No code path requests an unshipped source.
 */
enum class GeologySource(
    val id: String,
    val shipped: Boolean,
    val attribution: String,
    val termsUrl: String,
    val note: String,
) {
    MACROSTRAT(
        id = "macrostrat",
        shipped = true,
        attribution = "Geology: Macrostrat (CC BY 4.0) and the original map sources",
        termsUrl = "https://tiles.macrostrat.org/",
        note = "Global bedrock geology; tiles are blended scales (the single-scale tilesets are currently disabled upstream).",
    ),
    CGS_CZ(
        id = "cgs-cz",
        shipped = false,
        attribution = "Geological map 1:50\u00A0000 \u00A9 \u010cesk\u00e1 geologick\u00e1 slu\u017eba",
        termsUrl = "https://cgs.gov.cz/en/copyright",
        note = "Unverified: datasets are CC BY 4.0 but the copyright page requires written permission and the metadata says " +
            "\"agreement needed\" for charges; web-service caching is not addressed. Service: mapy.geology.cz/arcgis/services/Geologie/G50_rastr.",
    ),
    SGUDS_SK(
        id = "sguds-sk",
        shipped = false,
        attribution = "Geological map of Slovakia 1:50\u00A0000 \u00A9 \u0160t\u00e1tny geologick\u00fd \u00fastav Dion\u00fdza \u0160t\u00fara",
        termsUrl = "https://www.geology.sk/service-sharing/?lang=en",
        note = "Unverified: no explicit licence for the GM50 service was found (only a citation format); ask the institute. Service: ags.geology.sk/arcgis.",
    ),
}

object GeologyTiles {
    /** Macrostrat raster "carto" tiles (the proxy maps the virtual path to this host). */
    const val UPSTREAM = "https://tiles.macrostrat.org/carto"

    /** Self-imposed ceiling: the TileJSON declares z22, but the map is compiled from regional maps and is blurry far beyond z14, so MapLibre over-zooms. */
    const val MAX_ZOOM = 14
    const val MIN_ZOOM = 0
}
