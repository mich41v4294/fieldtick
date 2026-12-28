package app.fieldtick.map.geology

import app.fieldtick.map.MapProxy
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.net.UnknownHostException
import java.util.Locale

class GeologyTest {
    @get:Rule val tmp = TemporaryFolder()

    // Synthetic response shaped like Macrostrat's documented mobile/map_query answer (made-up unit).
    private val macrostrat = """
        {"success":{"v":2,"license":"CC-BY 4.0","data":{"elevation":282,"burwell":[{
          "map_id":1,"source_id":6,"name":"Example Granite (Pg)","strat_name":"","lith":"","descrip":"Coarse porphyritic granite.",
          "liths":[10,31],"t_int_id":112,"t_int_age":443.1,"t_int_name":"Ordovician","b_int_id":112,"b_int_age":486.85,
          "b_int_name":"Cambrian","color":"#1A9D6F","scale":"large",
          "ref":{"url":"https://example.org/report/1","name":"Test County","authors":"Doe, J.","ref_year":"2013","ref_title":"Bedrock geology of Test County"}}],
         "macrostrat":{"lith":[{"name":"shale","prop":0.1667,"lith_id":8},{"name":"granite","prop":0.8333,"lith_id":31}]},
         "lines":{}}}}
    """.trimIndent()

    @Test fun `macrostrat answer becomes a unit with lithology sorted by proportion`() {
        val unit = (MacrostratParser.parse(macrostrat) as GeologyAnswer.Found).unit
        assertThat(unit.name).isEqualTo("Example Granite (Pg)")
        assertThat(unit.lithology).containsExactly("granite", "shale").inOrder()
        assertThat(unit.topAgeMa).isEqualTo(443.1)
        assertThat(unit.baseAgeMa).isEqualTo(486.85)
        assertThat(unit.sourceUrl).isEqualTo("https://example.org/report/1")
        assertThat(unit.sourceCredit).isEqualTo("Doe, J., 2013, Bedrock geology of Test County")
        assertThat(GeologyAge.describe(unit, Locale.US)).isEqualTo("Cambrian \u2013 Ordovician \u00B7 443\u2013487\u00A0Ma")
        assertThat(GeologyRadiationHint.applies(unit)).isTrue()
    }

    @Test fun `empty burwell means no unit and an error wrapper is a format failure`() {
        assertThat(MacrostratParser.parse("""{"success":{"data":{"burwell":[],"macrostrat":{},"lines":{}}}}""")).isEqualTo(GeologyAnswer.NoUnit)
        assertThrows(GeologyFormatException::class.java) { MacrostratParser.parse("""{"error":{"message":"bad"}}""") }
        assertThrows(GeologyFormatException::class.java) { MacrostratParser.parse("<html>captive portal</html>") }
    }

    @Test fun `a polygon text lithology is used when the linked unit has none and non http links are dropped`() {
        val body = """{"success":{"data":{"burwell":[{"name":"X","lith":"sandstone; shale","ref":{"url":"javascript:alert(1)"}}]}}}"""
        val unit = (MacrostratParser.parse(body) as GeologyAnswer.Found).unit
        assertThat(unit.lithology).containsExactly("sandstone", "shale").inOrder()
        assertThat(unit.sourceUrl).isNull()
    }

    @Test fun `arcgis identify with czech style attribute names`() {
        val body = """{"results":[{"layerId":0,"layerName":"Geologie","attributes":{"NAZEV":"Pegmatit","LITOLOGIE":"pegmatit, granit","STRATIGRAFIE":"Variscan","POPIS":"Zilné těleso."}}]}"""
        val a = ArcGisIdentifyParser.parse(body, "cgs-cz", "ČGS", "https://example.org/record")
        val unit = (a as GeologyAnswer.Found).unit
        assertThat(unit.name).isEqualTo("Pegmatit")
        assertThat(unit.lithology).containsExactly("pegmatit", "granit")
        assertThat(unit.baseInterval).isEqualTo("Variscan")
        assertThat(ArcGisIdentifyParser.parse("""{"results":[]}""", "x", "c", null)).isEqualTo(GeologyAnswer.NoUnit)
        assertThrows(GeologyFormatException::class.java) { ArcGisIdentifyParser.parse("""{"error":{"code":400,"message":"bad"}}""", "x", "c", null) }
    }

    @Test fun `age formatting`() {
        assertThat(GeologyAge.range(443.1, 486.85, Locale.US)).isEqualTo("443\u2013487\u00A0Ma")
        assertThat(GeologyAge.range(2.58, 5.33, Locale.US)).isEqualTo("2.6\u20135.3\u00A0Ma")
        assertThat(GeologyAge.range(0.0117, 0.78, Locale.US)).isEqualTo("0.01\u20130.78\u00A0Ma")
        assertThat(GeologyAge.range(66.0, 66.0, Locale.US)).isEqualTo("66\u00A0Ma")
        assertThat(GeologyAge.range(null, 300.0, Locale.GERMANY)).isEqualTo("300\u00A0Ma")
        assertThat(GeologyAge.range(null, null)).isNull()
        assertThat(GeologyAge.range(1.5, 3.0, Locale.GERMANY)).isEqualTo("1,5\u20133,0\u00A0Ma")
        assertThat(GeologyAge.intervals("Ordovician", "Ordovician")).isEqualTo("Ordovician")
        assertThat(GeologyAge.intervals(null, "Jurassic")).isEqualTo("Jurassic")
    }

