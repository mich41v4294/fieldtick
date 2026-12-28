package app.fieldtick.export

import app.fieldtick.model.CustomMapLink
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Synthetic fixtures in the shapes real converters write (OsmAnd HTML desc, GDAL/OGR extensions, plain GPX). */
class PointDetailsTest {
    // As OsmAnd's GeoJSON converter writes it, after the XML layer: escaped HTML with `&amp;` left in the href.
    private val osmandDesc = "<b>img:</b> <a href=\"https://photos.example.org/get.php?id=11&amp;type=photo\">Photo 1</a><br/>" +
        "<b>img:</b> <a href=\"https://photos.example.org/get.php?id=12&amp;type=photo\">Photo 2</a><br/>" +
        "<b>druh:</b> Štola<br/><b>ident:</b> 9001<br/><b>nazev_objektu:</b> Štola &quot;Nová&quot; č.7<br/>" +
        "<b>poznamka:</b> A &gt; B &amp; C &#x27;x&#39;"

    @Test fun osmandKeyValueHtmlBecomesFieldsAndPhotoLinks() {
        val d = PointRecord.of("Štola Nová", osmandDesc).details()
        assertThat(d.title).isEqualTo("Štola Nová")
        assertThat(d.fields).containsExactly(
            PointField("druh", "Štola"),
            PointField("ident", "9001"),
            PointField("nazev_objektu", "Štola \"Nová\" č.7"),
            PointField("poznamka", "A > B & C 'x'"),
        ).inOrder()
        assertThat(d.photos.map { it.url }).containsExactly(
            "https://photos.example.org/get.php?id=11&type=photo",
            "https://photos.example.org/get.php?id=12&type=photo",
        ).inOrder()
        assertThat(d.photos.map { it.label }).containsExactly("Photo 1", "Photo 2").inOrder()
        assertThat(d.text).isEmpty()
        assertThat(d.photos.first().host).isEqualTo("photos.example.org")
    }

    @Test fun nameFallsBackToANameFieldThenTheKindNeverToAMapSheetName() {
        val usgs = "<b>county:</b> Somewhere<br/><b>ftr_type:</b> Adit<br/><b>topo_name:</b> Big Butte<br/><b>topo_scale:</b> 62500"
        assertThat(PointRecord.of("", usgs).details().title).isEqualTo("Adit")
        assertThat(PointRecord.of("", usgs).name).isEmpty()
        val named = "<b>ftr_name:</b> Lucky Tunnel<br/><b>ftr_type:</b> Adit<br/><b>topo_name:</b> Big Butte"
        assertThat(PointRecord.of("", named).name).isEqualTo("Lucky Tunnel")
        assertThat(PointRecord.of("", "<b>nazev_objektu:</b> Jáma 2<br/><b>druh_objektu:</b> Jáma").name).isEqualTo("Jáma 2")
        assertThat(PointRecord.of("", "<b>name:</b> Bruch I<br/><b>art:</b> Abbau").name).isEqualTo("Bruch I")
        // A <type> is a fallback title, but OsmAnd's "Area <id>" grouping is not.
        assertThat(PointRecord.of("", "", type = "adit entrance").details().title).isEqualTo("adit entrance")
        assertThat(PointRecord.of("", "", type = "Area 0042").details().title).isEmpty()
    }

    @Test fun ogrExtensionsAreFieldsAndGdalListsBecomeLinks() {
        val ext = linkedMapOf(
            "ogr:ident" to "9001",
            "ogr:iri" to "https://registry.example.org/od/9001",
            "ogr:obr" to "(2:https://photos.example.org/a.php?id=1&type=photo,https://photos.example.org/a.php?id=2,3&type=photo)",
            "ogr:nazev_objektu" to "Štola U Lípy",
            "ogr:empty_list" to "(0:)",
            "ogr:numbers" to "(3:1,2,3)",
            "osmand:icon" to "tunnel",
            "osmand:color" to "#ff0000",
            "osmand:obec_kod" to "0042",
        )
        val r = PointRecord.of("", extensions = ext)
        val d = r.details()
        assertThat(d.title).isEqualTo("Štola U Lípy")
        assertThat(d.fields).containsExactly(
            PointField("ident", "9001"), PointField("nazev_objektu", "Štola U Lípy"), PointField("numbers", "1, 2, 3"),
            PointField("obec_kod", "0042"),   // OsmAnd data extension shown; its styling (icon, color) is not
        ).inOrder()
        assertThat(d.photos.map { it.url }).containsExactly(
            "https://photos.example.org/a.php?id=1&type=photo", "https://photos.example.org/a.php?id=2,3&type=photo",
        ).inOrder()
        assertThat(d.photos.map { it.label }).containsExactly("obr 1", "obr 2").inOrder()
        assertThat(d.otherLinks.single().url).isEqualTo("https://registry.example.org/od/9001")
        assertThat(d.otherLinks.single().label).isEqualTo("iri")
    }

