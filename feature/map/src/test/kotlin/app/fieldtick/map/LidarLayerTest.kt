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
        val czech = GeoBounds(50.0, 14.0, 50.01, 14.02)
        val slovak = GeoBounds(48.70, 21.20, 48.75, 21.30)
        val vienna = GeoBounds(48.0, 16.0, 48.1, 16.5)

        assertThat(LidarSources.forBounds(czech)).containsExactly(LidarProvider.CZ)
        assertThat(LidarSources.forBounds(slovak)).containsExactly(LidarProvider.SK)
        assertThat(LidarSources.forBounds(vienna)).isEmpty()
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

        controller.onViewport(viewport(GeoBounds(48.0, 16.0, 48.1, 16.5)))
        assertThat(controller.state.value.status).isEqualTo(LidarLayerStatus.UNAVAILABLE)
        assertThat(controller.state.value.reason).isEqualTo(LidarLayerReason.OUTSIDE_COVERAGE)
        controller.setEnabled(false)
        assertThat(controller.state.value).isEqualTo(LidarLayerState())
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