    @Test fun `radiation hint matches the rock families in three languages and nothing else`() {
        fun hint(name: String, lith: String = "", desc: String? = null) = GeologyRadiationHint.applies(GeologyUnit(name, listOfNotNull(lith.takeIf { it.isNotEmpty() }), description = desc))
        assertThat(hint("Biotite granite")).isTrue()
        assertThat(hint("Pegmatite dyke")).isTrue()
        assertThat(hint("Marl", desc = "Black shale with organic matter")).isTrue()
        assertThat(hint("Alum shale formation")).isTrue()
        assertThat(hint("Phosphorite beds")).isTrue()
        assertThat(hint("Unit", lith = "monazite sand")).isTrue()
        assertThat(hint("Žula")).isTrue()
        assertThat(hint("Černé břidlice")).isTrue()
        assertThat(hint("Čierne bridlice")).isTrue()
        assertThat(hint("Fosfátové vrstvy")).isTrue()
        assertThat(hint("Uranové ložisko")).isTrue()
        assertThat(hint("Limestone", lith = "limestone")).isFalse()
        assertThat(hint("Alluvial sand and gravel")).isFalse()
        assertThat(hint("Basalt flow")).isFalse()
    }

    @Test fun `url`() {
        assertThat(MacrostratApi.mapQueryUrl(48.1234567, -16.5, 25)).isEqualTo("https://macrostrat.org/api/v2/mobile/map_query?lat=48.12346&lng=-16.50000&z=16")
    }

    // ---- cache and identifier

    private class Fake(var body: String? = null, var error: IOException? = null) : GeologyFetcher {
        var calls = 0
        override suspend fun get(url: String): String { calls++; error?.let { throw it }; return body!! }
    }

    private fun identifier(f: GeologyFetcher, clock: () -> Long = { 1_000L }) =
        GeologyIdentifier(f, GeologyAnswerCache(tmp.root, maxEntries = 3, clock = clock))

    @Test fun `an answer is fetched once per place and then served from the cache`() = runBlocking {
        val f = Fake(macrostrat)
        val id = identifier(f)
        val first = id.identify(48.1, 17.1, 10) as GeologyResult.Found
        assertThat(first.fromCache).isFalse()
        val second = id.identify(48.100001, 17.100001, 10) as GeologyResult.Found // same ~10 m cell
        assertThat(second.fromCache).isTrue()
        assertThat(second.unit.name).isEqualTo(first.unit.name)
        assertThat(f.calls).isEqualTo(1)
    }

    @Test fun `offline with nothing cached says offline and a cached place still answers`() = runBlocking {
        val f = Fake(error = UnknownHostException("no network"))
        val id = identifier(f)
        assertThat(id.identify(1.0, 1.0, 10)).isEqualTo(GeologyResult.Offline)
        f.error = null; f.body = macrostrat
        id.identify(1.0, 1.0, 10)
        f.error = UnknownHostException("no network")
        val again = id.identify(1.0, 1.0, 10)
        assertThat((again as GeologyResult.Found).fromCache).isTrue()
    }

    @Test fun `a stale answer beats an error and errors are reported`() = runBlocking {
        var now = 1_000L
        val f = Fake(macrostrat)
        val id = identifier(f) { now }
        id.identify(2.0, 2.0, 10)
        now += GeologyAnswerCache.FRESH_MS + 1
        f.error = GeologyHttpException(503)
        assertThat((id.identify(2.0, 2.0, 10) as GeologyResult.Found).fromCache).isTrue()
        assertThat(id.identify(3.0, 3.0, 10)).isEqualTo(GeologyResult.Failed(503))
        f.error = null; f.body = "<html>"
        assertThat(id.identify(4.0, 4.0, 10)).isEqualTo(GeologyResult.Failed(null))
    }

    @Test fun `no unit answers are cached too and the cache keeps its size`() = runBlocking {
        val f = Fake("""{"success":{"data":{"burwell":[]}}}""")
        var now = 1L
        val id = identifier(f) { now++ }
        repeat(5) { id.identify(10.0 + it, 10.0, 10) }
        assertThat(tmp.root.listFiles()!!.size).isAtMost(3)
        val n = f.calls
        assertThat(id.identify(14.0, 10.0, 10)).isEqualTo(GeologyResult.NoUnit(fromCache = true))
        assertThat(f.calls).isEqualTo(n)
    }

    @Test fun `a different zoom bucket is a different cache entry`() {
        assertThat(GeologyAnswerCache.key(1.0, 2.0, 4)).isNotEqualTo(GeologyAnswerCache.key(1.0, 2.0, 12))
        assertThat(GeologyAnswerCache.key(1.0, 2.0, 12)).isEqualTo(GeologyAnswerCache.key(1.0, 2.0, 15))
    }

    @Test fun `the proxy serves the geology tiles from the macrostrat carto host only within the zoom range`() {
        assertThat(MapProxy.route("/geology/macrostrat/5/10/12.png")).isEqualTo(MapProxy.Route.Upstream("https://tiles.macrostrat.org/carto/5/10/12.png"))
        assertThat(MapProxy.route("/geology/macrostrat/15/1/1.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(MapProxy.route("/geology/other/5/10/12.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(MapProxy.route("/geology/macrostrat/5/10/12.jpg")).isInstanceOf(MapProxy.Route.NotFound::class.java)
    }

    @Test fun `unverified national sources are never shipped`() {
        assertThat(GeologySource.entries.filter { it.shipped }).containsExactly(GeologySource.MACROSTRAT)
    }
}
