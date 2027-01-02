package app.fieldtick.map

import app.fieldtick.geo.WebMercator
import app.fieldtick.map.reproject.WmtsTileMatrixSet
import java.util.Locale
import kotlin.math.abs

/** What an epoch shows: survey-grade aerial photography, or a military survey map sheet. */
enum class HistoricKind { ORTHOPHOTO, MILITARY_SURVEY }

/** A name in the three languages of the app (proper names are usually the same in all of them). */
data class LocalizedText(val en: String, val cs: String = en, val sk: String = cs) {
    /** [language] is an ISO 639-1 code; anything but "cs" and "sk" reads English. */
    fun resolve(language: String): String = when (language) {
        "cs" -> cs
        "sk" -> sk
        else -> en
    }
}

/**
 * Where the tiles of an epoch come from: a Web Mercator source ([Xyz], [Wms]) that the proxy forwards, or a national-CRS WMTS
 * ([ReprojectedWmts]) that the app warps on the device.
 */
sealed interface HistoricTileSource {
    val minZoom: Int
    val maxZoom: Int

    /** File extension of the virtual tile path the map requests (`jpg` or `png`). */
    val extension: String

    /** Edge of one source tile in pixels; the map scales it (MapLibre draws 256 px tiles at half the zoom step). */
    val tileSizePx: Int

    /** The real upstream URL of slippy tile [z]/[x]/[y] (y counted from the north, the XYZ convention). */
    fun tileUrl(z: Int, x: Int, y: Int): String

    /** A ready tile URL with `{z}`, `{x}` and `{y}` placeholders: XYZ, or a RESTful WMTS in a Web Mercator matrix set. */
    data class Xyz(
        val urlTemplate: String,
        override val minZoom: Int,
        override val maxZoom: Int,
        override val extension: String = "jpg",
        override val tileSizePx: Int = 256,
    ) : HistoricTileSource {
        override fun tileUrl(z: Int, x: Int, y: Int): String =
            urlTemplate.replace("{z}", z.toString()).replace("{x}", x.toString()).replace("{y}", y.toString())
    }

    /** True when the upstream CRS is not Web Mercator: the tiles are warped on the device ([ReprojectedWmts]). */
    val needsReprojection: Boolean get() = false

    /**
     * A RESTful WMTS in a national CRS (S-JTSK, EPSG:5514): the CENIA military surveys and historical orthophoto. The map can
     * only draw EPSG:3857, so the proxy route `historic/<id>/<OUTPUT_VERSION>/z/x/y.png` hands these epochs to
     * [app.fieldtick.map.reproject.ReprojectedTileService], which fetches the few source tiles a Web Mercator tile needs and
     * warps them locally. [urlTemplate] has `{TileMatrixSet}`, `{TileMatrix}`, `{TileRow}`, `{TileCol}` placeholders; [matrix]
     * is the service's matrix set (from its GetCapabilities). [minZoom] is where the decimated coarse source levels stop
     * showing speckle; [tileSizePx] is the warped tile size.
     */
    data class ReprojectedWmts(
        val urlTemplate: String,
        val tileMatrixSet: String,
        val sourceCrs: String,
        val matrix: WmtsTileMatrixSet,
        override val minZoom: Int,
        override val maxZoom: Int,
        override val extension: String = "png",
        override val tileSizePx: Int = 256,
    ) : HistoricTileSource {
        override val needsReprojection: Boolean get() = true

        fun upstreamUrl(level: Int, row: Int, col: Int): String = urlTemplate
            .replace("{TileMatrixSet}", tileMatrixSet).replace("{TileMatrix}", level.toString())
            .replace("{TileRow}", row.toString()).replace("{TileCol}", col.toString())

        override fun tileUrl(z: Int, x: Int, y: Int): String =
            throw UnsupportedOperationException("$sourceCrs tiles are served by the reprojecting tile service, not by URL")

        companion object {
            /** Path segment after the epoch id. Bump it when the warp output changes: MapLibre's cache keys on the URL. */
            const val OUTPUT_VERSION = "r1"
        }
    }

