package app.fieldtick.map

import app.fieldtick.geo.WebMercator
import app.fieldtick.map.pack.offlineCachingAllowed
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class LidarLayerTest {
    private fun viewport(bounds: GeoBounds) = MapViewport(bounds, 12.0, bounds.center, 0.0)

    @Test
    fun `source selection is limited to intersecting national coverage`() {
        val czech = GeoBounds(50.0, 12.5, 50.01, 12.52)
        val slovak = GeoBounds(48.70, 21.20, 48.75, 21.30)
        val austrian = GeoBounds(47.8, 14.0, 47.81, 14.02)
        val outside = GeoBounds(0.0, 100.0, 0.1, 100.1)

        // National DE/PL boxes intentionally overlap neighbouring countries; selection is by
        // advertised bounds, not by a claim that only one source can serve a border tile.
        assertThat(LidarSources.forBounds(czech)).containsExactly(LidarProvider.CZ, LidarProvider.DE)
        assertThat(LidarSources.forBounds(slovak)).containsExactly(LidarProvider.SK)
        assertThat(LidarSources.forBounds(austrian)).containsExactly(LidarProvider.DE, LidarProvider.AT)
        assertThat(LidarSources.forBounds(outside)).isEmpty()
        assertThat(LidarSources.forBounds(null)).containsExactlyElementsIn(LidarSources.ALL)
    }

    @Test
    fun `WMS requests use the documented hillshade layers and tile bbox`() {
        val z = 14
        val x = WebMercator.lonToTileX(14.4, z).toInt()
        val y = WebMercator.latToTileY(50.0, z).toInt()
        val cz = LidarProvider.CZ.wmsUrl(z, x, y)
        assertThat(cz).startsWith(LidarProvider.CZ.wmsEndpoint + "?")
        assertThat(cz).contains("LAYERS=dmr5g:GrayscaleHillshade")
        assertThat(cz).contains("CRS=EPSG:3857")
        assertThat(cz).contains("FORMAT=image/png")
        val bbox = cz.substringAfter("BBOX=").substringBefore('&').split(',').map { it.toDouble() }
        val tile = WebMercator.tileBounds(z, x, y)
        val (minX, minY) = WebMercator.toMeters(tile.south, tile.west)
        val (maxX, maxY) = WebMercator.toMeters(tile.north, tile.east)
        assertThat(bbox[0]).isWithin(0.01).of(minX)
        assertThat(bbox[1]).isWithin(0.01).of(minY)
        assertThat(bbox[2]).isWithin(0.01).of(maxX)
        assertThat(bbox[3]).isWithin(0.01).of(maxY)
        assertThat(LidarProvider.SK.wmsUrl(z, x, y)).contains("LAYERS=0")
    }

    @Test
    fun `Slovak LIDAR primary is the national WMS and Freemap the verified XYZ fallback`() {
        // This tile contains eastern Slovakia at z10. The equivalent TMS-flipped y is 671 and is 404;
        // the provider's XYZ y=352 returns a real JPEG, so do not flip the MapLibre y coordinate.
        assertThat(LidarProvider.SK.tileUrl(10, 572, 352)).startsWith("https://zbgisws.skgeodesy.sk/zbgis_dmr_wms/service.svc/get?")
        assertThat(LidarProvider.SK.fallbackTileUrl(10, 572, 352)).isEqualTo("https://dmr5-shading.tiles.freemap.sk/10/572/352.jpg")
        assertThat(LidarProvider.SK.tileProvider).isEqualTo(TileProvider.GKU_DMR_SK)
        assertThat(LidarProvider.SK.fallback!!.tileProvider).isEqualTo(TileProvider.FREEMAP_SK)
    }

    @Test
    fun `surrounding providers use advertised CRS tile order and offline policy`() {
        val z = 14
        val plX = WebMercator.lonToTileX(21.0122, z).toInt()
        val plY = WebMercator.latToTileY(52.2297, z).toInt()
        val pl = LidarProvider.PL.wmsUrl(z, plX, plY)
        assertThat(pl).contains("LAYERS=Raster")
        assertThat(pl).contains("CRS=CRS:84")
        assertThat(pl).contains("BBOX=21.005859,52.227799,21.027832,52.241256")
        assertThat(LidarProvider.DE.wmsUrl(z, 8508, 5489)).contains("LAYERS=de_basemapde_web_raster_hillshade")
        assertThat(LidarProvider.HU.wmsUrl(z, 9058, 5729)).contains("LAYERS=EL.DEM25")

        // basemap.at's WMTS ResourceURL is z/TileRow/TileCol, unlike the virtual z/x/y route.
        assertThat(LidarProvider.AT.tileUrl(10, 558, 355))
            .isEqualTo("https://mapsneu.wien.gv.at/basemap/bmapgelaende/grau/google3857/10/355/558.jpeg")
        assertThat(LidarProvider.PL.tileSourceSpec().offlineAllowed).isFalse()
        assertThat(LidarProvider.AT.tileSourceSpec().offlineAllowed).isTrue()
    }

    @Test
    fun `Slovenian LIDAR uses the advertised layer and CRS 84 bbox order`() {
        val z = 14
        val x = WebMercator.lonToTileX(14.5, z).toInt()
        val y = WebMercator.latToTileY(46.05, z).toInt()
        val si = LidarProvider.SI.wmsUrl(z, x, y)
        assertThat(si).startsWith(LidarProvider.SI.wmsEndpoint + "?")
        assertThat(si).contains("LAYERS=SI.GURS.ZPDZ:LIDAR")
        assertThat(si).contains("CRS=CRS:84")
        val bbox = si.substringAfter("BBOX=").substringBefore('&').split(',').map { it.toDouble() }
        val tile = WebMercator.tileBounds(z, x, y)
        // CRS:84 bbox order is west,south,east,north in degrees.
        assertThat(bbox[0]).isWithin(0.0001).of(tile.west)
        assertThat(bbox[1]).isWithin(0.0001).of(tile.south)
        assertThat(bbox[2]).isWithin(0.0001).of(tile.east)
        assertThat(bbox[3]).isWithin(0.0001).of(tile.north)
        assertThat(LidarProvider.SI.tileProvider).isEqualTo(TileProvider.GURS_SI)
        assertThat(LidarProvider.SI.tileSourceSpec().offlineAllowed).isTrue()
        // The proxy routes virtual Slovenian tiles and rejects ones north of the advertised box.
        assertThat(MapProxy.route("/lidar/si/$z/$x/$y.png"))
            .isEqualTo(MapProxy.Route.LidarTile(LidarProvider.SI, z, x, y))
        val northY = WebMercator.latToTileY(47.5, z).toInt()
        assertThat(MapProxy.route("/lidar/si/$z/$x/$northY.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
    }

    @Test
    fun `Slovenian selection prunes to intersecting boxes and draws above its neighbours`() {
        val ljubljana = GeoBounds(46.0, 14.5, 46.01, 14.52)
        // DE's box spans most of Europe; SI's box is the only other one intersecting Ljubljana.
        assertThat(LidarSources.forBounds(ljubljana)).containsExactly(LidarProvider.DE, LidarProvider.SI)
        // Prekmurje sits inside the DE, AT, HU and SI boxes; SI is last in the stack, so where it
        // has real data (the Hungarian service returns an empty tile there) it wins the overlap.
        val prekmurje = GeoBounds(46.5, 16.2, 46.51, 16.22)
        assertThat(LidarSources.forBounds(prekmurje))
            .containsExactly(LidarProvider.DE, LidarProvider.AT, LidarProvider.HU, LidarProvider.SI)
            .inOrder()
        // North of Slovenia's box the neighbouring sources serve alone.
        val upperAustria = GeoBounds(48.3, 14.0, 48.31, 14.02)
        assertThat(LidarSources.forBounds(upperAustria)).doesNotContain(LidarProvider.SI)
    }

    @Test
    fun `proxy recognizes LIDAR tiles and rejects uncovered areas`() {
        val z = 14
        val x = WebMercator.lonToTileX(14.4, z).toInt()
        val y = WebMercator.latToTileY(50.0, z).toInt()
        assertThat(MapProxy.route("/lidar/cz/$z/$x/$y.png"))
            .isEqualTo(MapProxy.Route.LidarTile(LidarProvider.CZ, z, x, y))
        val vx = WebMercator.lonToTileX(16.1, z).toInt()
        val vy = WebMercator.latToTileY(48.05, z).toInt()
        assertThat(MapProxy.route("/lidar/cz/$z/$vx/$vy.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(MapProxy.route("/lidar/cz/4/$x/$y.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
    }

    @Test
    fun `border mask prunes tiles outside the country but inside the box`() {
        // München z10: inside Austria's rectangular box, ~60 km north of the real border.
        val mx = WebMercator.lonToTileX(11.575, 10).toInt()
        val my = WebMercator.latToTileY(48.137, 10).toInt()
        assertThat(mx to my).isEqualTo(544 to 355)
        assertThat(WebMercator.tileBounds(10, mx, my).intersects(LidarProvider.AT.coverage)).isTrue()
        assertThat(MapProxy.route("/lidar/at/$mx/$my.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        // North of Slovenia inside its box (the 46.80–47.04°N band) and south-west of Hungary.
        assertThat(MapProxy.route("/lidar/si/10/553/360.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(MapProxy.route("/lidar/si/10/550/360.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(MapProxy.route("/lidar/hu/8/139/91.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)

        // Tiles that genuinely contain the country are still served: Ljubljana, Innsbruck, and
        // the Villach-area z8 tile whose southern half is Slovenian territory.
        assertThat(MapProxy.route("/lidar/si/10/553/364.png"))
            .isEqualTo(MapProxy.Route.LidarTile(LidarProvider.SI, 10, 553, 364))
        assertThat(MapProxy.route("/lidar/at/10/544/359.png"))
            .isEqualTo(MapProxy.Route.LidarTile(LidarProvider.AT, 10, 544, 359))
        assertThat(MapProxy.route("/lidar/si/8/138/90.png"))
            .isEqualTo(MapProxy.Route.LidarTile(LidarProvider.SI, 8, 138, 90))
    }

    @Test
    fun `western European sources use their verified endpoints and CRS`() {
        // swisstopo WMTS REST: {z}/{x}/{y} order, time dimension "current", Web Mercator.
        assertThat(LidarProvider.CH.tileUrl(14, 8530, 5766)).isEqualTo(
            "https://wmts.geo.admin.ch/1.0.0/ch.swisstopo.swissalti3d-reliefschattierung/default/current/3857/14/8530/5766.png",
        )
        // IGN Géoplateforme WMTS KVP: TILEROW is MapLibre's y, TILECOL its x (z19 is 404, so cap is 18).
        assertThat(LidarProvider.FR.tileUrl(14, 8510, 5661)).isEqualTo(
            "https://data.geopf.fr/wmts?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0" +
                "&LAYER=IGNF_LIDAR-HD_MNT_ELEVATION.ELEVATIONGRIDCOVERAGE.SHADOW&STYLE=normal" +
                "&FORMAT=image/png&TILEMATRIXSET=PM&TILEMATRIX=14&TILEROW=5661&TILECOL=8510",
        )
        assertThat(LidarProvider.FR.maxZoom).isEqualTo(18)
        assertThat(LidarProvider.ES.tileUrl(15, 15787, 12674)).contains("layer=EL.GridCoverageDSM")
        assertThat(LidarProvider.ES.tileUrl(15, 15787, 12674)).contains("TileMatrix=15&TileRow=12674&TileCol=15787")
        assertThat(LidarProvider.ES.maxZoom).isEqualTo(17)
        assertThat(LidarProvider.BE_FL.wmsUrl(14, 8392, 5484)).contains("LAYERS=DHMV_II_HILL_25cm")
        assertThat(LidarProvider.BE_FL.wmsUrl(14, 8392, 5484)).contains("CRS=EPSG:3857")
        assertThat(LidarProvider.BE_WA.wmsUrl(14, 8413, 5523)).contains("LAYERS=0&")
        // The AHN ImageServer takes the tile's Web Mercator extent in "{bbox}" and the static hillshade rule.
        val nl = LidarProvider.NL.tileUrl(14, 8415, 5384)
        assertThat(nl).contains("AHN4_DTM_50cm/ImageServer/exportImage?bbox=545454.634,6865879.629,547900.619,6868325.614")
        assertThat(nl).contains("renderingRule=%7B%22rasterFunction%22%3A%22AHN%20-%20Hillshade%20(statisch)%22%7D")
        assertThat(nl).doesNotContain("{")
        // The EA layer advertises only EPSG:27700 and CRS:84, so it must use lon/lat bbox order.
        val bz = LidarProvider.IT_BZ.wmsUrl(14, 8700, 5800)
        assertThat(bz).startsWith("https://geoservices.buergernetz.bz.it/mapproxy/wms")
        assertThat(bz).contains("LAYERS=p_bz-Elevation")
        assertThat(bz).contains("CRS=EPSG:3857")
        val gb = LidarProvider.GB.wmsUrl(14, 8110, 5310)
        assertThat(gb).contains("LAYERS=Lidar_Composite_Hillshade_DTM_1m")
        assertThat(gb).contains("CRS=CRS:84")
        assertThat(gb).contains("BBOX=-1.801758,53.343993,-1.779785,53.357109")
        for (provider in listOf(
            LidarProvider.CH, LidarProvider.FR, LidarProvider.ES,
            LidarProvider.BE_FL, LidarProvider.BE_WA, LidarProvider.GB, LidarProvider.NL,
            LidarProvider.IT_BZ,
        )) {
            assertThat(provider.tileSourceSpec().offlineAllowed).isTrue()
            assertThat(provider.attribution.text).isNotEmpty()
            assertThat(provider.attribution.url).startsWith("https://")
        }
    }

    @Test
    fun `western European providers are selected by their boxes and routed`() {
        val bern = GeoBounds(46.94, 7.43, 46.96, 7.46)
        // The DE and FR boxes also span Bern; selection is by advertised box only.
        assertThat(LidarSources.forBounds(bern)).containsExactly(LidarProvider.DE, LidarProvider.FR, LidarProvider.CH)
        val strasbourg = GeoBounds(48.57, 7.74, 48.60, 7.77)
        assertThat(LidarSources.forBounds(strasbourg)).containsExactly(LidarProvider.DE, LidarProvider.FR)
        val sheffield = GeoBounds(53.34, -1.80, 53.36, -1.78)
        assertThat(LidarSources.forBounds(sheffield)).containsExactly(LidarProvider.GB)
        val ghent = GeoBounds(51.04, 3.71, 51.06, 3.73)
        assertThat(LidarSources.forBounds(ghent)).containsExactly(LidarProvider.DE, LidarProvider.NL, LidarProvider.BE_FL, LidarProvider.FR)
        val bolzano = GeoBounds(46.49, 11.34, 46.51, 11.36)
        assertThat(LidarSources.forBounds(bolzano)).containsExactly(LidarProvider.DE, LidarProvider.AT, LidarProvider.IT_BZ)
        val madrid = GeoBounds(40.41, -3.71, 40.43, -3.69)
        assertThat(LidarSources.forBounds(madrid)).containsExactly(LidarProvider.ES)
        // Providers without a polygon mask must never be silently dropped by it.
        assertThat(LidarProvider.CH.insideBorders(bern)).isTrue()
        val z = 12
        val x = WebMercator.lonToTileX(7.44, z).toInt()
        val y = WebMercator.latToTileY(46.95, z).toInt()
        assertThat(MapProxy.route("/lidar/ch/$z/$x/$y.png"))
            .isEqualTo(MapProxy.Route.LidarTile(LidarProvider.CH, z, x, y))
        assertThat(MapProxy.route("/lidar/be-fl/$z/$x/$y.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        val bx = WebMercator.lonToTileX(4.4, z).toInt()
        val by = WebMercator.latToTileY(51.0, z).toInt()
        assertThat(MapProxy.route("/lidar/be-fl/$z/$bx/$by.png"))
            .isEqualTo(MapProxy.Route.LidarTile(LidarProvider.BE_FL, z, bx, by))
    }

    @Test
    fun `layer state exposes loading ready errors and unavailable coverage`() {
        val controller = LidarLayerController()
        assertThat(controller.state.value.status).isEqualTo(LidarLayerStatus.OFF)

        controller.setEnabled(true)
        assertThat(controller.state.value.status).isEqualTo(LidarLayerStatus.LOADING)
        controller.onStyleReady()
        assertThat(controller.state.value.status).isEqualTo(LidarLayerStatus.READY)

        controller.onTileResponse(LidarProvider.CZ, 503, "text/html")
        assertThat(controller.state.value.status).isEqualTo(LidarLayerStatus.ERROR)
        assertThat(controller.state.value.reason).isEqualTo(LidarLayerReason.HTTP)
        assertThat(controller.state.value.detail).isEqualTo("HTTP 503")
        controller.onTileResponse(LidarProvider.CZ, 200, "image/png")
        assertThat(controller.state.value.status).isEqualTo(LidarLayerStatus.READY)

        controller.onViewport(viewport(GeoBounds(0.0, 100.0, 0.1, 100.1)))
        assertThat(controller.state.value.status).isEqualTo(LidarLayerStatus.UNAVAILABLE)
        assertThat(controller.state.value.reason).isEqualTo(LidarLayerReason.OUTSIDE_COVERAGE)
        controller.setEnabled(false)
        assertThat(controller.state.value).isEqualTo(LidarLayerState())
    }

    @Test
    fun `offline styles omit providers that disallow harvesting`() {
        val selection = MapLayerSelection(lidar = true)
        val styles = listOf(
            StyleComposer.composeOpenFreeMap(
                StyleFixtures.LIBERTY, "liberty", MapProxy.BASE_URL,
                hillshade = false, name = "FT", layerSelection = selection, offline = true,
            ),
            StyleComposer.composeSatellite(
                MapProxy.BASE_URL, layerSelection = selection, offline = true,
            ),
        )
        for (text in styles) {
            val style = Json.parseToJsonElement(text).jsonObject
            val sources = style.getValue("sources").jsonObject
            val layerIds = style.getValue("layers").jsonArray.map {
                it.jsonObject.getValue("id").jsonPrimitive.content
            }
            for (provider in LidarSources.ALL) {
                assertThat(sources.containsKey(provider.sourceId)).isEqualTo(provider.offlineCachingAllowed)
                assertThat(layerIds.contains(provider.layerId)).isEqualTo(provider.offlineCachingAllowed)
            }
        }
    }

    @Test
    fun `offline planning and style variants include LIDAR only on request`() {
        val area = GeoBounds(50.0, 14.0, 50.01, 14.02)
        val withLidar = OfflinePlanner.estimate(OfflineRequest("cz", BaseMap.TOPO, area, 10, 12, true))
        val withoutLidar = OfflinePlanner.estimate(OfflineRequest("cz", BaseMap.TOPO, area, 10, 12, false))
        assertThat(withLidar.perProvider.map { it.provider }).contains(TileProvider.CUZK)
        assertThat(withoutLidar.perProvider.map { it.provider }).doesNotContain(TileProvider.CUZK)
        assertThat(BaseMap.TOPO.styleUrl(true)).endsWith("?lidar=1")

        val style = Json.parseToJsonElement(StyleComposer.composeSatellite(MapProxy.BASE_URL, lidar = true)).jsonObject
        val sources = style.getValue("sources").jsonObject
        for (provider in LidarSources.ALL) {
            assertThat(sources.containsKey(provider.sourceId)).isTrue()
            assertThat(style.getValue("layers").jsonArray.any {
                it.jsonObject.getValue("id").jsonPrimitive.content == provider.layerId
            }).isTrue()
        }
    }
}
