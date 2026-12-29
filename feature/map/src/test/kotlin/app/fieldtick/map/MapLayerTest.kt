package app.fieldtick.map

import app.fieldtick.geo.WebMercator
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class MapLayerTest {
    private fun viewport(bounds: GeoBounds) = MapViewport(bounds, 12.0, bounds.center, 0.0)

    @Test
    fun `provider registry offers national and global coverage without inventing offline terms`() {
        val czech = GeoBounds(50.0, 14.0, 50.01, 14.02)
        val vienna = GeoBounds(48.0, 16.0, 48.1, 16.5)

        assertThat(MapLayerProviders.forBounds(MapLayerKind.SATELLITE, czech))
            .containsExactly(MapLayerProvider.SATELLITE_GLOBAL, MapLayerProvider.SATELLITE_CZ)
            .inOrder()
        assertThat(MapLayerProviders.forBounds(MapLayerKind.SATELLITE, vienna))
            .containsExactly(MapLayerProvider.SATELLITE_GLOBAL)
        assertThat(MapLayerProvider.TOURIST_GLOBAL.offlineAllowed).isFalse()
        assertThat(MapLayerProvider.SATELLITE_GLOBAL.offlineAllowed).isTrue()
        assertThat(MapLayerProvider.TERRAIN_GLOBAL.offlineAllowed).isTrue()
    }

    @Test
    fun `virtual routes preserve provider tile order and zoom limits`() {
        val z = 14
        val x = WebMercator.lonToTileX(14.4, z).toInt()
        val y = WebMercator.latToTileY(50.0, z).toInt()
        val global = MapProxy.route("/layers/satellite/global/$z/$x/$y.jpg") as MapProxy.Route.LayerTile
        assertThat(global.provider).isEqualTo(MapLayerProvider.SATELLITE_GLOBAL)
        assertThat(global.provider.upstreamUrl(z, x, y))
            .isEqualTo("https://tiles.maps.eox.at/wmts/1.0.0/s2cloudless_3857/default/g/$z/$y/$x.jpg")

        val tourist = MapProxy.route("/layers/tourist/opentopomap/$z/$x/$y.png") as MapProxy.Route.LayerTile
        assertThat(tourist.provider.upstreamUrl(z, x, y))
            .isEqualTo("https://a.tile.opentopomap.org/$z/$x/$y.png")
        val terrainZ = 12
        val terrainX = WebMercator.lonToTileX(14.4, terrainZ).toInt()
        val terrainY = WebMercator.latToTileY(50.0, terrainZ).toInt()
        val terrain = MapProxy.route("/layers/terrain/aws/$terrainZ/$terrainX/$terrainY.png") as MapProxy.Route.LayerTile
        assertThat(terrain.provider.upstreamUrl(terrainZ, terrainX, terrainY))
            .isEqualTo("${MapProxy.DEM_UPSTREAM}/$terrainZ/$terrainX/$terrainY.png")

        assertThat(MapProxy.route("/layers/satellite/global/19/$x/$y.jpg"))
            .isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(MapProxy.route("/layers/tourist/opentopomap/18/$x/$y.png"))
            .isInstanceOf(MapProxy.Route.NotFound::class.java)
    }

    @Test
    fun `style variants include selected layers and offline styles omit online only tourist tiles`() {
        val selection = MapLayerSelection(satellite = true, terrain = true, tourist = true)
        fun compose(offline: Boolean) = Json.parseToJsonElement(
            StyleComposer.composeOpenFreeMap(
                StyleFixtures.LIBERTY, "liberty", MapProxy.BASE_URL,
                hillshade = false, name = "FT", layerSelection = selection, offline = offline,
            ),
        ).jsonObject

        val online = compose(false)
        val onlineSources = online.getValue("sources").jsonObject
        assertThat(onlineSources.containsKey(MapLayerProvider.SATELLITE_GLOBAL.sourceId)).isTrue()
        assertThat(onlineSources.containsKey(MapLayerProvider.TERRAIN_GLOBAL.sourceId)).isTrue()
        assertThat(onlineSources.containsKey(MapLayerProvider.TOURIST_GLOBAL.sourceId)).isTrue()

        val offline = compose(true)
        val offlineSources = offline.getValue("sources").jsonObject
        assertThat(offlineSources.containsKey(MapLayerProvider.TOURIST_GLOBAL.sourceId)).isFalse()
        assertThat(offlineSources.containsKey(MapLayerProvider.SATELLITE_GLOBAL.sourceId)).isTrue()
        val offlineLayerIds = offline.getValue("layers").jsonArray.map {
            it.jsonObject.getValue("id").jsonPrimitive.content
        }
        assertThat(offlineLayerIds).doesNotContain(MapLayerProvider.TOURIST_GLOBAL.layerId)

        val url = BaseMap.TOPO.styleUrl(selection, offline = true)
        assertThat(url).contains("satellite=1")
        assertThat(url).contains("terrain=1")
        assertThat(url).contains("tourist=1")
        assertThat(url).contains("offline=1")
    }

    @Test
    fun `aerial style puts global imagery below national orthophotos`() {
        val style = Json.parseToJsonElement(
            StyleComposer.composeSatellite(MapProxy.BASE_URL, layerSelection = MapLayerSelection(satellite = true)),
        ).jsonObject
        val ids = style.getValue("layers").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }
        assertThat(ids).containsExactly(
            "background",
            MapLayerProvider.SATELLITE_GLOBAL.layerId,
            "ortho-sk",
            "ortho-cz",
        ).inOrder()
    }

    @Test
    fun `satellite base includes non satellite layers in offline styles`() {
        val style = Json.parseToJsonElement(
            StyleComposer.composeSatellite(
                MapProxy.BASE_URL,
                layerSelection = MapLayerSelection(terrain = true, tourist = true),
                offline = true,
            ),
        ).jsonObject
        val ids = style.getValue("layers").jsonArray.map {
            it.jsonObject.getValue("id").jsonPrimitive.content
        }
        assertThat(ids).contains(MapLayerProvider.TERRAIN_GLOBAL.layerId)
        assertThat(ids).doesNotContain(MapLayerProvider.TOURIST_GLOBAL.layerId)
        assertThat(style.getValue("sources").jsonObject.containsKey(MapLayerProvider.TERRAIN_GLOBAL.sourceId)).isTrue()
    }

    @Test
    fun `offline planner excludes online only tiles and does not duplicate base sources`() {
        val area = GeoBounds(50.0, 14.0, 50.01, 14.02)
        val tourist = OfflinePlanner.estimate(
            OfflineRequest("tourist", BaseMap.STANDARD, area, 10, 12, layers = MapLayerSelection(tourist = true)),
        )
        assertThat(tourist.perProvider.map { it.provider }).doesNotContain(TileProvider.OPEN_TOPO_MAP)

        val base = OfflinePlanner.estimate(OfflineRequest("base", BaseMap.SATELLITE, area, 12, 14))
        val withGlobal = OfflinePlanner.estimate(
            OfflineRequest("global", BaseMap.SATELLITE, area, 12, 14, layers = MapLayerSelection(satellite = true)),
        )
        assertThat(withGlobal.perProvider.map { it.provider }).contains(TileProvider.EOX_SENTINEL2)
        assertThat(withGlobal.perProvider.single { it.provider == TileProvider.CUZK }.tiles)
            .isEqualTo(base.perProvider.single { it.provider == TileProvider.CUZK }.tiles)
    }

    @Test
    fun `layer state exposes loading ready errors and unavailable coverage`() {
        val controller = MapLayerController(
            MapLayerKind.SATELLITE,
            listOf(MapLayerProvider.SATELLITE_CZ),
        )
        assertThat(controller.state.value.status).isEqualTo(MapLayerStatus.OFF)

        controller.setEnabled(true)
        assertThat(controller.state.value.status).isEqualTo(MapLayerStatus.LOADING)
        controller.onStyleReady()
        assertThat(controller.state.value.status).isEqualTo(MapLayerStatus.READY)

        controller.onTileResponse(MapLayerProvider.SATELLITE_CZ, 503, "text/html")
        assertThat(controller.state.value.status).isEqualTo(MapLayerStatus.ERROR)
        assertThat(controller.state.value.reason).isEqualTo(MapLayerReason.HTTP)
        assertThat(controller.state.value.detail).isEqualTo("HTTP 503")
        controller.onTileResponse(MapLayerProvider.SATELLITE_CZ, 200, "image/jpeg")
        assertThat(controller.state.value.status).isEqualTo(MapLayerStatus.READY)

        controller.onTileResponse(MapLayerProvider.SATELLITE_CZ, 404, "text/html")
        assertThat(controller.state.value.status).isEqualTo(MapLayerStatus.UNAVAILABLE)
        assertThat(controller.state.value.reason).isEqualTo(MapLayerReason.NO_DATA)
        controller.onTileError(MapLayerProvider.SATELLITE_CZ, "offline")
        assertThat(controller.state.value.reason).isEqualTo(MapLayerReason.NETWORK)
        controller.onTileResponse(MapLayerProvider.SATELLITE_CZ, 200, "text/html")
        assertThat(controller.state.value.reason).isEqualTo(MapLayerReason.INVALID_RESPONSE)

        controller.onViewport(viewport(GeoBounds(48.0, 16.0, 48.1, 16.5)))
        assertThat(controller.state.value.status).isEqualTo(MapLayerStatus.UNAVAILABLE)
        assertThat(controller.state.value.reason).isEqualTo(MapLayerReason.OUTSIDE_COVERAGE)
        controller.setEnabled(false)
        assertThat(controller.state.value).isEqualTo(MapLayerState())
    }
}
