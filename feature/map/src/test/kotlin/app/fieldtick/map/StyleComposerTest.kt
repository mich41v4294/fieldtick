package app.fieldtick.map

import app.fieldtick.geo.WebMercator
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.int
import org.junit.Test

class StyleComposerTest {
    private val base = MapProxy.BASE_URL

    private fun compose(hillshade: Boolean) = Json.parseToJsonElement(
        StyleComposer.composeOpenFreeMap(StyleFixtures.LIBERTY, "liberty", base, hillshade, "FT"),
    ).jsonObject

    @Test
    fun `every upstream URL is rewritten to the stable virtual host`() {
        val text = StyleComposer.composeOpenFreeMap(StyleFixtures.LIBERTY, "liberty", base, true, "FT")
        assertThat(text).doesNotContain("https://tiles.openfreemap.org")
        val s = compose(true)
        val omt = s["sources"]!!.jsonObject["openmaptiles"]!!.jsonObject
        assertThat(omt["url"]).isNull()
        assertThat(omt["tiles"]!!.jsonArray.single().jsonPrimitive.content).isEqualTo("$base/ofm/omt/{z}/{x}/{y}.pbf")
        assertThat(omt["maxzoom"]!!.jsonPrimitive.int).isEqualTo(14)
        assertThat(omt["attribution"]!!.jsonPrimitive.content).contains("OpenStreetMap")
        val ne = s["sources"]!!.jsonObject["ne2_shaded"]!!.jsonObject
        assertThat(ne["tiles"]!!.jsonArray.single().jsonPrimitive.content).isEqualTo("$base/ofm/natural_earth/ne2sr/{z}/{x}/{y}.png")
        assertThat(s["glyphs"]!!.jsonPrimitive.content).isEqualTo("$base/ofm/fonts/{fontstack}/{range}.pbf")
        assertThat(s["sprite"]!!.jsonPrimitive.content).isEqualTo("$base/ofm/sprite/liberty")
        assertThat(s["name"]!!.jsonPrimitive.content).isEqualTo("FT")
    }

    @Test
    fun `hillshade sits below water and roads`() {
        val s = compose(true)
        val ids = s["layers"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content }
        assertThat(ids.indexOf(StyleComposer.HILLSHADE_LAYER_ID)).isEqualTo(ids.indexOf("waterway_tunnel") - 1)
        assertThat(ids.indexOf(StyleComposer.HILLSHADE_LAYER_ID)).isGreaterThan(ids.indexOf("park"))
        val dem = s["sources"]!!.jsonObject[StyleComposer.DEM_SOURCE_ID]!!.jsonObject
        assertThat(dem["encoding"]!!.jsonPrimitive.content).isEqualTo("terrarium")
        assertThat(dem["tiles"]!!.jsonArray.single().jsonPrimitive.content).isEqualTo("$base/dem/{z}/{x}/{y}.png")
        val plain = compose(false)
        assertThat(plain["sources"]!!.jsonObject[StyleComposer.DEM_SOURCE_ID]).isNull()
        assertThat(plain["layers"]!!.jsonArray).hasSize(6)
    }

    @Test
    fun `hillshade insert index falls back to first symbol then end`() {
        fun layers(vararg l: Pair<String, String>) = l.map { (id, t) -> Json.parseToJsonElement("""{"id":"$id","type":"$t"}""") }
        assertThat(StyleComposer.hillshadeInsertIndex(layers("bg" to "background", "roads" to "line", "lbl" to "symbol"))).isEqualTo(2)
        assertThat(StyleComposer.hillshadeInsertIndex(layers("bg" to "background", "roads" to "line"))).isEqualTo(2)
    }

    @Test
    fun `sprite arrays are rewritten per id`() {
        val style = """{"version":8,"sources":{},"layers":[],"sprite":[{"id":"default","url":"https://tiles.openfreemap.org/sprites/x/ofm"},{"id":"extra","url":"https://tiles.openfreemap.org/sprites/x/extra"}]}"""
        val s = Json.parseToJsonElement(StyleComposer.composeOpenFreeMap(style, "bright", base, false, "FT")).jsonObject
        val urls = s["sprite"]!!.jsonArray.map { it.jsonObject["url"]!!.jsonPrimitive.content }
        assertThat(urls).containsExactly("$base/ofm/sprite/bright~default", "$base/ofm/sprite/bright~extra").inOrder()
        assertThat(StyleComposer.spriteBase(style, "extra")).isEqualTo("https://tiles.openfreemap.org/sprites/x/extra")
        assertThat(StyleComposer.spriteBase(style, null)).isEqualTo("https://tiles.openfreemap.org/sprites/x/ofm")
        assertThat(StyleComposer.spriteBase(StyleFixtures.LIBERTY)).isEqualTo("https://tiles.openfreemap.org/sprites/ofm_f384/ofm")
    }

