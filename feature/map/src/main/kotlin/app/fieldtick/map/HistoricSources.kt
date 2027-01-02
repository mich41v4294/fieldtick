package app.fieldtick.map

import app.fieldtick.map.reproject.WmtsTileMatrixSet

/**
 * The data of the historic imagery catalogue: one [HistoricEpoch] per dated raster. This file is the only place a source is
 * added; the timeline, the layers sheet, the proxy route and the privacy notes follow from it (a new host also goes into
 * PRIVACY*.md and the Data safety notes of docs/RELEASING.md).
 *
 * Rules for an entry: EPSG:3857, or a national-CRS WMTS that the app warps on the device; a licence that allows use in an app, with its terms URL;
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
     * western, central and eastern parts rotate). 1998 to 2001 are black and white. The service answers every request, so
     * its no-data areas are asked for transparent and the scan collars are keyed out ([HistoricTileSource.Wms.noDataTransparent]).
     */
    private const val ARCHIVE_WMS = "https://geoportal.cuzk.gov.cz/geoserver/wms_ortofoto_archiv/wms"

    /** One archive year and its footprint in degrees. */
    private class ArchiveYear(val year: Int, val south: Double, val west: Double, val north: Double, val east: Double)

    /**
     * The footprint of every year: the EX_GeographicBoundingBox of each layer in the service's WMS 1.3.0 GetCapabilities,
     * read on 2027-01-02 and rounded outwards to 0.01 degree. It is coarse (a year can lie inside its box and still have no
     * data there), so the timeline also probes the view ([HistoricCoverage]).
     */
    private val ARCHIVE_YEARS: List<ArchiveYear> = listOf(
        ArchiveYear(1998, 48.61, 12.09, 51.09, 16.01), ArchiveYear(1999, 48.61, 12.47, 51.11, 18.13),
        ArchiveYear(2000, 48.22, 11.92, 51.37, 18.98), ArchiveYear(2001, 48.40, 12.28, 51.08, 16.87),
        ArchiveYear(2002, 50.16, 14.83, 50.91, 15.78), ArchiveYear(2003, 48.56, 15.97, 50.87, 18.98),
        ArchiveYear(2004, 48.57, 14.10, 51.20, 16.33), ArchiveYear(2005, 48.36, 11.98, 50.86, 14.64),
        ArchiveYear(2006, 48.48, 14.89, 50.96, 18.98), ArchiveYear(2007, 48.57, 14.10, 51.20, 16.33),
        ArchiveYear(2008, 48.36, 11.98, 50.86, 14.64), ArchiveYear(2009, 48.56, 15.97, 50.87, 18.98),
        ArchiveYear(2010, 48.57, 14.10, 51.20, 16.33), ArchiveYear(2011, 48.36, 11.98, 50.86, 14.64),
        ArchiveYear(2012, 48.51, 15.19, 51.23, 18.98), ArchiveYear(2013, 48.36, 11.92, 51.14, 15.65),
        ArchiveYear(2014, 48.51, 15.19, 51.23, 18.98), ArchiveYear(2015, 48.36, 11.92, 51.14, 15.65),
        ArchiveYear(2016, 48.51, 15.19, 51.23, 18.98), ArchiveYear(2017, 48.36, 11.92, 51.14, 15.65),
        ArchiveYear(2018, 48.51, 15.19, 51.23, 18.98), ArchiveYear(2019, 48.36, 11.92, 51.14, 15.65),
        ArchiveYear(2020, 48.46, 14.61, 51.00, 18.98), ArchiveYear(2021, 48.36, 11.92, 51.17, 15.99),
        ArchiveYear(2022, 48.46, 14.61, 51.00, 18.98), ArchiveYear(2023, 48.36, 11.92, 51.17, 15.99),
    )

    private val CZ_ARCHIVE = ARCHIVE_YEARS.map { y ->
        HistoricEpoch(
            id = "cuzk-${y.year}",
            label = ORTHO,
            yearFrom = y.year,
            kind = HistoricKind.ORTHOPHOTO,
            coverage = listOf(GeoBounds(y.south, y.west, y.north, y.east)),
            source = HistoricTileSource.Wms(
                ARCHIVE_WMS, layers = y.year.toString(), styles = "raster", minZoom = 8, maxZoom = 18,
                format = "image/png", extension = "png", noDataTransparent = true,
            ),
            attribution = CUZK_ATTRIBUTION,
            attributionUrl = CUZK_TERMS,
            licence = CUZK_LICENCE,
        )
    }

    /**
     * The archive years grouped into periods for the timeline from a distance ([HistoricPeriods]); each year covers only part
     * of Czechia, a period together covers all of it. Checked against the footprints above (read 2027-01-02):
     * 1998 to 2002 is the grey era (1998 12.1-16.0 E, 1999 12.5-18.1, 2000 11.9-19.0, 2001 12.3-16.9, 2002 a strip); from 2003
     * the cycle is east, centre, west (2003/2006/2009 east 16.0-19.0, 2004/2007/2010 centre 14.1-16.3, 2005/2008/2011 west
     * 12.0-14.6), so each of those three-year blocks is one period. From 2012 the flights alternate halves (even years east
     * from about 15.2 E or 14.6 E in 2020/2022, odd years west to 15.6 E or 16.0 E in 2021/2023) with an overlap, so each
     * pair is one period. The first period is merged on the device because of the black collars of the grey scans.
     */
    val ARCHIVE_PERIODS: List<IntRange> = listOf(
        1998..2002, 2003..2005, 2006..2008, 2009..2011, 2012..2013, 2014..2015, 2016..2017, 2018..2019, 2020..2021, 2022..2023,
    )

    /** The last year of the black and white scans (1998 to 2002); their composite is made on the device. */
    const val GREY_LAST_YEAR = 2002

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

    private val MILITARY = LocalizedText("Military survey", "Vojensk\u00E9 mapov\u00E1n\u00ED", "Vojensk\u00E9 mapovanie")

    /**
     * CENIA MapCache, the only sources that are not EPSG:3857: WMTS `jtsk:epsg:5514`, 512 px tiles, levels 0-12 (the same grid
     * in every service; see [WmtsTileMatrixSet.CENIA_5514]), warped on the device. The coarse source levels are decimated and
     * show salt-and-pepper speckle, so they start at zoom [CENIA_MIN_ZOOM].
     */
    private const val CENIA_MIN_ZOOM = 12
    private const val CENIA_MAX_ZOOM = 16
    private const val CENIA_WMTS = "https://gis.cenia.cz/mapcache"
    private const val CENIA_TILE_PATH = "default/{TileMatrixSet}/{TileMatrix}/{TileRow}/{TileCol}.jpgpng"

    private fun ceniaWmts(service: String, layer: String, maxZoom: Int = CENIA_MAX_ZOOM) = HistoricTileSource.ReprojectedWmts(
        urlTemplate = "$CENIA_WMTS/$service/wmts/1.0.0/$layer/$CENIA_TILE_PATH",
        tileMatrixSet = "jtsk:epsg:5514",
        sourceCrs = "EPSG:5514",
        matrix = WmtsTileMatrixSet.CENIA_5514,
        minZoom = CENIA_MIN_ZOOM,
        maxZoom = maxZoom,
    )

    /** The military survey metadata: access "bez omezen\u00ED ve\u0159ejn\u00E9ho p\u0159\u00EDstupu", use "\u017E\u00E1dn\u00E9 podm\u00EDnky neplat\u00ED"; the credit is a courtesy. */
    private val CENIA_SURVEY_LICENCE = HistoricLicence("No conditions stated by the publisher (courtesy credit)", "https://gis.cenia.cz/")

    private fun militarySurvey(id: String, service: String, from: Int, to: Int, credit: String, maxZoom: Int = CENIA_MAX_ZOOM) = HistoricEpoch(
        id = id,
        label = MILITARY,
        yearFrom = from,
        yearTo = to,
        kind = HistoricKind.MILITARY_SURVEY,
        coverage = listOf(StyleComposer.CZ_COVERAGE),
        source = ceniaWmts(service, service, maxZoom),
        attribution = LocalizedText("$credit \u00A9 CENIA (podklad \u00A9 VGHM\u00DA\u0159)"),
        attributionUrl = "$CENIA_WMTS/$service/wmts",
        licence = CENIA_SURVEY_LICENCE,
    )

    /** CENIA III. vojensk\u00E9 mapov\u00E1n\u00ED, 1876-1880, 1:75 000. */
    private val CZ_III_MILITARY_SURVEY = militarySurvey("cenia-iii-vojenske-mapovani", "III_vojenske_mapovani", 1876, 1880, "III. vojensk\u00E9 mapov\u00E1n\u00ED", maxZoom = 15)

    /** CENIA II. vojensk\u00E9 mapov\u00E1n\u00ED (Franti\u0161kovo), 1836-1852. */
    private val CZ_II_MILITARY_SURVEY = militarySurvey("cenia-ii-vojenske-mapovani", "II_vojenske_mapovani", 1836, 1852, "II. vojensk\u00E9 mapov\u00E1n\u00ED")

    /**
     * CENIA historical orthophoto map: aerial photographs mostly of 1952-1954 (fill-ins from 1937-1970 and 1996 where that
     * period has none), CC BY 4.0. The credit line is mandatory and verbatim.
     */
    private val CZ_HISTORIC_ORTHO = HistoricEpoch(
        id = "cenia-ortofotomapa-historicka",
        label = ORTHO,
        yearFrom = 1953,
        kind = HistoricKind.ORTHOPHOTO,
        coverage = listOf(StyleComposer.CZ_COVERAGE),
        source = ceniaWmts("ortofotomapa_historicka", "orto", maxZoom = 17),
        attribution = LocalizedText(
            "Historick\u00E1 ortofotomapa \u00A9CENIA 2010 a \u00A9GEODIS BRNO, spol. s r.o. 2010; " +
                "Podkladov\u00E9 leteck\u00E9 sn\u00EDmky poskytl VGHM\u00DA\u0159 Dobru\u0161ka, \u00A9MO \u010CR 2009.",
        ),
        attributionUrl = "$CENIA_WMTS/ortofotomapa_historicka/wmts",
        licence = HistoricLicence("CC BY 4.0", "https://creativecommons.org/licenses/by/4.0/"),
        yearText = LocalizedText("1950s", "50. l\u00E9ta", "50. roky"),
    )

    val ALL: List<HistoricEpoch> = CZ_ARCHIVE + CZ_CURRENT + CZ_II_MILITARY_SURVEY + CZ_III_MILITARY_SURVEY + CZ_HISTORIC_ORTHO

    /** A source found but not shipped, and why (so the decision is not lost). No code path requests these. */
    data class Pending(val id: String, val reason: String)

    val PENDING: List<Pending> = listOf(
        Pending("zbgis-sk-historic", "ZBGIS Slovakia historical orthophotos: servers answered 503, unverified."),
    )
}
