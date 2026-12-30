package app.fieldtick.terrain

import app.fieldtick.model.terrain.TerrainInfo
import app.fieldtick.model.terrain.TerrainKind
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.Locale

/** A geographic box in degrees. */
data class Bbox(val south: Double, val west: Double, val north: Double, val east: Double) {
    val latSpan: Double get() = north - south
    val lonSpan: Double get() = east - west
    fun contains(o: Bbox) = o.south >= south && o.north <= north && o.west >= west && o.east <= east

    /** Area in square kilometres (flat approximation). */
    val areaKm2: Double
        get() = latSpan * app.fieldtick.geo.Geo.METERS_PER_DEG_LAT / 1000.0 * lonSpan * app.fieldtick.geo.Geo.metersPerDegLon((south + north) / 2) / 1000.0
}

enum class DemProtocol {
    /** ArcGIS ImageServer `exportImage`, `format=tiff&pixelType=F32`, requested in EPSG:4326. */
    ARCGIS_EXPORT,

    /** WMS 1.3.0 GetMap, `image/x-bil;bits=32` (raw little-endian floats), EPSG:4326 (lat/lon axis order). */
    WMS_BIL32,

    /** WCS 2.0.1 GetCoverage, `image/tiff`, subset and scale in EPSG:4326. */
    WCS2_TIFF,
}

/**
 * A national elevation service that returns raw heights for a box (not a hillshade picture). Only services whose
 * response was checked end to end are listed; see docs/LIDAR_SOURCES.md for the verification notes.
 */
data class DemSource(
    val id: String,
    /** English display label of the product, shown in the plan preview. */
    val label: String,
    val resolutionM: Double,
    val protocol: DemProtocol,
    val endpoint: String,
    /** WMS layer or WCS coverage id; unused for ArcGIS. */
    val layer: String,
    /** Request-pruning rectangle (service extent); the answer is still checked for data. */
    val coverage: Bbox,
    val attribution: String,
    val licence: String,
    /** Largest box the service allows per request (km2), null for none. */
    val maxAreaKm2: Double? = null,
    /** WCS subset axis names with the CRS URI (some servers need it spelled out). */
    val wcsSubsetCrs: String? = null,
) {
    val info: TerrainInfo get() = TerrainInfo(id, label, resolutionM, TerrainKind.NATIONAL, attribution)

    fun url(box: Bbox, cols: Int, rows: Int): HttpUrl {
        fun d(v: Double) = String.format(Locale.ROOT, "%.7f", v)
        val base = endpoint.toHttpUrl().newBuilder()
        return when (protocol) {
            DemProtocol.ARCGIS_EXPORT -> base.addPathSegment("exportImage")
                .addQueryParameter("bbox", "${d(box.west)},${d(box.south)},${d(box.east)},${d(box.north)}")
                .addQueryParameter("bboxSR", "4326")
                .addQueryParameter("imageSR", "4326")
                .addQueryParameter("size", "$cols,$rows")
                .addQueryParameter("format", "tiff")
                .addQueryParameter("pixelType", "F32")
                .addQueryParameter("interpolation", "RSP_BilinearInterpolation")
                .addQueryParameter("f", "image")
                .build()
            DemProtocol.WMS_BIL32 -> base
                .addQueryParameter("SERVICE", "WMS").addQueryParameter("REQUEST", "GetMap").addQueryParameter("VERSION", "1.3.0")
                .addQueryParameter("LAYERS", layer).addQueryParameter("STYLES", "")
                .addQueryParameter("CRS", "EPSG:4326")
                .addQueryParameter("BBOX", "${d(box.south)},${d(box.west)},${d(box.north)},${d(box.east)}")
                .addQueryParameter("WIDTH", "$cols").addQueryParameter("HEIGHT", "$rows")
                .addQueryParameter("FORMAT", "image/x-bil;bits=32")
                .build()
            DemProtocol.WCS2_TIFF -> {
                val crs = wcsSubsetCrs?.let { ",$it" } ?: ""
                base.addQueryParameter("SERVICE", "WCS").addQueryParameter("VERSION", "2.0.1").addQueryParameter("REQUEST", "GetCoverage")
                    .addQueryParameter("COVERAGEID", layer).addQueryParameter("FORMAT", "image/tiff")
                    .addQueryParameter("SUBSET", "Lat$crs(${d(box.south)},${d(box.north)})")
                    .addQueryParameter("SUBSET", "Long$crs(${d(box.west)},${d(box.east)})")
                    .addQueryParameter("SCALESIZE", "Lat($rows),Long($cols)")
                    .build()
            }
        }
    }

    fun decode(bytes: ByteArray, cols: Int, rows: Int): GeoRaster? = when (protocol) {
        DemProtocol.WMS_BIL32 -> Bil32.decode(bytes, cols, rows)
        else -> Tiff.decode(bytes)
    }
}

