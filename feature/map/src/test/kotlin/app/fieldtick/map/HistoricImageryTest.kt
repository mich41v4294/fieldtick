package app.fieldtick.map

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class HistoricImageryTest {
    private val cz = listOf(GeoBounds(48.5, 12.0, 51.1, 18.9))
    private val sk = listOf(GeoBounds(47.7, 16.8, 49.65, 22.6))
    private val both = cz + sk
    private val xyz = HistoricTileSource.Xyz("https://tiles.example.org/{z}/{y}/{x}.jpg", minZoom = 6, maxZoom = 15)

    private fun epoch(id: String, from: Int, to: Int = from, kind: HistoricKind = HistoricKind.ORTHOPHOTO, coverage: List<GeoBounds> = cz, source: HistoricTileSource = xyz) = HistoricEpoch(
        id = id, label = LocalizedText("Label $id", "Popisek $id", "Popis $id"), yearFrom = from, yearTo = to, kind = kind, coverage = coverage,
        source = source, attribution = LocalizedText("Attribution"), attributionUrl = "https://example.org/terms",
        licence = HistoricLicence("CC BY 4.0", "https://example.org/licence"),
    )

    private val survey = epoch("survey", 1876, 1880, HistoricKind.MILITARY_SURVEY, both)
    private val ortho53 = epoch("ortho53", 1953)
    private val ortho88 = epoch("ortho88", 1988, coverage = both)
    private val skOnly = epoch("sk2010", 2010, coverage = sk)
    private val all = HistoricImagery.sorted(listOf(ortho88, skOnly, survey, ortho53))

    private val praha = GeoBounds(50.0, 14.3, 50.2, 14.6)
    private val bratislava = GeoBounds(48.1, 17.0, 48.2, 17.2)
    private val vienna = GeoBounds(48.1, 16.3, 48.3, 16.5)
    private val prague = praha

    @Test fun `epochs are sorted by year then kind and id`() {
        assertThat(all.map { it.id }).containsExactly("survey", "ortho53", "ortho88", "sk2010").inOrder()
        val sameYear = HistoricImagery.sorted(listOf(epoch("b", 1950), epoch("a", 1950)))
        assertThat(sameYear.map { it.id }).containsExactly("a", "b").inOrder()
    }

    @Test fun `a year range sorts by its middle and labels with an en dash`() {
        assertThat(survey.yearLabel).isEqualTo("1876\u20131880")
        assertThat(ortho53.yearLabel).isEqualTo("1953")
        assertThat(survey.year).isEqualTo(1878.0)
    }

    @Test fun `only epochs covering the view are available`() {
        assertThat(HistoricImagery.availableFor(prague, all).map { it.id }).containsExactly("survey", "ortho53", "ortho88").inOrder()
        assertThat(HistoricImagery.availableFor(bratislava, all).map { it.id }).containsExactly("survey", "ortho88", "sk2010").inOrder()
        assertThat(HistoricImagery.availableFor(GeoBounds(40.0, -4.0, 40.2, -3.8), all)).isEmpty()
    }

    @Test fun `a view that straddles the border offers the epochs of both sides`() {
        val border = GeoBounds(48.4, 16.7, 48.6, 17.0)
        assertThat(HistoricImagery.availableFor(border, all).map { it.id }).contains("sk2010")
        assertThat(HistoricImagery.availableFor(border, all).map { it.id }).contains("ortho53")
    }

    @Test fun `no viewport yet lists everything and an invalid one too`() {
        assertThat(HistoricImagery.availableFor(null, all)).isEqualTo(all)
        assertThat(HistoricImagery.availableFor(GeoBounds(10.0, 10.0, 5.0, 5.0), all)).isEqualTo(all)
    }

    @Test fun `the chosen epoch wins when it is available`() {
        val available = HistoricImagery.availableFor(prague, all)
        assertThat(HistoricImagery.effective(available, "ortho88", all)?.id).isEqualTo("ortho88")
    }

    @Test fun `an unavailable choice falls back to the nearest year and the choice itself is not lost`() {
        val available = HistoricImagery.availableFor(prague, all)
        // sk2010 is not in Prague: 1988 is the nearest year.
        assertThat(HistoricImagery.effective(available, "sk2010", all)?.id).isEqualTo("ortho88")
        // Back in the east the choice applies again.
        assertThat(HistoricImagery.effective(HistoricImagery.availableFor(bratislava, all), "sk2010", all)?.id).isEqualTo("sk2010")
    }

    @Test fun `no choice or an unknown choice shows the oldest available epoch and nothing available shows nothing`() {
        val available = HistoricImagery.availableFor(prague, all)
        assertThat(HistoricImagery.effective(available, "", all)?.id).isEqualTo("survey")
        assertThat(HistoricImagery.effective(available, "gone", all)?.id).isEqualTo("survey")
        assertThat(HistoricImagery.effective(emptyList(), "ortho53", all)).isNull()
    }

    @Test fun `an epoch must be well formed`() {
        assertThrows(IllegalArgumentException::class.java) { epoch("bad id", 1950) }
        assertThrows(IllegalArgumentException::class.java) { epoch("e", 1960, 1950) }
        assertThrows(IllegalArgumentException::class.java) { epoch("e", 1950, coverage = emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { epoch("e", 1950, coverage = listOf(GeoBounds(10.0, 10.0, 5.0, 5.0))) }
    }

    @Test fun `localized text falls back to English`() {
        val t = LocalizedText("Orthophoto", "Ortofoto", "Ortofotografia")
        assertThat(t.resolve("cs")).isEqualTo("Ortofoto")
        assertThat(t.resolve("sk")).isEqualTo("Ortofotografia")
        assertThat(t.resolve("de")).isEqualTo("Orthophoto")
        assertThat(LocalizedText("III. military survey").resolve("sk")).isEqualTo("III. military survey")
    }

    // ---- URL templates

    @Test fun `an xyz template fills z x y`() {
        assertThat(xyz.tileUrl(12, 2200, 1400)).isEqualTo("https://tiles.example.org/12/1400/2200.jpg")
    }

    @Test fun `a wms source builds an EPSG 3857 GetMap for the tile`() {
        val wms = HistoricTileSource.Wms("https://wms.example.org/service", layers = "ortho_1953", minZoom = 6, maxZoom = 16)
        val url = wms.tileUrl(1, 0, 0)
        assertThat(url).startsWith("https://wms.example.org/service?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap&LAYERS=ortho_1953&STYLES=&CRS=EPSG:3857")
        assertThat(url).contains("BBOX=-20037508.343,0.000,0.000,20037508.343")
        assertThat(url).contains("WIDTH=256&HEIGHT=256&FORMAT=image/jpeg")
    }

    @Test fun `a wms style is passed on`() {
        val wms = HistoricTileSource.Wms("https://wms.example.org/s", layers = "1998", minZoom = 0, maxZoom = 10, styles = "raster")
        assertThat(wms.tileUrl(0, 0, 0)).contains("&STYLES=raster&CRS=EPSG:3857")
    }

    @Test fun `wms 1 1 1 names the parameter SRS`() {
        val wms = HistoricTileSource.Wms("https://wms.example.org/service", layers = "l", minZoom = 0, maxZoom = 10, version = "1.1.1", format = "image/png")
        val url = wms.tileUrl(0, 0, 0)
        assertThat(url).contains("VERSION=1.1.1")
        assertThat(url).contains("&SRS=EPSG:3857")
        assertThat(url).contains("FORMAT=image/png")
    }

    @Test fun `the slovak orthophoto url is unchanged by the shared wms builder`() {
        assertThat(MapProxy.skWmsUrl(1, 1, 0)).isEqualTo(
            "https://zbgisws.skgeodesy.sk/zbgis_ortofoto_wms/service.svc/get?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap&LAYERS=1&STYLES=&CRS=EPSG:3857" +
                "&BBOX=0.000,0.000,20037508.343,20037508.343&WIDTH=256&HEIGHT=256&FORMAT=image/jpeg",
        )
    }

    @Test fun `the virtual tile template is stable and carries the extension`() {
        assertThat(ortho53.tileTemplate("https://maps.fieldtick.invalid")).isEqualTo("https://maps.fieldtick.invalid/historic/ortho53/{z}/{x}/{y}.jpg")
        val png = epoch("p", 1950, source = xyz.copy(extension = "png"))
        assertThat(png.tileTemplate("https://h")).endsWith("/{z}/{x}/{y}.png")
    }

    // ---- The proxy route

    private fun route(path: String) = MapProxy.route(path, all)

    @Test fun `the proxy routes a catalogue tile to its upstream url`() {
        // z=9 tile over Prague
        val z = 9
        val x = app.fieldtick.geo.WebMercator.tileX(14.4, z)
        val y = app.fieldtick.geo.WebMercator.tileY(50.08, z)
        val r = route("/historic/ortho53/$z/$x/$y.jpg")
        assertThat(r).isEqualTo(MapProxy.Route.Upstream("https://tiles.example.org/$z/$y/$x.jpg"))
    }

    @Test fun `the proxy refuses unknown epochs, wrong extensions, other zooms and tiles outside the coverage`() {
        val z = 9
        val x = app.fieldtick.geo.WebMercator.tileX(14.4, z)
        val y = app.fieldtick.geo.WebMercator.tileY(50.08, z)
        assertThat(route("/historic/nope/$z/$x/$y.jpg")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(route("/historic/ortho53/$z/$x/$y.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(route("/historic/ortho53/3/4/2.jpg")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(route("/historic/ortho53/16/${1 shl 15}/${1 shl 15}.jpg")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        // Madrid at z=9 is outside the Czech box
        val mx = app.fieldtick.geo.WebMercator.tileX(-3.7, z)
        val my = app.fieldtick.geo.WebMercator.tileY(40.4, z)
        assertThat(route("/historic/ortho53/$z/$mx/$my.jpg")).isInstanceOf(MapProxy.Route.NotFound::class.java)
    }

    // ---- The CENIA epochs (EPSG:5514, warped on the device)

    private fun shipped(id: String) = HistoricImagery.byId(id)!!

    @Test fun `the military surveys and the historical orthophoto are enabled and reprojected`() {
        for (id in listOf("cenia-ii-vojenske-mapovani", "cenia-iii-vojenske-mapovani", "cenia-ortofotomapa-historicka")) {
            val e = shipped(id)
            assertThat(e.enabled).isTrue()
            val src = e.source as HistoricTileSource.ReprojectedWmts
            assertThat(src.needsReprojection).isTrue()
            assertThat(src.tileMatrixSet).isEqualTo("jtsk:epsg:5514")
            assertThat(src.sourceCrs).isEqualTo("EPSG:5514")
            assertThat(src.matrix.tilePx).isEqualTo(512)
            assertThat(src.matrix.levelCount).isEqualTo(13)
            assertThat(src.minZoom).isAtLeast(11)
            assertThat(e.coverage).containsExactly(StyleComposer.CZ_COVERAGE)
            assertThrows(UnsupportedOperationException::class.java) { src.tileUrl(12, 1, 1) }
        }
    }

    @Test fun `the upstream urls use the layer and level row col order of the services`() {
        fun url(id: String) = (shipped(id).source as HistoricTileSource.ReprojectedWmts).upstreamUrl(5, 7, 9)
        assertThat(url("cenia-iii-vojenske-mapovani")).isEqualTo(
            "https://gis.cenia.cz/mapcache/III_vojenske_mapovani/wmts/1.0.0/III_vojenske_mapovani/default/jtsk:epsg:5514/5/7/9.jpgpng",
        )
        assertThat(url("cenia-ii-vojenske-mapovani")).isEqualTo(
            "https://gis.cenia.cz/mapcache/II_vojenske_mapovani/wmts/1.0.0/II_vojenske_mapovani/default/jtsk:epsg:5514/5/7/9.jpgpng",
        )
        assertThat(url("cenia-ortofotomapa-historicka")).isEqualTo(
            "https://gis.cenia.cz/mapcache/ortofotomapa_historicka/wmts/1.0.0/orto/default/jtsk:epsg:5514/5/7/9.jpgpng",
        )
    }

    @Test fun `years, kinds and labels of the CENIA epochs`() {
        val ii = shipped("cenia-ii-vojenske-mapovani")
        val iii = shipped("cenia-iii-vojenske-mapovani")
        val ortho = shipped("cenia-ortofotomapa-historicka")
        assertThat(ii.yearLabel).isEqualTo("1836\u20131852")
        assertThat(iii.yearLabel).isEqualTo("1876\u20131880")
        assertThat(ii.kind).isEqualTo(HistoricKind.MILITARY_SURVEY)
        assertThat(iii.kind).isEqualTo(HistoricKind.MILITARY_SURVEY)
        assertThat(ortho.kind).isEqualTo(HistoricKind.ORTHOPHOTO)
        assertThat(ii.label.resolve("en")).isEqualTo("Military survey")
        assertThat(ii.label.resolve("cs")).isEqualTo("Vojensk\u00E9 mapov\u00E1n\u00ED")
        assertThat(ii.label.resolve("sk")).isEqualTo("Vojensk\u00E9 mapovanie")
        assertThat(ortho.yearLabelIn("en")).isEqualTo("1950s")
        assertThat(ortho.yearLabelIn("cs")).isEqualTo("50. l\u00E9ta")
        assertThat(ortho.yearLabelIn("sk")).isEqualTo("50. roky")
        assertThat(ortho.label.resolve("en")).isEqualTo("Orthophoto")
        // Oldest first: the surveys, then the 1950s, then the 1998+ archive.
        val order = HistoricImagery.EPOCHS.map { it.id }
        assertThat(order.take(4)).containsExactly(
            "cenia-ii-vojenske-mapovani", "cenia-iii-vojenske-mapovani", "cenia-ortofotomapa-historicka", "cuzk-1998",
        ).inOrder()
    }

    @Test fun `the attribution strings are exact`() {
        assertThat(shipped("cenia-iii-vojenske-mapovani").attribution.en)
            .isEqualTo("III. vojensk\u00E9 mapov\u00E1n\u00ED \u00A9 CENIA (podklad \u00A9 VGHM\u00DA\u0159)")
        assertThat(shipped("cenia-ii-vojenske-mapovani").attribution.en)
            .isEqualTo("II. vojensk\u00E9 mapov\u00E1n\u00ED \u00A9 CENIA (podklad \u00A9 VGHM\u00DA\u0159)")
        val ortho = shipped("cenia-ortofotomapa-historicka")
        val credit = "Historick\u00E1 ortofotomapa \u00A9CENIA 2010 a \u00A9GEODIS BRNO, spol. s r.o. 2010; " +
            "Podkladov\u00E9 leteck\u00E9 sn\u00EDmky poskytl VGHM\u00DA\u0159 Dobru\u0161ka, \u00A9MO \u010CR 2009."
        assertThat(ortho.attribution.en).isEqualTo(credit)
        assertThat(ortho.attribution.cs).isEqualTo(credit)
        assertThat(ortho.attribution.sk).isEqualTo(credit)
        assertThat(ortho.licence.summary).isEqualTo("CC BY 4.0")
    }

    @Test fun `epochs are offered only from their minZoom`() {
        val all = HistoricImagery.EPOCHS
        val survey = shipped("cenia-iii-vojenske-mapovani")
        assertThat(HistoricImagery.atZoom(all, 9.0).map { it.id }).doesNotContain(survey.id)
        assertThat(HistoricImagery.atZoom(all, 9.0).map { it.id }).contains("cuzk-2023")
        assertThat(HistoricImagery.atZoom(all, 11.4).map { it.id }).doesNotContain(survey.id)
        assertThat(HistoricImagery.atZoom(all, 11.6).map { it.id }).contains(survey.id)
        assertThat(HistoricImagery.atZoom(all, 14.0)).isEqualTo(all)
        assertThat(HistoricImagery.atZoom(all, null)).isEqualTo(all)
    }

    @Test fun `only epochs in the catalogue are enabled and the rest of them are EPSG 3857`() {
        assertThat(HistoricSources.ALL.all { it.enabled }).isTrue()
        assertThat(HistoricImagery.EPOCHS.filter { it.source.needsReprojection }.map { it.id }).containsExactly(
            "cenia-ii-vojenske-mapovani", "cenia-iii-vojenske-mapovani", "cenia-ortofotomapa-historicka",
        )
        assertThat(HistoricImagery.EPOCHS.map { it.id }).contains("cuzk-current")
        assertThat(HistoricImagery.EPOCHS.count { it.id.startsWith("cuzk-19") || it.id.startsWith("cuzk-20") }).isEqualTo(26)
    }

    // ---- The shipped catalogue

    @Test fun `the shipped catalogue is well formed`() {
        val epochs = HistoricImagery.EPOCHS
        assertThat(epochs.map { it.id }).containsNoDuplicates()
        assertThat(epochs).isEqualTo(HistoricImagery.sorted(epochs))
        for (e in epochs) {
            assertThat(e.coverage.all { it.isValid }).isTrue()
            assertThat(e.source.maxZoom).isAtLeast(e.source.minZoom)
            if (!e.source.needsReprojection) assertThat(e.source.tileUrl(e.source.minZoom, 0, 0)).startsWith("https://")
            assertThat(e.attributionUrl).startsWith("https://")
            assertThat(e.licence.url).startsWith("https://")
            assertThat(e.licence.summary).isNotEmpty()
            assertThat(e.label.en).isNotEmpty()
            assertThat(e.label.cs).isNotEmpty()
            assertThat(e.label.sk).isNotEmpty()
            assertThat(e.attribution.en).isNotEmpty()
            assertThat(e.attribution.cs).isNotEmpty()
            assertThat(e.attribution.sk).isNotEmpty()
            // Every route of the catalogue resolves for the tile at the middle of its first coverage box.
            val z = e.source.minZoom
            val c = e.coverage.first().center
            val x = app.fieldtick.geo.WebMercator.tileX(c.lon, z)
            val y = app.fieldtick.geo.WebMercator.tileY(c.lat, z)
            val expected = when {
                e.source.needsReprojection -> MapProxy.Route.ReprojectedTile::class.java
                HistoricCoverage.isProbed(e) -> MapProxy.Route.CollarTile::class.java
                else -> MapProxy.Route.Upstream::class.java
            }
            val path = e.virtualPath
            assertThat(MapProxy.route("/$path/$z/$x/$y.${e.source.extension}")).isInstanceOf(expected)
        }
    }
}
