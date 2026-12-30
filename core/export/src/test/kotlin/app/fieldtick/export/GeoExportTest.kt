package app.fieldtick.export

import com.google.common.truth.Truth.assertThat
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

internal object Geo {
    val t0: Long = Instant.parse("2025-12-23T08:56:55.347Z").toEpochMilli()

    fun point(i: Int, dose: Double, gapMs: Long = 0, alt: Double? = 700.0 + i) = ExportTrackPoint(
        wallMs = t0 + i * 2_000L + gapMs,
        lat = 50.37 + i * 1e-5,
        lon = 12.91 + i * 2e-5,
        accuracyM = 3.5,
        altitudeM = alt,
        doseRateMicroSvH = dose,
        cps = dose * 77,
        comment = if (i == 1) "a<b>&c" else null,
    )

    /** 0.1 → 0.5 → 0.5 → 2.0 → 0.1, then a 10-minute gap, then two more. */
    fun track(): ExportTrack {
        val doses = listOf(0.1, 0.5, 0.5, 2.0, 0.1)
        val a = doses.mapIndexed { i, d -> point(i, d) }
        val b = listOf(point(5, 0.12, gapMs = 600_000), point(6, 0.13, gapMs = 600_000))
        return ExportTrack("Rovnost <dump> & \"heap\"", "RC-110-000123", "RadiaCode-110", a + b, comment = "test 'track'")
    }

    val finds = listOf(
        ExportFind(
            name = "Uraninite <crust> & 'Ř'", wallMs = t0 + 5_000, lat = 50.3701234, lon = 12.9105678,
            doseRateMicroSvH = 2.345, cps = 180.6, ratio = 12.3, note = "under the \"big\" rock ]]>",
            photoFileName = "find_1.jpg", accuracyM = 4.0, altitudeM = 712.3, device = "RC-110-000123",
        ),
        ExportFind(name = "", wallMs = t0 + 9_000, lat = 50.371, lon = 12.911, doseRateMicroSvH = 0.45),
    )
}

class CsvWriterTest {

    @Test
    fun headerRowsQuotingAndCrlf() {
        val samples = listOf(
            ExportSample(Geo.t0, 0.1234567, 9.876, 12.0, 8.5, 50.1, 14.2, 3.0, 300.25, 1.8, "plain"),
            ExportSample(Geo.t0 + 500, 0.2, 15.0, comment = "has, comma and \"quotes\"\nand newline"),
            ExportSample(Geo.t0 + 1000, Double.NaN, 15.0, comment = "=HYPERLINK(\"x\")"),
        )
        val csv = CsvWriter.toString(samples)
        val lines = csv.split("\r\n")
        assertThat(lines[0]).isEqualTo(CsvWriter.COLUMNS.joinToString(","))
        assertThat(lines[1]).isEqualTo("2025-12-23T08:56:55.347Z,1766480215347,50.1,14.2,3,300.3,0.1235,12,9.88,8.5,1.8,plain")
        assertThat(lines[2]).isEqualTo("2025-12-23T08:56:55.847Z,1766480215847,,,,,0.2,,15,,,\"has, comma and \"\"quotes\"\"\nand newline\"")
        assertThat(lines[3]).isEqualTo("2025-12-23T08:56:56.347Z,1766480216347,,,,,,,15,,,\"'=HYPERLINK(\"\"x\"\")\"")
        assertThat(lines.last()).isEmpty() // trailing CRLF
    }

    @Test
    fun czechLocale_andSemicolonDelimiter() = TestSupport.withCzechDefaults {
        val csv = CsvWriter.toString(listOf(ExportSample(Geo.t0, 1.5, 2.25, comment = "a;b")), delimiter = ';')
        val row = csv.split("\r\n")[1]
        assertThat(row).isEqualTo("2025-12-23T08:56:55.347Z;1766480215347;;;;;1.5;;2.25;;;\"a;b\"")
    }

    @Test
    fun quote() {
        assertThat(CsvWriter.quote("x")).isEqualTo("x")
        assertThat(CsvWriter.quote("a\"b")).isEqualTo("\"a\"\"b\"")
        assertThat(CsvWriter.quote("a\rb")).isEqualTo("\"a\rb\"")
    }
}

