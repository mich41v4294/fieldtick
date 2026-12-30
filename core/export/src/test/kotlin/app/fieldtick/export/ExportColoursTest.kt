package app.fieldtick.export

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Colour encoding of the KML, GPX and GeoJSON exports, all derived from [DoseBands] through [TrackColors]. */
class ExportColoursTest {

    private val bands = DoseBands.DEFAULT

    // Band colours: 2E7D32 green, F9A825 yellow, EF6C00 orange, C62828 red, 6A1B9A purple.
    private val rgbs = listOf(0x2E7D32, 0xF9A825, 0xEF6C00, 0xC62828, 0x6A1B9A)

    /** One two-point segment per band (doses 0.1, 0.5, 2, 20, 200 µSv/h), 10 minutes apart so each is its own segment. */
    private fun everyBand(): ExportTrack {
        val doses = listOf(0.1, 0.5, 2.0, 20.0, 200.0)
        val pts = doses.flatMapIndexed { i, d ->
            listOf(Geo.point(i * 2, d, gapMs = i * 3_600_000L), Geo.point(i * 2 + 1, d, gapMs = i * 3_600_000L))
        }
        return ExportTrack("bands", null, null, pts)
    }

    @Test
    fun sharedEncodings() {
        assertThat(TrackColors.kml(0x112233)).isEqualTo("ff332211") // aabbggrr, NOT rrggbb
        assertThat(TrackColors.kml(0x112233, alpha = 0x80)).isEqualTo("80332211")
        assertThat(TrackColors.hex(0x0A0B0C)).isEqualTo("#0A0B0C")
        assertThat(TrackColors.hexNoHash(0x0A0B0C)).isEqualTo("0A0B0C")
        assertThat(TrackColors.garmin(0xFF0000)).isEqualTo("Red")
        assertThat(TrackColors.garmin(0x010101)).isEqualTo("Black")
        assertThat(bands.bands.map { it.rgb }).containsExactlyElementsIn(rgbs).inOrder()
        assertThat(bands.bands.map { it.garminColor }).containsExactly("DarkGreen", "Yellow", "Red", "Red", "DarkMagenta").inOrder()
    }

    @Test
    fun kml_eachBandStyleIsAabbggrr_andEachPlacemarkReferencesItsStyle() {
        val xml = KmlWriter.toString(everyBand(), Geo.finds)
        val doc = TestSupport.parseXml(xml).documentElement
        assertThat(doc.namespaceURI).isEqualTo("http://www.opengis.net/kml/2.2")
        val d = doc.el("Document")
        val styles = d.els("Style").associateBy { it.getAttribute("id") }
        val expected = listOf("ff327d2e", "ff25a8f9", "ff006cef", "ff2828c6", "ff9a1b6a")
        expected.forEachIndexed { i, c ->
            val ls = styles.getValue("band-$i").el("LineStyle")
            assertThat(ls.el("color").textContent).isEqualTo(c)
            assertThat(ls.el("colorMode").textContent).isEqualTo("normal")
            assertThat(ls.el("width").textContent).isEqualTo("4")
        }
        assertThat(styles.getValue("find").el("IconStyle").el("color").textContent).isEqualTo("ff0000ff")
        val placemarks = d.els("Folder")[0].els("Placemark")
        assertThat(placemarks.map { it.el("styleUrl").textContent }).containsExactly("#band-0", "#band-1", "#band-2", "#band-3", "#band-4").inOrder()
        // Every referenced style is a shared Style in the Document, defined before use.
        assertThat(styles.keys).containsAtLeastElementsIn(placemarks.map { it.el("styleUrl").textContent.removePrefix("#") })
        assertThat(d.childElements().map { it.localNameOrName() }.indexOf("Style")).isLessThan(d.childElements().map { it.localNameOrName() }.indexOf("Folder"))
    }

