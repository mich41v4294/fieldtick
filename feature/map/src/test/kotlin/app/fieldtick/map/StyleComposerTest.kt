package app.fieldtick.map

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
}
