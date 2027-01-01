package app.fieldtick.map.reproject

import app.fieldtick.geo.GeoBounds
import app.fieldtick.map.Attribution
import app.fieldtick.map.RasterTileProvider
import app.fieldtick.map.StyleComposer
import app.fieldtick.map.TileProvider
import app.fieldtick.map.TileSourceType

/**
 * A raster map that a WMTS publishes only in a national projection (EPSG:5514 S-JTSK today), shown on FieldTick's Web-Mercator
 * map: the phone fetches the few source tiles a visible tile needs and warps them locally ([ReprojectedTileService]).
 *
 * It is a [RasterTileProvider], so it fits everything that already works with the optional layers: the style composer and
 * `RasterSourceSpec` use [tileTemplate], `tileSourceSpec()` gives the offline description ([offlineAllowed] false until the
 * licence is confirmed). To put it on the map, add [app.fieldtick.map.ui.ReprojectedWmtsPlugin] to the map's plugin list.
 */
class ReprojectedWmtsSource(
    /** Short stable id; part of the virtual tile path and of every cache key. */
    val id: String,
    /** Upstream tile URL with `{level}`, `{col}` and `{row}` placeholders (TileMatrix id, TileCol, TileRow). */
    val upstreamTemplate: String,
    val matrix: WmtsTileMatrixSet,
    /** The source's data area in WGS84; tiles of the visible map outside it are answered locally without any request. */
    override val coverage: GeoBounds,
    override val minZoom: Int,
    override val maxZoom: Int,
    override val attribution: Attribution,
    override val tileProvider: TileProvider,
    override val offlineAllowed: Boolean = false,
    /** Width and height of the warped tiles, a multiple of [TileWarper.DEFAULT_GRID_STEP]; 256 matches the other overlays. */
    val outputPx: Int = 256,
) : RasterTileProvider {
    override val sourceId: String get() = "fieldtick-historic-$id"
    override val layerId: String get() = "$sourceId-layer"
    override val sourceType: TileSourceType get() = TileSourceType.RASTER

    override fun tileTemplate(base: String): String = "$base/$VIRTUAL_DIR/$id/{z}/{x}/{y}.png"

    override fun tileSourceSpec() = super.tileSourceSpec().copy(tileSize = outputPx)

    /** The upstream URL of one source tile. */
    fun upstreamUrl(tile: SourceTile): String =
        upstreamTemplate.replace("{level}", tile.level.toString()).replace("{col}", tile.col.toString()).replace("{row}", tile.row.toString())

    companion object {
        /** First segment of the virtual tile path. Bump the number when the warp output changes: MapLibre's cache keys on the URL. */
        const val VIRTUAL_DIR = "reproj1"

        /** The 512 px, 13-level S-JTSK matrix set of the CENIA MapCache services (`jtsk:epsg:5514`). */
        val CENIA_5514: WmtsTileMatrixSet = WmtsTileMatrixSet.doubling(
            topLeftX = -925_000.0, topLeftY = -920_000.0, tilePx = 512, level0ScaleDenominator = 3_657_600.0, levels = 13,
        )
    }
}

/**
 * The reprojected maps FieldTick knows. **Disabled by default** ([enabled]): the licence of the CENIA services is being
 * confirmed, and nothing here touches the network while it is off (the proxy answers these tiles 404 locally, the plugin is not
 * added). The historic-imagery timeline flips it when the licence is settled.
 */
object ReprojectedWmtsCatalogue {
    @Volatile
    var enabled: Boolean = false

    /** III. vojenské mapování (Third Military Survey, Czech lands, 1:25 000, 1876-1878), CENIA MapCache, EPSG:5514 only. */
    val MILITARY_SURVEY_III = ReprojectedWmtsSource(
        id = "cenia-voj3",
        upstreamTemplate = "https://gis.cenia.cz/mapcache/III_vojenske_mapovani/wmts/1.0.0/III_vojenske_mapovani/default/" +
            "jtsk:epsg:5514/{level}/{row}/{col}.jpgpng",
        matrix = ReprojectedWmtsSource.CENIA_5514,
        coverage = StyleComposer.CZ_COVERAGE,
        minZoom = 6,
        maxZoom = 16,
        attribution = Attribution("III. vojenské mapování – CENIA", "https://gis.cenia.cz/"),
        tileProvider = TileProvider.CENIA,
    )

    val ALL: List<ReprojectedWmtsSource> = listOf(MILITARY_SURVEY_III)

    /** The source with virtual-path [id], or null while the catalogue is disabled or the id is unknown. */
    fun byId(id: String): ReprojectedWmtsSource? = if (enabled) ALL.firstOrNull { it.id == id } else null
}