    /**
     * A WMS GetMap in EPSG:3857, one request per tile. [noDataTransparent] is for a service that covers an area only in part
     * (the ČÚZK archive years): tiles are asked for with `TRANSPARENT=TRUE` (PNG), so no data shows the map below, the proxy
     * also makes the scan's black collars transparent ([TileMasker.keyCollar]) and [HistoricCoverage] probes whether the view
     * has imagery at all.
     */
    data class Wms(
        val baseUrl: String,
        val layers: String,
        override val minZoom: Int,
        override val maxZoom: Int,
        val format: String = "image/jpeg",
        val version: String = "1.3.0",
        val styles: String = "",
        override val extension: String = "jpg",
        override val tileSizePx: Int = 256,
        val noDataTransparent: Boolean = false,
    ) : HistoricTileSource {
        override fun tileUrl(z: Int, x: Int, y: Int): String =
            WmsTileUrl.build(baseUrl, layers, z, x, y, format, version, tileSizePx, styles, noDataTransparent)

        /** GetMap of the slippy tiles [x0]..[x1] by [y0]..[y1] at zoom [z] as one [sizePx] square image (the coverage probe). */
        fun rangeUrl(z: Int, x0: Int, y0: Int, x1: Int, y1: Int, sizePx: Int): String =
            WmsTileUrl.build(baseUrl, layers, z, x0, y0, format, version, sizePx, styles, noDataTransparent, x1, y1)
    }

    /**
     * Several [Wms] years of one service drawn as one map (a [HistoricPeriods] entry shown from a distance): [members] are the
     * years in priority order, the first one on top. Colour years ([mergeOnDevice] false) are one server composite (`LAYERS`
     * lists the bottom layer first, so the reversed list); the grey years are fetched one by one and merged on the device,
     * because the server draws every year's black collars over the other years' imagery ([TileMasker.composeLayers]).
     */
    data class WmsComposite(
        val members: List<HistoricEpoch>,
        val mergeOnDevice: Boolean,
        override val minZoom: Int,
        override val maxZoom: Int,
        override val extension: String = "png",
        override val tileSizePx: Int = 256,
    ) : HistoricTileSource {
        init {
            require(members.isNotEmpty() && members.all { it.source is Wms }) { "a composite needs Wms members" }
        }

        private val wms: List<Wms> get() = members.map { it.source as Wms }

        /** The one server GetMap of the whole stack. */
        override fun tileUrl(z: Int, x: Int, y: Int): String {
            val bottomFirst = wms.asReversed()
            val first = bottomFirst.first()
            return WmsTileUrl.build(
                first.baseUrl, bottomFirst.joinToString(",") { it.layers }, z, x, y, first.format, first.version, tileSizePx,
                bottomFirst.joinToString(",") { it.styles }, transparent = true,
            )
        }
    }
}

/** The licence line of an epoch, shown in the attribution and the privacy notes; [url] opens the service terms. */
data class HistoricLicence(val summary: String, val url: String)

/**
 * One historic imagery epoch: a dated raster for an area. [yearFrom]..[yearTo] is the year (or range) the imagery was taken.
 * [coverage] is a request-pruning union of boxes (a border tile is still answered by the service), not a claim about pixels.
 */
data class HistoricEpoch(
    val id: String,
    val label: LocalizedText,
    val yearFrom: Int,
    val yearTo: Int = yearFrom,
    val kind: HistoricKind,
    val coverage: List<GeoBounds>,
    val source: HistoricTileSource,
    val attribution: LocalizedText,
    val attributionUrl: String,
    val licence: HistoricLicence,
    /** Replaces the numeric year on the timeline stop ("Today" for the current orthophoto); null shows [yearLabel]. */
    val yearText: LocalizedText? = null,
    /**
     * False keeps the epoch in the catalogue data but out of the app (not in [HistoricImagery.EPOCHS], so no timeline stop and
     * no proxy route): for a source whose licence is not confirmed.
     */
    val enabled: Boolean = true,
) {
    init {
        require(id.isNotBlank() && id.all { it.isLetterOrDigit() || it == '-' || it == '_' }) { "bad epoch id: $id" }
        require(yearTo >= yearFrom) { "years out of order in $id" }
        require(coverage.isNotEmpty() && coverage.all { it.isValid }) { "bad coverage of $id" }
    }

    /** The year shown on the timeline stop: "1953", or "1876–1880" (an en dash, no spaces) for a range. */
    val yearLabel: String get() = if (yearTo == yearFrom) yearFrom.toString() else "$yearFrom\u2013$yearTo"

    /** The stop label in [language]: [yearText] when set, else [yearLabel]. */
    fun yearLabelIn(language: String): String = yearText?.resolve(language) ?: yearLabel

    /** Sort key: the middle of the range. */
    val year: Double get() = (yearFrom + yearTo) / 2.0

    fun covers(bounds: GeoBounds): Boolean = coverage.any { it.intersects(bounds) }

    /** The stable virtual tile path below the proxy host (`historic/<id>/{z}/{x}/{y}.<ext>`, with the output version segment after the id for reprojected epochs). */
    val virtualPath: String
        get() = if (source is HistoricTileSource.ReprojectedWmts) "historic/$id/${HistoricTileSource.ReprojectedWmts.OUTPUT_VERSION}" else "historic/$id"

    fun tileTemplate(base: String): String = "$base/$virtualPath/{z}/{x}/{y}.${source.extension}"

    val attributionHtml: String get() = "<a href=\"$attributionUrl\">${attribution.en}</a>"
}