class GpxWriterTest {

    @Test
    fun elevationIsWrittenOnlyWhenKnown() {
        val pts = listOf(Geo.point(0, 0.1, alt = 0.0), Geo.point(1, 0.2, alt = null), Geo.point(2, 0.3, alt = 712.5), Geo.point(3, 0.4, alt = Double.NaN))
        val track = ExportTrack("t", "d", "m", pts)
        val xml = GpxWriter.toString(track, listOf(ExportFind(name = "f", wallMs = Geo.t0, lat = 50.0, lon = 12.0, doseRateMicroSvH = 0.1, altitudeM = 0.0)))
        // Only the one real altitude produces an <ele>; 0.0 ("unknown" from the platform), null and NaN do not.
        assertThat(Regex("<ele>").findAll(xml).count()).isEqualTo(1)
        assertThat(xml).contains("<ele>712.5</ele>")
        assertThat(xml).doesNotContain("<ele>0</ele>")
    }


    @Test
    fun structure_waypointsBeforeTrack_extensionsLast_segmentsSplit() {
        TestSupport.writeSample("track.gpx", GpxWriter.toString(Geo.track(), Geo.finds))
        // Default: one plain trk with a trkseg per continuous segment; the opt-in colours are in ExportColoursTest.
        val xml = GpxWriter.toString(Geo.track(), Geo.finds)
        val root = TestSupport.parseXml(xml).documentElement
        assertThat(root.namespaceURI).isEqualTo(GpxWriter.GPX_NAMESPACE)
        assertThat(root.getAttribute("version")).isEqualTo("1.1")
        val kids = root.childElements().map { it.localNameOrName() }
        assertThat(kids).containsExactly("metadata", "wpt", "wpt", "trk").inOrder()
        val wpt = root.els("wpt")[0]
        assertThat(wpt.getAttribute("lat")).isEqualTo("50.3701234")
        assertThat(wpt.getAttribute("lon")).isEqualTo("12.9105678")
        assertThat(wpt.childElements().map { it.localNameOrName() })
            .containsExactly("ele", "time", "name", "desc", "src", "sym", "type", "extensions").inOrder()
        assertThat(wpt.el("name").textContent).isEqualTo("Uraninite <crust> & 'Ř'")
        assertThat(wpt.el("desc").textContent).isEqualTo("under the \"big\" rock ]]>")
        val ext = wpt.el("extensions")
        assertThat(ext.el("doseRate").namespaceURI).isEqualTo(GpxWriter.NAMESPACE)
        assertThat(ext.el("doseRate").textContent).isEqualTo("2.345")
        assertThat(ext.el("ratio").textContent).isEqualTo("12.3")
        assertThat(ext.el("photo").textContent).isEqualTo("find_1.jpg")
        assertThat(root.els("wpt")[1].el("name").textContent).isEqualTo("0.45 µSv/h")

        val trk = root.el("trk")
        assertThat(trk.el("name").textContent).isEqualTo("Rovnost <dump> & \"heap\"")
        val segs = trk.els("trkseg")
        assertThat(segs.map { it.els("trkpt").size }).containsExactly(5, 2).inOrder()
        val p1 = segs[0].els("trkpt")[1]
        assertThat(p1.childElements().map { it.localNameOrName() }).containsExactly("ele", "time", "cmt", "extensions").inOrder()
        assertThat(p1.el("time").textContent).isEqualTo("2025-12-23T08:56:57.347Z")
        assertThat(p1.el("cmt").textContent).isEqualTo("a<b>&c")
        assertThat(p1.el("extensions").el("cps").textContent).isEqualTo("38.5")
        assertThat(root.el("metadata").el("bounds").getAttribute("minlat")).isEqualTo("50.37")
    }

    @Test
    fun findsOnly_andNoSplitting() {
        val root = TestSupport.parseXml(GpxWriter.toString(null, Geo.finds)).documentElement
        assertThat(root.childElements().map { it.localNameOrName() }).containsExactly("metadata", "wpt", "wpt").inOrder()
        val sw = java.io.StringWriter()
        GpxWriter.write(Geo.track(), emptyList(), sw, maxGapMs = 0)
        assertThat(TestSupport.parseXml(sw.toString()).documentElement.el("trk").els("trkseg")).hasSize(1)
    }

