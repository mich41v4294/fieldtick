package app.fieldtick.bfs.data

import app.fieldtick.map.GeoBounds
import java.util.Locale

/**
 * Every URL of the BfS geoportal the viewer uses (read-only, no key): the WFS 2.0 layer
 * `opendata:odlinfo_odl_1h_latest` (latest hourly ambient dose rate of each ODL probe), GeoJSON.
 *
 * `bbox` in WFS 2.0 with `urn:ogc:def:crs:EPSG::4326` is **latitude first**: `south,west,north,east,CRS`
 * (checked against the live service: `bbox=50.0,12.0,50.3,12.4,urn:ogc:def:crs:EPSG::4326` returned the
 * probes around Waldsassen/Marktredwitz). The GeoJSON coordinates of the answer are longitude, latitude.
 */
object BfsUrls {
    const val API = "https://www.imis.bfs.de"
    const val HOME = "https://odlinfo.bfs.de"
    const val LICENCE = "https://www.govdata.de/dl-de/by-2-0"

    /** The pages that state the terms of use of the BfS geoportal data. */
    const val TERMS = "https://www.imis.bfs.de/geoportal/resources/sitepolicy.html"

    /** The probe layer: one feature per station with its newest hourly value. */
    const val LAYER = "opendata:odlinfo_odl_1h_latest"

    /** Safety cap on one answer (the whole network is about 1,700 probes). */
    const val MAX_FEATURES = 2_500

    fun stationsIn(b: GeoBounds): String = String.format(
        Locale.ROOT,
        "/ogc/opendata/ows?service=WFS&version=2.0.0&request=GetFeature&typeNames=%s&outputFormat=application/json&srsName=EPSG:4326&count=%d&bbox=%.4f,%.4f,%.4f,%.4f,urn:ogc:def:crs:EPSG::4326",
        LAYER, MAX_FEATURES, b.south, b.west, b.north, b.east,
    )
}