    @Test fun plainTextDescriptionStaysAsWritten() {
        val plain = "Upper valley, left bank. X=1000000.00 Y=500000.00 Z=300.00 m.\nSource: archive p.12 & notes <3"
        val d = PointRecord.of("Adit 7", plain, type = "adit entrance").details()
        assertThat(d.fields).isEmpty()
        assertThat(d.text).isEqualTo(plain)
        assertThat(d.title).isEqualTo("Adit 7")
    }

    @Test fun gpxLinksAndImagesOnlyHttpAndHttps() {
        val links = listOf(
            CustomMapLink("https://example.org/p.jpg", "", "image/jpeg"),
            CustomMapLink("javascript:alert(1)", "x"),
            CustomMapLink("file:///sdcard/secret.txt", "f"),
            CustomMapLink("content://contacts/1", "c"),
            CustomMapLink("HTTPS://Example.org/page", "Site"),
            CustomMapLink("https://good.example@evil.example/", "spoof"),
            CustomMapLink("http://example.org/a b", "space"),
        )
        val desc = "<img src=\"https://example.org/i.png\" alt=\"Shaft\"><a href=\"javascript:alert(1)\">Click</a>" +
            "<a href='data:text/html,x'>d</a><a href=\"//example.org/rel\">rel</a>"
        val d = PointRecord.of("P", desc, links = links).details()
        assertThat(d.links.map { it.url }).containsExactly(
            "https://example.org/i.png", "https://example.org/p.jpg", "https://Example.org/page", "http://example.org/a%20b",
        ).inOrder()
        assertThat(d.photos.map { it.url }).containsExactly("https://example.org/i.png", "https://example.org/p.jpg")
        // The text of a rejected link stays as text, its address goes.
        assertThat(d.text).contains("Click")
        assertThat(d.links.none { it.url.contains("javascript") }).isTrue()
    }

    @Test fun tablesScriptsCommentsCdataAndUnbalancedTags() {
        val desc = "<script>alert('x')</script><style>b{}</style><!-- hidden -->" +
            "<table><tr><td>Depth</td><td>30 m</td></tr><tr><td>a</td><td>b</td><td>c</td></tr></table>" +
            "<![CDATA[<b>not:</b> markup]]><br><b><i>Ore:</i></b> U, <b>Th</b><br>" +
            "<div><span>Open <b>unclosed <i>tags"
        val d = PointRecord.of("P", desc).details()
        assertThat(d.fields).containsExactly(PointField("Depth", "30 m"), PointField("Ore", "U, Th")).inOrder()
        assertThat(d.text).contains("a · b · c")
        assertThat(d.text).contains("<b>not:</b> markup")
        assertThat(d.text).contains("Open unclosed tags")
        assertThat(d.text).doesNotContain("alert")
        assertThat(d.text).doesNotContain("hidden")
    }

    @Test fun literalAngleBracketsAndUnknownEntitiesSurvive() {
        val d = PointRecord.of("P", "<b>dose:</b> < 0.2 µSv/h &unknown; AT&T<br/><b>x:</b> 1 <2").details()
        assertThat(d.fields).containsExactly(PointField("dose", "< 0.2 µSv/h &unknown; AT&T"), PointField("x", "1 <2")).inOrder()
    }

    @Test fun hostileInputIsBoundedAndNeverThrows() {
        val cases = listOf(
            "<".repeat(200_000),
            "<b>".repeat(100_000),
            "<a href=\"".repeat(50_000),
            "&".repeat(100_000) + "&#xFFFFFFFF;&#0;&#xD800;",
            (1..10_000).joinToString("") { "<b>k$it:</b> v$it<br/>" },
            (1..5_000).joinToString("") { "<a href=\"https://e.org/$it\">Photo $it</a>" },
            "<div " + "x".repeat(100_000),
            "<b>key:</b> " + "v".repeat(500_000),
            "\u0000\u0007<b>ctl\u0001:</b> \u202Eevil\u202C",
        )
        for (c in cases) {
            val start = System.nanoTime()
            val r = PointRecord.of("", c)
            val ms = (System.nanoTime() - start) / 1_000_000
            assertThat(ms).isLessThan(2_000)
            assertThat(r.fields.size).isAtMost(PointRecord.MAX_FIELDS)
            assertThat(r.links.size).isAtMost(PointRecord.MAX_LINKS)
            assertThat(r.text.length).isAtMost(PointRecord.MAX_TEXT_CHARS)
            r.fields.forEach { assertThat(it.value.length).isAtMost(PointRecord.MAX_VALUE_CHARS + 1) }
        }
        val ctl = PointRecord.of("", "\u0000\u0007<b>ctl\u0001:</b> \u202Eevil\u202C").fields.single()
        assertThat(ctl).isEqualTo(PointField("ctl", "evil"))
    }