    @Test
    fun `satellite style is coverage limited`() {
        val s = Json.parseToJsonElement(StyleComposer.composeSatellite(base)).jsonObject
        assertThat(s["version"]!!.jsonPrimitive.int).isEqualTo(8)
        val cz = s["sources"]!!.jsonObject[StyleComposer.CZ_SOURCE_ID] as JsonObject
        assertThat(cz["tiles"]!!.jsonArray.single().jsonPrimitive.content).isEqualTo("$base/cz/{z}/{x}/{y}")
        assertThat(cz["bounds"]!!.jsonArray.map { it.jsonPrimitive.content.toDouble() }).containsExactly(12.0, 48.5, 18.9, 51.1).inOrder()
        val ids = s["layers"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content }
        assertThat(ids).containsExactly("background", "ortho-sk", "ortho-cz").inOrder()
    }

    @Test
    fun `satellite style selects the Slovak orthophoto source with the provider's window`() {
        val s = Json.parseToJsonElement(StyleComposer.composeSatellite(base)).jsonObject
        val sk = s["sources"]!!.jsonObject[StyleComposer.SK_SOURCE_ID]!!.jsonObject
        assertThat(sk["tiles"]!!.jsonArray.single().jsonPrimitive.content).isEqualTo("$base/sk/{z}/{x}/{y}")
        // The bounds array is west, south, east, north; the window matches the GKÚ WMS usage.
        assertThat(sk["bounds"]!!.jsonArray.map { it.jsonPrimitive.content.toDouble() })
            .containsExactly(16.80, 47.70, 22.60, 49.65).inOrder()
        assertThat(sk["minzoom"]!!.jsonPrimitive.int).isEqualTo(7)
        assertThat(sk["maxzoom"]!!.jsonPrimitive.int).isEqualTo(19)
        assertThat(sk["attribution"]!!.jsonPrimitive.content).contains("GKÚ")
        // The offline planner sizes downloads from BaseMap.sources; it must describe the same source.
        val spec = BaseMap.SATELLITE.sources.single { it.id == StyleComposer.SK_SOURCE_ID }
        assertThat(spec.provider).isEqualTo(TileProvider.GKU_SK)
        assertThat(spec.type).isEqualTo(TileSourceType.RASTER)
        assertThat(spec.tileSize).isEqualTo(256)
        assertThat(spec.minZoom).isEqualTo(sk["minzoom"]!!.jsonPrimitive.int)
        assertThat(spec.maxZoom).isEqualTo(sk["maxzoom"]!!.jsonPrimitive.int)
        assertThat(spec.coverage).isEqualTo(StyleComposer.SK_COVERAGE)
        assertThat(spec.offlineAllowed).isTrue()
    }

    @Test
    fun `optional satellite layer style keeps the Slovak source on the layer route above the global fallback`() {
        val s = Json.parseToJsonElement(
            StyleComposer.composeOpenFreeMap(
                StyleFixtures.LIBERTY, "liberty", base,
                hillshade = false, name = "FT",
                layerSelection = MapLayerSelection(satellite = true),
            ),
        ).jsonObject
        val sk = s["sources"]!!.jsonObject[StyleComposer.SK_SOURCE_ID]!!.jsonObject
        assertThat(sk["tiles"]!!.jsonArray.single().jsonPrimitive.content)
            .isEqualTo("$base/layers/satellite/sk/{z}/{x}/{y}.png")
        // Painted bottom-to-top: global fallback, then SK, then CZ (national imagery wins).
        val ids = s["layers"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content }
        assertThat(ids.indexOf(MapLayerProvider.SATELLITE_GLOBAL.layerId))
            .isLessThan(ids.indexOf(MapLayerProvider.SATELLITE_SK.layerId))
        assertThat(ids.indexOf(MapLayerProvider.SATELLITE_SK.layerId))
            .isLessThan(ids.indexOf(MapLayerProvider.SATELLITE_CZ.layerId))
        // The layer route resolves to the same intended provider URL as the base Aerial style.
        val z = 14
        val x = WebMercator.lonToTileX(17.10, z).toInt()
        val y = WebMercator.latToTileY(48.14, z).toInt()
        val route = MapProxy.route("/layers/satellite/sk/$z/$x/$y.png") as MapProxy.Route.LayerTile
        assertThat(route.provider).isEqualTo(MapLayerProvider.SATELLITE_SK)
        assertThat(route.provider.upstreamUrl(z, x, y)).isEqualTo(MapProxy.skWmsUrl(z, x, y))
    }