    @Test
    fun czechLocale() = TestSupport.withCzechDefaults {
        val xml = GpxWriter.toString(Geo.track(), Geo.finds)
        assertThat(xml).contains("lat=\"50.37\" lon=\"12.91\"")
        assertThat(xml).contains("<ft:doseRate unit=\"uSv/h\">0.1</ft:doseRate>")
        assertThat(Regex("\\d,\\d").containsMatchIn(xml)).isFalse()
    }

    @Test
    fun validatesAgainstGpxSchema_whenProvided() {
        val xsd = TestSupport.sysProp("fieldtick.gpxXsd")
        assumeTrue("set -Pfieldtick.gpxXsd to validate", xsd != null)
        TestSupport.validate(GpxWriter.toString(Geo.track(), Geo.finds), xsd!!)
        TestSupport.validate(GpxWriter.toString(null, emptyList()), xsd)
        val edge = ExportTrack("e", null, null, listOf(Geo.point(0, 0.1).copy(lon = 180.0, lat = -90.0)))
        TestSupport.validate(GpxWriter.toString(edge, emptyList()), xsd)
    }
}

class KmlWriterTest {

    @Test
    fun bandRuns_shareBoundaryPoints() {
        val seg = TrackGeometry.segments(Geo.track().points).first()
        val runs = TrackGeometry.bandRuns(seg, DoseBands.DEFAULT)
        // doses 0.1, 0.5, 0.5, 2.0, 0.1 → bands green | yellow yellow | orange | green
        assertThat(runs.map { DoseBands.DEFAULT.indexOf(it.first) }).containsExactly(1, 2, 0).inOrder()
        assertThat(runs[0].second).containsExactly(seg[0], seg[1], seg[2]).inOrder()
        assertThat(runs[1].second).containsExactly(seg[2], seg[3]).inOrder()
        assertThat(runs[2].second).containsExactly(seg[3], seg[4]).inOrder()
        // Every edge of the segment is drawn exactly once.
        assertThat(runs.sumOf { it.second.size - 1 }).isEqualTo(seg.size - 1)
    }

    @Test
    fun segments_dropNonFinite_andSplitOnGaps() {
        val pts = Geo.track().points.toMutableList()
        pts.add(2, Geo.point(9, 0.1).copy(lat = Double.NaN))
        val segs = TrackGeometry.segments(pts)
        assertThat(segs.map { it.size }).containsExactly(5, 2).inOrder()
        assertThat(TrackGeometry.segments(emptyList())).isEmpty()
        assertThat(TrackGeometry.bandRuns(listOf(Geo.point(0, 1.0)), DoseBands.DEFAULT)).isEmpty()
    }

    @Test
    fun doseBands() {
        val b = DoseBands.DEFAULT
        assertThat(b.bandFor(Double.NaN)).isEqualTo(b.bands[0])
        assertThat(b.bandFor(-1.0)).isEqualTo(b.bands[0])
        assertThat(b.bandFor(0.29)).isEqualTo(b.bands[0])
        assertThat(b.bandFor(0.3)).isEqualTo(b.bands[1])
        assertThat(b.bandFor(1.0)).isEqualTo(b.bands[2])
        assertThat(b.bandFor(10.0)).isEqualTo(b.bands[3])
        assertThat(b.bandFor(1e6)).isEqualTo(b.bands[4])
        assertThat(DoseBand(0.0, 0x112233, "x").kmlColor).isEqualTo("ff332211")
        assertThat(DoseBand(0.0, 0x112233, "x").hex).isEqualTo("#112233")
        assertThat(b.bands.map { it.label }).containsExactly("< 0.3 µSv/h", "0.3–1 µSv/h", "1–10 µSv/h", "10–100 µSv/h", "≥ 100 µSv/h").inOrder()
    }