/** The historic imagery catalogue and the pure rules on it. Adding a source is one more [HistoricEpoch] in [EPOCHS]. */
object HistoricImagery {
    /** The MapLibre zoom is fractional: a source with minZoom 12 draws from zoom 11.5 on. Shared with the layer status engine. */
    const val ZOOM_TOLERANCE = 0.5

    /** Every epoch the app knows, oldest first (ties by id, so the order is stable). */
    val EPOCHS: List<HistoricEpoch> = sorted(HistoricSources.ALL.filter { it.enabled })

    /** Sorts [epochs] by year, then by kind and id. */
    fun sorted(epochs: List<HistoricEpoch>): List<HistoricEpoch> =
        epochs.sortedWith(compareBy<HistoricEpoch>({ it.year }, { it.yearFrom }, { it.kind }, { it.id }))

    fun byId(id: String?, epochs: List<HistoricEpoch> = EPOCHS): HistoricEpoch? = epochs.firstOrNull { it.id == id }

    /**
     * The epochs whose coverage meets the view, oldest first. Null or invalid [bounds] (the camera has not reported yet)
     * lists everything, like the other layer registries.
     */
    fun availableFor(bounds: GeoBounds?, epochs: List<HistoricEpoch> = EPOCHS): List<HistoricEpoch> =
        if (bounds == null || !bounds.isValid) epochs else epochs.filter { it.covers(bounds) }

    /**
     * The epochs of [available] that have tiles at map [zoom] (null = unknown, everything): an epoch whose source starts above
     * the view's zoom is not offered yet (the military surveys need a close view; see [HistoricTileSource.minZoom]).
     * The MapLibre zoom is fractional; a source with minZoom 12 draws from zoom 11.5 on, which rounds to 12.
     */
    fun atZoom(available: List<HistoricEpoch>, zoom: Double?): List<HistoricEpoch> =
        if (zoom == null) available else available.filter { zoom >= it.source.minZoom - ZOOM_TOLERANCE }

    /**
     * The epoch to draw: the user's choice when it is available in the view, otherwise the available epoch nearest in time
     * (so panning from Bohemia to an area with other dates keeps a sensible map instead of nothing). Null when none is available.
     * The stored choice is not changed, so panning back restores it.
     */
    fun effective(available: List<HistoricEpoch>, chosenId: String?, all: List<HistoricEpoch> = EPOCHS): HistoricEpoch? {
        if (available.isEmpty()) return null
        available.firstOrNull { it.id == chosenId }?.let { return it }
        val wanted = byId(chosenId, all)?.year ?: return available.first()
        return available.minWithOrNull(compareBy({ abs(it.year - wanted) }, { it.year }))
    }
}

/** WMS GetMap URL of a slippy tile in EPSG:3857, shared by the national orthophoto proxy routes and [HistoricTileSource.Wms]. */
object WmsTileUrl {
    /**
     * The URL of tile [x],[y] at zoom [z], or of the block of tiles up to [x1],[y1] (inclusive) when those are given, drawn at
     * [sizePx] x [sizePx]. [transparent] adds `TRANSPARENT=TRUE` (needs a format with alpha: PNG).
     */
    fun build(
        baseUrl: String,
        layers: String,
        z: Int,
        x: Int,
        y: Int,
        format: String,
        version: String = "1.3.0",
        sizePx: Int = 256,
        styles: String = "",
        transparent: Boolean = false,
        x1: Int = x,
        y1: Int = y,
    ): String {
        val size = WebMercator.CIRCUMFERENCE_M / (1L shl z)
        val origin = WebMercator.CIRCUMFERENCE_M / 2
        val minX = -origin + x * size
        val maxX = -origin + (x1 + 1) * size
        val maxY = origin - y * size
        val minY = origin - (y1 + 1) * size
        fun f(v: Double) = String.format(Locale.ROOT, "%.3f", v)
        // 1.3.0 names the CRS parameter "CRS"; 1.1.1 and older "SRS". Both use x,y order for EPSG:3857.
        val crs = if (version == "1.3.0") "CRS" else "SRS"
        return "$baseUrl?SERVICE=WMS&VERSION=$version&REQUEST=GetMap&LAYERS=$layers&STYLES=$styles&$crs=EPSG:3857" +
            "&BBOX=${f(minX)},${f(minY)},${f(maxX)},${f(maxY)}&WIDTH=$sizePx&HEIGHT=$sizePx&FORMAT=$format" +
            if (transparent) "&TRANSPARENT=TRUE" else ""
    }
}
