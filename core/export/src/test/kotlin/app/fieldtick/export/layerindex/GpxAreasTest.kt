package app.fieldtick.export.layerindex

import app.fieldtick.export.GpxAreas
import app.fieldtick.export.GpxReader
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

class GpxAreasTest {
    private fun gpx(body: String) = """<gpx version="1.1" creator="t" xmlns="http://www.topografix.com/GPX/1/1">$body</gpx>"""
    private fun trk(name: String, vararg pts: String) =
        "<trk><name>$name</name><trkseg>" + pts.joinToString("") { val (a, b) = it.split(','); "<trkpt lat=\"$a\" lon=\"$b\"/>" } + "</trkseg></trk>"

    private val square = arrayOf("50,14", "50,14.001", "50.001,14.001", "50.001,14", "50,14")
    private val open = arrayOf("50,14", "50,14.001", "50.001,14.001", "50.001,14")
    // Ends 2 m from the start: closed only with an Area marker waypoint.
    private val near = arrayOf("50,14", "50,14.001", "50.001,14.001", "50.001,14", "50.000018,14")

    @Test fun exactlyClosedRingIsAnAreaAndOpenLineIsNot() {
        val a = GpxAreas.analyze(gpx(trk("ring", *square) + trk("adit", *open)).byteInputStream())
        assertThat(a.areaSegments).isEqualTo(1)
        assertThat(a.lineSegments).isEqualTo(1)
    }

    @Test fun nearClosedRingNeedsAnAreaMarkerAndTooFewPointsNeverCount() {
        val noMarker = GpxAreas.analyze(gpx(trk("n", *near)).byteInputStream())
        assertThat(noMarker.areaSegments).isEqualTo(0)
        val marker = GpxAreas.analyze(gpx("<wpt lat=\"50\" lon=\"14\"><name>n</name><type>Area mine</type></wpt>" + trk("n", *near)).byteInputStream())
        assertThat(marker.areaSegments).isEqualTo(1)
        assertThat(marker.markers).isEqualTo(1)
        val triangle = GpxAreas.analyze(gpx(trk("t", "50,14", "50,14.001", "50,14")).byteInputStream())
        assertThat(triangle.areaSegments).isEqualTo(0)
        val farLoop = GpxAreas.analyze(gpx(trk("f", "50,14", "50,14.001", "50.001,14.001", "50.001,14", "50.0001,14")).byteInputStream())
        assertThat(farLoop.areaSegments).isEqualTo(0)
    }

    @Test fun multiSegmentAditLinesStayLines() {
        val seg = { y: Int -> "<trkseg><trkpt lat=\"50.$y\" lon=\"14\"/><trkpt lat=\"50.$y\" lon=\"14.001\"/><trkpt lat=\"50.${y}1\" lon=\"14.002\"/><trkpt lat=\"50.${y}2\" lon=\"14.003\"/></trkseg>" }
        val doc = gpx("<trk><name>adits</name>" + (1..20).joinToString("") { seg(it) } + "</trk>")
        val a = GpxAreas.analyze(doc.byteInputStream())
        assertThat(a.areaSegments).isEqualTo(0)
        assertThat(a.lineSegments).isEqualTo(20)
    }

    @Test fun smallLayerSplitMovesRingsToAreasOrDropsThem() {
        val doc = gpx("<wpt lat=\"50\" lon=\"14\"><type>Area x</type></wpt><wpt lat=\"51\" lon=\"15\"/>" + trk("ring", *square) + trk("adit", *open))
        val layer = GpxReader.read(doc.byteInputStream()).layer
        val on = GpxAreas.apply(layer, true)
        assertThat(on.areas).hasSize(1)
        assertThat(on.areas.single().rings.single()).hasSize(5)
        assertThat(on.tracks).hasSize(1)
        assertThat(on.waypoints).hasSize(2)
        val off = GpxAreas.apply(layer, false)
        assertThat(off.areas).isEmpty()
        assertThat(off.tracks).hasSize(1)
        assertThat(off.waypoints).hasSize(2) // the Area marker stays as a point
        assertThat(GpxAreas.apply(GpxReader.read(gpx(trk("adit", *open)).byteInputStream()).layer, false).tracks).hasSize(1)
    }

    @Test fun indexKeepsAreasAsPolygonsOrSkipsThemEntirely() {
        val dir = File(System.getProperty("java.io.tmpdir"), "ft-areas-${System.nanoTime()}").also { it.mkdirs() }
        try {
            val doc = gpx("<wpt lat=\"50\" lon=\"14\"><type>Area x</type></wpt><wpt lat=\"51\" lon=\"15\"/>" + trk("ring", *square) + trk("adit", *open))
            val on = File(dir, "on.ftidx"); val off = File(dir, "off.ftidx")
            val sOn = LayerIndexBuilder.build(doc.byteInputStream(), doc.length.toLong(), on, importAreas = true)
            val sOff = LayerIndexBuilder.build(doc.byteInputStream(), doc.length.toLong(), off, importAreas = false)
            assertThat(sOn.areas).isEqualTo(1); assertThat(sOn.segments).isEqualTo(2); assertThat(sOn.points).isEqualTo(2)
            assertThat(sOff.areas).isEqualTo(0); assertThat(sOff.segments).isEqualTo(1); assertThat(sOff.points).isEqualTo(2)
            assertThat(off.length()).isLessThan(on.length())
            val lines = LayerIndex.open(on)!!.lines(13.9, 49.9, 14.1, 50.1, 15.0)
            assertThat(lines.count { it.isArea }).isEqualTo(1)
            val ring = lines.single { it.isArea }.coords
            assertThat(ring.take(2)).isEqualTo(ring.takeLast(2)) // closed
            assertThat(LayerIndex.open(off)!!.lines(13.9, 49.9, 14.1, 50.1, 15.0).none { it.isArea }).isTrue()
        } finally { dir.deleteRecursively() }
    }

    private fun rte(name: String, vararg pts: String) =
        "<rte><name>$name</name>" + pts.joinToString("") { val (a, b) = it.split(','); "<rtept lat=\"$a\" lon=\"$b\"/>" } + "</rte>"

    @Test fun aClosedRouteIsAnAreaLikeAClosedTrack() {
        val doc = gpx(rte("ring", *square) + rte("road", *open))
        val a = GpxAreas.analyze(doc.byteInputStream())
        assertThat(a.areaSegments).isEqualTo(1)
        assertThat(a.lineSegments).isEqualTo(1)
        assertThat(a.areaPoints).isEqualTo(5)
        val layer = GpxReader.read(doc.byteInputStream()).layer
        val on = GpxAreas.apply(layer, true)
        assertThat(on.areas).hasSize(1)
        assertThat(on.routes).hasSize(1)
        val off = GpxAreas.apply(layer, false)
        assertThat(off.areas).isEmpty()
        assertThat(off.routes).hasSize(1)
    }

    @Test fun aClosedRouteIsAPolygonInTheLayerIndexToo() {
        val dir = File(System.getProperty("java.io.tmpdir"), "ft-rte-${System.nanoTime()}").also { it.mkdirs() }
        try {
            val doc = gpx(rte("ring", *square) + rte("road", *open))
            val f = File(dir, "on.ftidx")
            val s = LayerIndexBuilder.build(doc.byteInputStream(), doc.length.toLong(), f, importAreas = true)
            assertThat(s.areas).isEqualTo(1)
            assertThat(LayerIndex.open(f)!!.lines(13.9, 49.9, 14.1, 50.1, 15.0).count { it.isArea }).isEqualTo(1)
        } finally { dir.deleteRecursively() }
    }
}