    @Test
    fun structure() {
        val xml = KmlWriter.toString(Geo.track(), Geo.finds, zone = ZoneId.of("Europe/Prague"))
        TestSupport.writeSample("track.kml", xml)
        val doc = TestSupport.parseXml(xml).documentElement
        assertThat(doc.namespaceURI).isEqualTo(KmlWriter.NAMESPACE)
        val d = doc.el("Document")
        assertThat(d.el("name").textContent).isEqualTo("Rovnost <dump> & \"heap\"")
        assertThat(d.els("Style").map { it.getAttribute("id") }).containsExactly("band-0", "band-1", "band-2", "band-3", "band-4", "find").inOrder()
        assertThat(d.els("Style")[0].el("LineStyle").el("color").textContent).isEqualTo("ff327d2e")
        val folders = d.els("Folder")
        assertThat(folders.map { it.el("name").textContent }).containsExactly("Track", "Finds").inOrder()
        val lines = folders[0].els("Placemark")
        assertThat(lines.map { it.el("styleUrl").textContent }).containsExactly("#band-1", "#band-2", "#band-0", "#band-0").inOrder()
        val firstCoords = lines[0].el("LineString").el("coordinates").textContent.split(' ')
        assertThat(firstCoords[0]).isEqualTo("12.91,50.37,700") // lon,lat,alt
        val finds = folders[1].els("Placemark")
        assertThat(finds).hasSize(2)
        val f = finds[0]
        assertThat(f.childElements().map { it.localNameOrName() })
            .containsExactly("name", "description", "TimeStamp", "styleUrl", "ExtendedData", "Point").inOrder()
        assertThat(f.el("description").textContent).isEqualTo(
            "2.35 µSv/h (×12.3 background), 180.6 cps\n2025-12-23 09:57:00 +01:00\nRC-110-000123\nunder the \"big\" rock ]]>",
        )
        assertThat(f.el("Point").el("coordinates").textContent).isEqualTo("12.9105678,50.3701234,712.3")
        assertThat(f.el("TimeStamp").el("when").textContent).isEqualTo("2025-12-23T08:57:00.347Z")
    }

    @Test
    fun czechLocale() = TestSupport.withCzechDefaults {
        val xml = KmlWriter.toString(Geo.track(), Geo.finds)
        assertThat(xml).contains("<coordinates>12.91,50.37,700 ")
        assertThat(xml).contains("<color>ff327d2e</color>")
    }
}

class GeoJsonWriterTest {

    @Suppress("UNCHECKED_CAST")
    private fun parse(s: String) = JsonReader.parse(s) as Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    @Test
    fun featureCollection_lonLatOrder_multiLine_andFinds() {
        val s = GeoJsonWriter.toString(Geo.track(), Geo.finds)
        TestSupport.writeSample("track.geojson", s)
        val root = parse(s)
        assertThat(root["type"]).isEqualTo("FeatureCollection")
        val features = root["features"] as List<Map<String, Any?>>
        // data feature + 4 coloured band runs (see ExportColoursTest) + 2 finds
        assertThat(features).hasSize(7)
        val track = features[0]
        val geom = track["geometry"] as Map<String, Any?>
        assertThat(geom["type"]).isEqualTo("MultiLineString")
        val coords = geom["coordinates"] as List<List<List<Double>>>
        assertThat(coords.map { it.size }).containsExactly(5, 2).inOrder()
        assertThat(coords[0][0]).containsExactly(12.91, 50.37, 700.0).inOrder()
        val props = track["properties"] as Map<String, Any?>
        assertThat(props["kind"]).isEqualTo("track")
        assertThat(props["name"]).isEqualTo("Rovnost <dump> & \"heap\"")
        assertThat(props["maxDoseRateMicroSvH"]).isEqualTo(2.0)
        val cp = props["coordinateProperties"] as Map<String, Any?>
        val times = cp["times"] as List<List<String>>
        assertThat(times[0][0]).isEqualTo("2025-12-23T08:56:55.347Z")
        assertThat((cp["doseRateMicroSvH"] as List<List<Double>>)[0]).containsExactly(0.1, 0.5, 0.5, 2.0, 0.1).inOrder()
        val find = features[5]
        assertThat((find["geometry"] as Map<String, Any?>)["coordinates"]).isEqualTo(listOf(12.9105678, 50.3701234, 712.3))
        val fp = find["properties"] as Map<String, Any?>
        assertThat(fp["kind"]).isEqualTo("find")
        assertThat(fp["name"]).isEqualTo("Uraninite <crust> & 'Ř'")
        assertThat(fp["ratioBackground"]).isEqualTo(12.3)
        assertThat(fp["note"]).isEqualTo("under the \"big\" rock ]]>")
    }

