package app.fieldtick.map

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
        val outside = GeoBounds(40.0, 0.0, 40.1, 0.1)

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
        val x = GeoMath.lonToTileX(14.4, z).toInt()
        val y = GeoMath.latToTileY(50.0, z).toInt()
        val cz = LidarProvider.CZ.wmsUrl(z, x, y)
        assertThat(cz).startsWith(LidarProvider.CZ.wmsEndpoint + "?")
        assertThat(cz).contains("LAYERS=dmr5g:GrayscaleHillshade")
        assertThat(cz).contains("CRS=EPSG:3857")
        assertThat(cz).contains("FORMAT=image/png")
        val bbox = cz.substringAfter("BBOX=").substringBefore('&').split(',').map { it.toDouble() }
        val tile = GeoMath.tileBounds(z, x, y)
        val (minX, minY) = GeoMath.toWebMercator(tile.south, tile.west)
        val (maxX, maxY) = GeoMath.toWebMercator(tile.north, tile.east)
        assertThat(bbox[0]).isWithin(0.01).of(minX)
        assertThat(bbox[1]).isWithin(0.01).of(minY)
        assertThat(bbox[2]).isWithin(0.01).of(maxX)
        assertThat(bbox[3]).isWithin(0.01).of(maxY)
        assertThat(LidarProvider.SK.wmsUrl(z, x, y)).contains("LAYERS=0")
    }

    @Test
    fun `Slovak LIDAR uses the verified direct XYZ hillshade source`() {
        // This tile contains eastern Slovakia at z10. The equivalent TMS-flipped y is 671 and is 404;
        // the provider's XYZ y=352 returns a real JPEG, so do not flip the MapLibre y coordinate.
        val url = LidarProvider.SK.tileUrl(10, 572, 352)
        assertThat(url).isEqualTo("https://dmr5-shading.tiles.freemap.sk/10/572/352.jpg")
        assertThat(LidarProvider.SK.tileProvider).isEqualTo(TileProvider.FREEMAP_SK)
    }

    @Test
    fun `surrounding providers use advertised CRS tile order and offline policy`() {
        val z = 14
        val plX = GeoMath.lonToTileX(21.0122, z).toInt()
        val plY = GeoMath.latToTileY(52.2297, z).toInt()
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
        val x = GeoMath.lonToTileX(14.5, z).toInt()
        val y = GeoMath.latToTileY(46.05, z).toInt()
        val si = LidarProvider.SI.wmsUrl(z, x, y)
        assertThat(si).startsWith(LidarProvider.SI.wmsEndpoint + "?")
        assertThat(si).contains("LAYERS=SI.GURS.ZPDZ:LIDAR")
        assertThat(si).contains("CRS=CRS:84")
        val bbox = si.substringAfter("BBOX=").substringBefore('&').split(',').map { it.toDouble() }
        val tile = GeoMath.tileBounds(z, x, y)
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
        val northY = GeoMath.latToTileY(47.5, z).toInt()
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
        val x = GeoMath.lonToTileX(14.4, z).toInt()
        val y = GeoMath.latToTileY(50.0, z).toInt()
        assertThat(MapProxy.route("/lidar/cz/$z/$x/$y.png"))
            .isEqualTo(MapProxy.Route.LidarTile(LidarProvider.CZ, z, x, y))
        val vx = GeoMath.lonToTileX(16.1, z).toInt()
        val vy = GeoMath.latToTileY(48.05, z).toInt()
        assertThat(MapProxy.route("/lidar/cz/$z/$vx/$vy.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(MapProxy.route("/lidar/cz/4/$x/$y.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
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

        controller.onViewport(viewport(GeoBounds(40.0, 0.0, 40.1, 0.1)))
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
                assertThat(sources.containsKey(provider.sourceId)).isEqualTo(provider.offlineAllowed)
                assertThat(layerIds.contains(provider.layerId)).isEqualTo(provider.offlineAllowed)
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