/** Where elevation comes from, best first. The worldwide fallback is [TERRARIUM]. */
object DemSources {
    private const val CC_BY = "CC BY 4.0"

    val CZ_DMR5G = DemSource(
        id = "cz-dmr5g",
        label = "ČÚZK DMR 5G",
        resolutionM = 2.0,
        protocol = DemProtocol.ARCGIS_EXPORT,
        endpoint = "https://ags.cuzk.gov.cz/arcgis2/rest/services/dmr5g/ImageServer",
        layer = "",
        coverage = Bbox(48.23, 11.93, 51.36, 18.96),
        attribution = "© ČÚZK, DMR 5G ($CC_BY)",
        licence = CC_BY,
    )

    val NL_AHN4 = DemSource(
        id = "nl-ahn4-dtm",
        label = "AHN4 DTM",
        resolutionM = 0.5,
        protocol = DemProtocol.ARCGIS_EXPORT,
        endpoint = "https://ahn.arcgisonline.nl/arcgis/rest/services/Hoogtebestand/AHN4_DTM_50cm/ImageServer",
        layer = "",
        coverage = Bbox(50.7, 3.3, 53.6, 7.25),
        attribution = "AHN4 DTM, Actueel Hoogtebestand Nederland (CC0)",
        licence = "CC0",
    )

    val FR_LIDAR_HD = DemSource(
        id = "fr-lidarhd-mnt",
        label = "IGN LiDAR HD MNT",
        resolutionM = 0.5,
        protocol = DemProtocol.WMS_BIL32,
        endpoint = "https://data.geopf.fr/wms-r/wms",
        layer = "IGNF_LIDAR-HD_MNT_ELEVATION.ELEVATIONGRIDCOVERAGE.LAMB93",
        coverage = Bbox(41.3, -5.2, 51.15, 9.65),
        attribution = "© IGN, LiDAR HD MNT (Licence Ouverte 2.0)",
        licence = "Licence Ouverte 2.0",
    )

    val FR_RGE_ALTI = DemSource(
        id = "fr-rgealti",
        label = "IGN RGE ALTI",
        resolutionM = 1.0,
        protocol = DemProtocol.WMS_BIL32,
        endpoint = "https://data.geopf.fr/wms-r/wms",
        layer = "ELEVATION.ELEVATIONGRIDCOVERAGE.HIGHRES",
        coverage = Bbox(41.3, -5.2, 51.15, 9.65),
        attribution = "© IGN, RGE ALTI (Licence Ouverte 2.0)",
        licence = "Licence Ouverte 2.0",
    )

    val PL_NMT = DemSource(
        id = "pl-nmt",
        label = "GUGiK NMT",
        resolutionM = 1.0,
        protocol = DemProtocol.WCS2_TIFF,
        endpoint = "https://mapy.geoportal.gov.pl/wss/service/PZGIK/NMT/GRID1/WCS/DigitalTerrainModelFormatTIFF",
        layer = "DTM_PL-KRON86-NH_TIFF",
        coverage = Bbox(48.88, 13.75, 54.95, 24.78),
        attribution = "© GUGiK / Geoportal.gov.pl, NMT",
        licence = "open data (free for any purpose)",
        maxAreaKm2 = 6.5,
        wcsSubsetCrs = "http://www.opengis.net/def/crs/EPSG/0/4326",
    )

    val ES_MDT5 = DemSource(
        id = "es-mdt05",
        label = "IGN España MDT 5 m",
        resolutionM = 5.0,
        protocol = DemProtocol.WCS2_TIFF,
        endpoint = "https://servicios.idee.es/wcs-inspire/mdt",
        layer = "Elevacion4258_5",
        coverage = Bbox(27.63, -18.21, 43.95, 4.78),
        attribution = "© Instituto Geográfico Nacional de España, MDT05 ($CC_BY scne.es)",
        licence = "$CC_BY scne.es",
    )

    /** Order = priority for overlapping boxes: the finer product first. */
    val ALL: List<DemSource> = listOf(CZ_DMR5G, NL_AHN4, FR_LIDAR_HD, FR_RGE_ALTI, PL_NMT, ES_MDT5)

    /** Sources whose extent contains [box], best first. */
    fun candidates(box: Bbox): List<DemSource> = ALL.filter { it.coverage.contains(box) }

    val TERRARIUM = TerrainInfo(
        "aws-terrarium", "Coarse worldwide terrain", 30.0, TerrainKind.COARSE,
        "Terrain Tiles (Mapzen), EU-DEM © Copernicus, SRTM © USGS",
    )

    const val TERRARIUM_URL = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium"
}