    @Test
    fun gpx_eachBandRunIsATrkWithGarminAndStyleColours() {
        val xml = GpxWriter.toString(everyBand(), bands = bands)
        val root = TestSupport.parseXml(xml).documentElement
        assertThat(root.getAttribute("xmlns:gpxx")).isEqualTo("http://www.garmin.com/xmlschemas/GpxExtensions/v3")
        assertThat(root.getAttribute("xmlns:gpx_style")).isEqualTo("http://www.topografix.com/GPX/gpx_style/0/2")
        val trks = root.els("trk")
        assertThat(trks).hasSize(5)
        val garmin = trks.map { it.el("extensions").el("TrackExtension").el("DisplayColor").textContent }
        assertThat(garmin).containsExactly("DarkGreen", "Yellow", "Red", "Red", "DarkMagenta").inOrder()
        val style = trks.map { it.el("extensions").el("line").el("color").textContent }
        assertThat(style).containsExactly("2E7D32", "F9A825", "EF6C00", "C62828", "6A1B9A").inOrder()
        val line = trks[0].el("extensions").el("line")
        assertThat(line.namespaceURI).isEqualTo(GpxWriter.GPX_STYLE_NAMESPACE)
        assertThat(trks[0].el("extensions").el("TrackExtension").namespaceURI).isEqualTo(GpxWriter.GPXX_NAMESPACE)
        // GPX 1.1 trkType order: name, desc, src, type, extensions, trkseg.
        assertThat(trks[0].childElements().map { it.localNameOrName() }).containsExactly("name", "type", "extensions", "trkseg").inOrder()
        assertThat(trks.map { it.els("trkseg").single().els("trkpt").size }).containsExactly(2, 2, 2, 2, 2)
    }

    @Test
    fun gpx_defaultIsOnePlainTrk_andBandsAreOptIn() {
        val def = TestSupport.parseXml(GpxWriter.toString(everyBand())).documentElement
        assertThat(def.els("trk")).hasSize(1)
        assertThat(def.els("trk")[0].els("extensions")).isEmpty()
        assertThat(def.els("trk")[0].els("trkseg")).hasSize(5)
        val xml = GpxWriter.toString(Geo.track(), bands = bands)
        val trks = TestSupport.parseXml(xml).documentElement.els("trk")
        // 0.1 0.5 0.5 2.0 0.1 | gap | 0.12 0.13 -> runs of 3, 2, 2 points, then the second segment.
        assertThat(trks.map { it.el("trkseg").els("trkpt").size }).containsExactly(3, 2, 2, 2).inOrder()
        val plain = TestSupport.parseXml(GpxWriter.toString(Geo.track())).documentElement.els("trk")
        assertThat(plain).hasSize(1)
        assertThat(plain[0].els("extensions")).isEmpty()
        assertThat(plain[0].els("trkseg")).hasSize(2)
    }

    @Test
    fun geoJson_strokePerBandRun_andMarkerColours() {
        val s = GeoJsonWriter.toString(everyBand(), Geo.finds, samplePoints = true)
        @Suppress("UNCHECKED_CAST")
        val features = (JsonReader.parse(s) as Map<*, *>)["features"] as List<Map<String, Any?>>
        fun props(f: Map<String, Any?>) = f["properties"] as Map<String, Any?>
        val runs = features.filter { props(it)["kind"] == "track-band" }
        assertThat(runs.map { props(it)["stroke"] }).containsExactly("#2E7D32", "#F9A825", "#EF6C00", "#C62828", "#6A1B9A").inOrder()
        runs.forEach {
            assertThat(props(it)["stroke-width"]).isEqualTo(4.0)
            assertThat(props(it)["stroke-opacity"]).isEqualTo(1.0)
            assertThat((it["geometry"] as Map<*, *>)["type"]).isEqualTo("LineString")
        }
        // The data feature stays for tools that read coordinateProperties, but is not drawn twice.
        val data = features.single { props(it)["kind"] == "track" }
        assertThat(props(data)["stroke-opacity"]).isEqualTo(0.0)
        assertThat(features.filter { props(it)["kind"] == "find" }.map { props(it)["marker-color"] }).containsExactly("#FF0000", "#FF0000")
        assertThat(features.filter { props(it)["kind"] == "sample" }.map { props(it)["marker-color"] }.distinct())
            .containsExactly("#2E7D32", "#F9A825", "#EF6C00", "#C62828", "#6A1B9A").inOrder()
        // Without bands there is no styling at all.
        val plain = GeoJsonWriter.toString(everyBand(), Geo.finds, bands = null)
        assertThat(plain).doesNotContain("stroke")
        assertThat(plain).doesNotContain("marker-color")
    }
}