    @Suppress("UNCHECKED_CAST")
    @Test
    fun singleSegment_isLineString_nanBecomesNull_shortSegmentsDropped_altOnlyIfAll() {
        val pts = listOf(
            Geo.point(0, Double.NaN, alt = null),
            Geo.point(1, 0.2),
            Geo.point(2, 0.3, gapMs = 3_600_000), // lone point after a gap: dropped from the line
        )
        val root = parse(GeoJsonWriter.toString(ExportTrack("t", null, null, pts), samplePoints = true))
        val features = root["features"] as List<Map<String, Any?>>
        val geom = features[0]["geometry"] as Map<String, Any?>
        assertThat(geom["type"]).isEqualTo("LineString")
        val coords = geom["coordinates"] as List<List<Double>>
        assertThat(coords).hasSize(2)
        assertThat(coords[0]).hasSize(2) // no altitude because one vertex lacks it
        val dose = ((features[0]["properties"] as Map<String, Any?>)["coordinateProperties"] as Map<String, Any?>)["doseRateMicroSvH"] as List<Any?>
        assertThat(dose[0]).isNull()
        // samplePoints: one Point per sample, including the lone one.
        assertThat(features.drop(1).map { (it["properties"] as Map<String, Any?>)["kind"] }).containsExactly("track-band", "sample", "sample", "sample")
    }

    @Suppress("UNCHECKED_CAST")
    @Test
    fun singletonTrack_isEmittedAsPointWithoutSamplePoints() {
        val root = parse(GeoJsonWriter.toString(ExportTrack("one", null, null, listOf(Geo.point(0, 0.4)))))
        val features = root["features"] as List<Map<String, Any?>>
        assertThat(features).hasSize(1)
        assertThat((features[0]["geometry"] as Map<String, Any?>)["type"]).isEqualTo("Point")
        assertThat((features[0]["properties"] as Map<String, Any?>)["kind"]).isEqualTo("sample")
    }

    @Test
    fun emptyCollection_andEscaping() {
        val s = GeoJsonWriter.toString(null, listOf(Geo.finds[0].copy(name = "tab\tnl\n\u0001 \u2028 \"q\" \\")))
        val root = parse(s)
        @Suppress("UNCHECKED_CAST")
        val name = ((root["features"] as List<Map<String, Any?>>)[0]["properties"] as Map<String, Any?>)["name"]
        assertThat(name).isEqualTo("tab\tnl\n\u0001 \u2028 \"q\" \\")
        assertThat(s).contains("\\u0001")
        assertThat(parse(GeoJsonWriter.toString(null, emptyList()))["features"]).isEqualTo(emptyList<Any>())
    }

    @Test
    fun czechLocale() = TestSupport.withCzechDefaults {
        val s = GeoJsonWriter.toString(Geo.track(), Geo.finds)
        assertThat(s).contains("[12.91, 50.37, 700]")
        assertThat(Regex("\\d,\\d").containsMatchIn(s)).isFalse()
    }
}

class JsonReaderTest {
    @Test
    fun parsesAndRejects() {
        assertThat(JsonReader.parse("""{"a":[1,-2.5e2,true,false,null,"x\u00e9\n"],"b":{}}""")).isEqualTo(
            mapOf("a" to listOf(1.0, -250.0, true, false, null, "xé\n"), "b" to emptyMap<String, Any?>()),
        )
        for (bad in listOf("", "{", "[1,]", "{\"a\" 1}", "tru", "\"unterminated", "1 2", "[" .repeat(100) + "]".repeat(100))) {
            try {
                JsonReader.parse(bad)
                throw AssertionError("should fail: $bad")
            } catch (_: ExportFormatException) {
            }
        }
    }
}
