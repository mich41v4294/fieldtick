package app.fieldtick.export.layerindex

import app.fieldtick.export.GpxReader
import app.fieldtick.export.PointField
import app.fieldtick.export.PointRecord
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/**
 * Point details survive the on-disk index exactly as the in-memory path parses them: an OsmAnd-style point with many
 * photo links, a GDAL/OGR point without <name>/<desc>, a nameless USGS-style point and a plain-text one.
 */
class LayerIndexDetailsTest {
    private lateinit var dir: File

    @Before fun setUp() { dir = File(System.getProperty("java.io.tmpdir"), "ft-ixdetails-${System.nanoTime()}").also { it.mkdirs() } }
    @After fun tearDown() { dir.deleteRecursively() }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private val photos = (1..62).joinToString("") {
        "<b>img:</b> <a href=\"https://photos.example.org/get.php?id=$it&amp;type=photo\">Photo $it</a><br/>"
    }
    private val osmandDesc = photos + "<b>druh:</b> Štola<br/><b>ident:</b> 77<br/><b>nazev_objektu:</b> Štola &quot;Nová&quot;<br/>" +
        "<b>zdroj:</b> " + "Zpráva o průzkumu ".repeat(40)

    private val gpx = """<?xml version="1.0" encoding="UTF-8"?>
<gpx version="1.1" creator="t" xmlns="http://www.topografix.com/GPX/1/1" xmlns:osmand="https://osmand.net" xmlns:ogr="http://osgeo.org/gdal">
<wpt lat="49.5" lon="15.6"><extensions><osmand:icon>tunnel</osmand:icon><osmand:obec_kod>0042</osmand:obec_kod></extensions><name>Štola Nová</name><desc>${esc(osmandDesc)}</desc><type>Area 0042</type></wpt>
<wpt lat="49.6" lon="15.7"><extensions><ogr:ident>9002</ogr:ident><ogr:iri>https://registry.example.org/od/9002</ogr:iri><ogr:obr>(1:https://photos.example.org/get.php?id=9&amp;type=photo)</ogr:obr><ogr:nazev_objektu>Štola Pod Skalou</ogr:nazev_objektu><ogr:druh_objektu>Štola</ogr:druh_objektu></extensions></wpt>
<wpt lat="38.1" lon="-110.4"><extensions><osmand:icon>man_made_mineshaft</osmand:icon></extensions><desc>${esc("<b>county:</b> Example County<br/><b>ftr_type:</b> Adit<br/><b>topo_name:</b> Big Butte")}</desc></wpt>
<wpt lat="48.7" lon="17.9"><name>Adit 7</name><desc>Upper valley. Z=300.00 m.</desc><type>adit entrance</type><link href="https://example.org/plan.jpg"><text>Plan</text></link></wpt>
</gpx>"""

    private fun index(): LayerIndex {
        val f = File(dir, "d.ftidx")
        LayerIndexBuilder.build(gpx.byteInputStream(), gpx.length.toLong(), f)
        return LayerIndex.open(f)!!
    }

    private fun LayerIndex.at(lat: Double): Int { var id = -1; forEachPoint { i, la, _ -> if (Math.abs(la - lat) < 1e-6) id = i }; return id }

    @Test fun indexedDetailsEqualTheInMemoryParse() {
        val idx = index()
        val memory = GpxReader.readForMap(gpx.byteInputStream()).layer.waypoints
        for (w in memory) {
            val expected = PointRecord.of(w.name, w.description, w.comment, w.type, w.links, w.extensions).details()
            val stored = idx.label(idx.at(w.lat))!!.record.details()
            assertThat(stored).isEqualTo(expected)
        }
    }

    @Test fun recordsKeepEveryPhotoFieldAndFallbackName() {
        val idx = index()
        val osm = idx.label(idx.at(49.5))!!.record.details()
        assertThat(osm.title).isEqualTo("Štola Nová")
        assertThat(osm.photos).hasSize(62)
        assertThat(osm.photos.last().url).isEqualTo("https://photos.example.org/get.php?id=62&type=photo")
        assertThat(osm.fields.map { it.label }).containsExactly("druh", "ident", "nazev_objektu", "zdroj", "obec_kod").inOrder()
        assertThat(osm.fields[2]).isEqualTo(PointField("nazev_objektu", "Štola \"Nová\""))

        val ogr = idx.label(idx.at(49.6))!!.record.details()
        assertThat(ogr.title).isEqualTo("Štola Pod Skalou")
        assertThat(idx.name(idx.at(49.6))).isEqualTo("Štola Pod Skalou")   // searchable although the file has no <name>
        assertThat(ogr.photos.single().url).isEqualTo("https://photos.example.org/get.php?id=9&type=photo")
        assertThat(ogr.fields).contains(PointField("ident", "9002"))

        val usgs = idx.label(idx.at(38.1))!!.record
        assertThat(usgs.name).isEmpty()
        assertThat(usgs.details().title).isEqualTo("Adit")
        assertThat(idx.name(idx.at(38.1))).isEmpty()

        val plain = idx.label(idx.at(48.7))!!.record.details()
        assertThat(plain.text).isEqualTo("Upper valley. Z=300.00 m.")
        assertThat(plain.photos.single().label).isEqualTo("Plan")
    }

    @Test fun aRecordOverTheByteBudgetDropsWholeItemsNeverCutsOne() {
        val many = (1..3000).joinToString("") { "<b>field_$it:</b> ${"x".repeat(120)} $it<br/>" }
        val doc = """<gpx version="1.1" creator="t" xmlns="http://www.topografix.com/GPX/1/1"><wpt lat="1" lon="2"><name>N</name><desc>${esc(many)}</desc></wpt></gpx>"""
        val f = File(dir, "big.ftidx")
        LayerIndexBuilder.build(doc.byteInputStream(), doc.length.toLong(), f)
        val r = LayerIndex.open(f)!!.label(0)!!.record
        assertThat(r.fields.size).isLessThan(PointRecord.MAX_FIELDS)
        assertThat(r.fields.size).isGreaterThan(100)
        r.fields.forEachIndexed { i, fld -> assertThat(fld).isEqualTo(PointField("field_${i + 1}", "${"x".repeat(120)} ${i + 1}")) }
    }

    @Test fun aDamagedRecordReadsAsEmptyNotACrash() {
        val f = File(dir, "d.ftidx")
        LayerIndexBuilder.build(gpx.byteInputStream(), gpx.length.toLong(), f)
        // Overwrite the start of the records blob with huge lengths.
        RandomAccessFile(f, "rw").use { raf ->
            raf.seek(48); val namesOff = raf.readLong()
            raf.seek(namesOff); repeat(64) { raf.writeShort(0xffff) }
        }
        val idx = LayerIndex.open(f)!!
        for (i in 0 until idx.pointCount) { idx.label(i); idx.name(i) }
    }
}