    @Test
    fun `tile template validation`() {
        assertThat(StyleComposer.tileTemplateFromTileJson(StyleFixtures.TILEJSON))
            .isEqualTo("https://tiles.openfreemap.org/planet/20261220_080001_pt/{z}/{x}/{y}.pbf")
        assertThat(StyleComposer.tileTemplateFromTileJson("""{"tiles":["https://evil.example/{z}/{x}/{y}"]}""")).isNull()
        assertThat(StyleComposer.tileTemplateFromTileJson("""{"tiles":[]}""")).isNull()
        assertThat(StyleComposer.tileTemplateFromTileJson("""{}""")).isNull()
    }

    @Test
    fun `base map sources agree with composed styles`() {
        // OfflinePlanner sizes downloads from BaseMap.sources; they must match the style's tiled sources.
        val topo = compose(true)["sources"]!!.jsonObject.keys
        assertThat(BaseMap.TOPO.sources.map { it.id }).containsExactlyElementsIn(topo)
        val sat = Json.parseToJsonElement(StyleComposer.composeSatellite(base)).jsonObject["sources"]!!.jsonObject.keys
        assertThat(BaseMap.SATELLITE.sources.map { it.id }).containsExactlyElementsIn(sat)
        val dem = compose(true)["sources"]!!.jsonObject[StyleComposer.DEM_SOURCE_ID]!!.jsonObject
        val spec = BaseMap.TOPO.sources.single { it.id == StyleComposer.DEM_SOURCE_ID }
        assertThat(dem["tileSize"]!!.jsonPrimitive.int).isEqualTo(spec.tileSize)
        assertThat(dem["maxzoom"]!!.jsonPrimitive.int).isEqualTo(spec.maxZoom)
    }

    @Test
    fun `lidar adds the seamless terrain fallback below the national layers in every base style`() {
        val standard = Json.parseToJsonElement(
            StyleComposer.composeOpenFreeMap(
                StyleFixtures.LIBERTY, "liberty", base, hillshade = false, name = "FT",
                layerSelection = MapLayerSelection(lidar = true),
            ),
        ).jsonObject
        val aerial = Json.parseToJsonElement(StyleComposer.composeSatellite(base, lidar = true)).jsonObject
        for (style in listOf(standard, aerial)) {
            val dem = style["sources"]!!.jsonObject[StyleComposer.DEM_SOURCE_ID]!!.jsonObject
            assertThat(dem["type"]!!.jsonPrimitive.content).isEqualTo("raster-dem")
            assertThat(dem["encoding"]!!.jsonPrimitive.content).isEqualTo("terrarium")
            assertThat(dem["attribution"]!!.jsonPrimitive.content).contains("not LiDAR")
            val layers = style["layers"]!!.jsonArray.map { it.jsonObject }
            val ids = layers.map { it["id"]!!.jsonPrimitive.content }
            val hs = layers.single { it["id"]!!.jsonPrimitive.content == StyleComposer.HILLSHADE_LAYER_ID }
            assertThat(hs["minzoom"]!!.jsonPrimitive.int).isEqualTo(StyleComposer.FALLBACK_MIN_ZOOM)
            for (p in LidarSources.ALL) {
                assertThat(ids.indexOf(StyleComposer.HILLSHADE_LAYER_ID)).isLessThan(ids.indexOf(p.layerId))
            }
        }
        // Topo keeps exactly one hillshade layer, now with the lower fallback zoom.
        val topo = Json.parseToJsonElement(
            StyleComposer.composeOpenFreeMap(
                StyleFixtures.LIBERTY, "liberty", base, hillshade = true, name = "FT",
                layerSelection = MapLayerSelection(lidar = true),
            ),
        ).jsonObject
        val topoIds = topo["layers"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content }
        assertThat(topoIds.count { it == StyleComposer.HILLSHADE_LAYER_ID }).isEqualTo(1)
        // Without LiDAR the standard style has no terrain layer.
        assertThat(compose(false)["sources"]!!.jsonObject.containsKey(StyleComposer.DEM_SOURCE_ID)).isFalse()
    }

    @Test
    fun `lidar sources start at the gated minimum zoom`() {
        val s = Json.parseToJsonElement(
            StyleComposer.composeOpenFreeMap(
                StyleFixtures.LIBERTY, "liberty", base, hillshade = false, name = "FT",
                layerSelection = MapLayerSelection(lidar = true),
            ),
        ).jsonObject
        for (p in LidarSources.ALL) {
            assertThat(s["sources"]!!.jsonObject[p.sourceId]!!.jsonObject["minzoom"]!!.jsonPrimitive.int).isEqualTo(LIDAR_MIN_ZOOM)
        }
    }
}