    /** The example waypoint of docs/IMPORT_FORMATS.md ("Writing your own files") reads as the docs say. */
    @Test fun documentedExampleWaypoint() {
        val gpx = """<gpx version="1.1" creator="example" xmlns="http://www.topografix.com/GPX/1/1"
     xmlns:osmand="https://osmand.net/docs/technical/osmand-file-formats/osmand-gpx">
  <wpt lat="50.1234" lon="14.5678">
    <name>Old adit No. 3</name>
    <desc>&lt;b&gt;kind:&lt;/b&gt; adit&lt;br/&gt;&lt;b&gt;length:&lt;/b&gt; 120 m&lt;br/&gt;&lt;b&gt;mineral:&lt;/b&gt; fluorite, baryte&lt;br/&gt;&lt;img src="https://photos.example.org/adit3-portal.jpg" alt="Portal"/&gt;</desc>
    <link href="https://photos.example.org/adit3-dump.jpg"><text>Photo 2</text><type>image/jpeg</type></link>
    <type>Adits</type>
    <extensions>
      <osmand:icon>tunnel</osmand:icon>
      <osmand:color>#d97706</osmand:color>
      <osmand:background>circle</osmand:background>
    </extensions>
  </wpt>
</gpx>"""
        for (w in listOf(GpxReader.read(gpx).layer.waypoints.single(), GpxReader.readForMap(gpx.byteInputStream()).layer.waypoints.single())) {
            val d = PointRecord.of(w.name, w.description, w.comment, w.type, w.links, w.extensions).details()
            assertThat(d.title).isEqualTo("Old adit No. 3")
            assertThat(d.fields).containsExactly(
                PointField("kind", "adit"), PointField("length", "120 m"), PointField("mineral", "fluorite, baryte"),
            ).inOrder()
            assertThat(d.photos.map { it.url }).containsExactly(
                "https://photos.example.org/adit3-portal.jpg", "https://photos.example.org/adit3-dump.jpg",
            ).inOrder()
            assertThat(d.otherLinks).isEmpty()
            assertThat(w.style.color).isEqualTo("#d97706")
        }
    }

    @Test fun extensionFieldsRepeatingTheDescriptionShowOnceAndConflictsStayApart() {
        val desc = "<b>bis_id:</b> 7000XY000001<br/><b>art:</b> Abbau<br/><b>beginn:</b> 2022"
        val ext = linkedMapOf(
            "osmand:icon" to "crater", "osmand:background" to "square", "osmand:color" to "#000080",
            "osmand:bis_id" to "7000XY000001",          // same as the description: once
            "osmand:art" to "Verfüllung",               // same label, other value: both, the extension under its full name
            "osmand:extra" to "only here",
        )
        val d = PointRecord.of("Bruch", desc, extensions = ext).details()
        assertThat(d.fields).containsExactly(
            PointField("bis_id", "7000XY000001"), PointField("art", "Abbau"), PointField("beginn", "2022"),
            PointField("osmand:art", "Verfüllung"), PointField("extra", "only here"),
        ).inOrder()
    }

    @Test fun plainDecimalsLoseTrailingZerosEverythingElseStays() {
        val cases = mapOf(
            "489.00000000" to "489", "2.50000" to "2.5", "-3.250" to "-3.25", "+1.0" to "+1", "-0.000" to "0", "0.50" to "0.5",
            "0214" to "0214", "00.50" to "00.50", "1.2.3" to "1.2.3", "1. 8. 1954" to "1. 8. 1954", "2,50" to "2,50",
            "12" to "12", "3.14 m" to "3.14 m", "1e5" to "1e5", "7.0x" to "7.0x", "5." to "5.", ".5" to ".5",
        )
        for ((raw, shown) in cases) {
            assertThat(PointRecord.of("P", "<b>v:</b> $raw").details().fields.single().value).isEqualTo(shown)
        }
        assertThat(PointRecord.of("", extensions = mapOf("ogr:nadm_vyska" to "210.00000000")).details().fields.single().value).isEqualTo("210")
    }

    @Test fun commentAddsToTheDescriptionButIsNotRepeated() {
        assertThat(PointRecord.of("P", "<b>a:</b> 1", comment = "checked 2024").details().text).isEqualTo("checked 2024")
        assertThat(PointRecord.of("P", "same", comment = "same").details().text).isEqualTo("same")
    }
}
