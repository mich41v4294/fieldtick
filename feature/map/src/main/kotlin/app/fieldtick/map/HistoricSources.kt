package app.fieldtick.map

/**
 * The data of the historic imagery catalogue: one [HistoricEpoch] per dated raster. This file is the only place a source is
 * added; the timeline, the layers sheet, the proxy route and the privacy notes follow from it (a new host also goes into
 * PRIVACY*.md and the Data safety notes of docs/RELEASING.md).
 *
 * Rules for an entry: EPSG:3857 only (no reprojection in the app); a licence that allows use in an app, with its terms URL;
 * an honest year (range); coverage as boxes that the service really covers. Sources found but not shipped are in [PENDING]
 * and docs/MAP_LAYER_SOURCES.md.
 */
internal object HistoricSources {
    private const val CUZK_TERMS = "https://geoportal.cuzk.gov.cz/Dokumenty/Podminky.pdf"
    private val CUZK_ATTRIBUTION = LocalizedText("\u00A9 \u010C\u00DAZK")
    private val CUZK_LICENCE = HistoricLicence("\u010C\u00DAZK open data (free, attribution \u00A9 \u010C\u00DAZK)", CUZK_TERMS)
    private val ORTHO = LocalizedText("Orthophoto", "Ortofoto", "Ortofoto")

    /**
     * ČÚZK archival orthophotos, one WMS layer per year (EPSG:3857). Each flight year covers only part of Czechia (the
     * western, central and eastern parts rotate), so the footprints are west..east longitudes from the service's
     * GetCapabilities; the latitude is the whole country except 2002 (a strip). 1998 to 2001 are black and white.
     */
    private const val ARCHIVE_WMS = "https://geoportal.cuzk.gov.cz/geoserver/wms_ortofoto_archiv/wms"

    private val ARCHIVE_YEARS: List<Triple<Int, Double, Double>> = listOf(
        Triple(1998, 12.1, 16.0), Triple(1999, 12.5, 18.1), Triple(2000, 11.9, 19.0), Triple(2001, 12.3, 16.9),
        Triple(2002, 14.8, 15.8), Triple(2003, 16.0, 19.0), Triple(2004, 14.1, 16.3), Triple(2005, 12.0, 14.6),
        Triple(2006, 14.9, 19.0), Triple(2007, 14.1, 16.3), Triple(2008, 12.0, 14.6), Triple(2009, 16.0, 19.0),
        Triple(2010, 14.1, 16.3), Triple(2011, 12.0, 14.6), Triple(2012, 15.2, 19.0), Triple(2013, 11.9, 15.6),
        Triple(2014, 15.2, 19.0), Triple(2015, 11.9, 15.6), Triple(2016, 15.2, 19.0), Triple(2017, 11.9, 15.6),
        Triple(2018, 15.2, 19.0), Triple(2019, 11.9, 15.6), Triple(2020, 14.6, 19.0), Triple(2021, 11.9, 16.0),
        Triple(2022, 14.6, 19.0), Triple(2023, 11.9, 16.0),
    )

    private val CZ_ARCHIVE = ARCHIVE_YEARS.map { (year, west, east) ->
        val south = if (year == 2002) 50.2 else 48.5
        val north = if (year == 2002) 50.9 else 51.1
        HistoricEpoch(
            id = "cuzk-$year",
            label = ORTHO,
            yearFrom = year,
            kind = HistoricKind.ORTHOPHOTO,
            coverage = listOf(GeoBounds(south, west, north, east)),
            source = HistoricTileSource.Wms(ARCHIVE_WMS, layers = year.toString(), styles = "raster", minZoom = 8, maxZoom = 18),
            attribution = CUZK_ATTRIBUTION,
            attributionUrl = CUZK_TERMS,
            licence = CUZK_LICENCE,
        )
    }

    /** The current ČÚZK orthophoto (WMTS, GoogleMapsCompatible): the "today" stop at the end of the timeline. */
    private val CZ_CURRENT = HistoricEpoch(
        id = "cuzk-current",
        label = LocalizedText("Current orthophoto", "Aktu\u00E1ln\u00ED ortofoto", "Aktu\u00E1lna ortofotografia"),
        yearFrom = 2024,
        kind = HistoricKind.ORTHOPHOTO,
        coverage = listOf(StyleComposer.CZ_COVERAGE),
        source = HistoricTileSource.Xyz(
            "https://ags.cuzk.gov.cz/arcgis1/rest/services/ORTOFOTO_WM/MapServer/WMTS/tile/1.0.0/ORTOFOTO_WM/default/GoogleMapsCompatible/{z}/{y}/{x}",
            minZoom = 7, maxZoom = 18,
        ),
        attribution = CUZK_ATTRIBUTION,
        attributionUrl = CUZK_TERMS,
        licence = CUZK_LICENCE,
        yearText = LocalizedText("Today", "Dnes", "Dnes"),
    )

    /**
     * CENIA III. vojenské mapování (1876-1880, 1:75 000), the only source that is not EPSG:3857: WMTS `jtsk:epsg:5514`, 512 px
     * tiles, levels 0-12. DISABLED until (1) its licence is confirmed (the metadata record could not be read; the capabilities
     * state no conditions) and (2) the reprojecting tile provider is wired to the `historic` proxy route.
     */
    private val CZ_III_MILITARY_SURVEY = HistoricEpoch(
        id = "cenia-iii-vojenske-mapovani",
        label = LocalizedText("III. military survey", "III. vojensk\u00E9 mapov\u00E1n\u00ED", "III. vojensk\u00E9 mapovanie"),
        yearFrom = 1876,
        yearTo = 1880,
        kind = HistoricKind.MILITARY_SURVEY,
        coverage = listOf(StyleComposer.CZ_COVERAGE),
        source = HistoricTileSource.ReprojectedWmts(
            urlTemplate = "https://gis.cenia.cz/mapcache/III_vojenske_mapovani/wmts/1.0.0/III_vojenske_mapovani/default/" +
                "{TileMatrixSet}/{TileMatrix}/{TileRow}/{TileCol}.jpgpng",
            tileMatrixSet = "jtsk:epsg:5514",
            sourceCrs = "EPSG:5514",
            sourceTileSizePx = 512,
            sourceMinLevel = 0,
            sourceMaxLevel = 12,
            minZoom = 6,
            maxZoom = 16,
        ),
        attribution = LocalizedText("III. military survey \u00A9 CENIA", "III. vojensk\u00E9 mapov\u00E1n\u00ED \u00A9 CENIA", "III. vojensk\u00E9 mapovanie \u00A9 CENIA"),
        attributionUrl = "https://gis.cenia.cz/mapcache/III_vojenske_mapovani/wmts",
        licence = HistoricLicence("Unverified (no conditions stated in the capabilities; the licence record was unreadable)", "https://gis.cenia.cz/"),
        enabled = false,
    )

    val ALL: List<HistoricEpoch> = CZ_ARCHIVE + CZ_CURRENT + CZ_III_MILITARY_SURVEY

    /** A source found but not shipped, and why (so the decision is not lost). No code path requests these. */
    data class Pending(val id: String, val reason: String)

    val PENDING: List<Pending> = listOf(
        Pending("zbgis-sk-historic", "ZBGIS Slovakia historical orthophotos: servers answered 503, unverified."),
    )
}
