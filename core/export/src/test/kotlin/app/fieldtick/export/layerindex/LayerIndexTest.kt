package app.fieldtick.export.layerindex

import app.fieldtick.export.GpxReader
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.Random

class LayerIndexTest {
    private lateinit var dir: File

    @Before fun setUp() { dir = File(System.getProperty("java.io.tmpdir"), "ft-layerindex-${System.nanoTime()}").also { it.mkdirs() } }
    @After fun tearDown() { dir.deleteRecursively() }

    private fun build(spec: SyntheticGpx.Spec, keep: Boolean = true): Triple<LayerIndex, SyntheticGpx.Written, File> {
        val gpx = File(dir, "l.gpx")
        val written = SyntheticGpx.write(gpx, spec, keep)
        val idx = File(dir, "l.ftidx")
        gpx.inputStream().use { LayerIndexBuilder.build(it, gpx.length(), idx) }
        return Triple(LayerIndex.open(idx)!!, written, gpx)
    }

    private fun e7(v: Double) = Math.round(v * 1e7) / 1e7

    @Test fun everyPointIsRetrievableWithItsNameAndDescription() {
        val (index, w, _) = build(SyntheticGpx.Spec(waypoints = 20_000))
        assertThat(index.pointCount).isEqualTo(20_000)
        val seen = HashMap<String, Int>()
        index.forEachPoint { id, lat, lon ->
            val l = index.label(id)!!
            seen["${l.name}|${"%.6f".format(lat)}|${"%.6f".format(lon)}"] = id
            assertThat(l.record.text).startsWith("Mineral occurrence in district")
            assertThat(index.name(id)).isEqualTo(l.name)
        }
        assertThat(seen).hasSize(20_000)
        for (i in 0 until 20_000 step 37) {
            assertThat(seen).containsKey("${w.names!![i]}|${"%.6f".format(w.lat!![i])}|${"%.6f".format(w.lon!![i])}")
        }
        assertThat(index.bounds!!.minLat).isAtMost(w.lat!!.min())
    }

    @Test fun viewportQueriesAreExactAgainstBruteForce() {
        val (index, w, _) = build(SyntheticGpx.Spec(waypoints = 20_000, seed = 7))
        val rnd = Random(3)
        val wlat = w.lat!!.map(::e7); val wlon = w.lon!!.map(::e7)
        repeat(300) {
            val zoom = 3.0 + rnd.nextDouble() * 11
            val spanLon = 360.0 / Math.pow(2.0, zoom)
            val cLat = -60 + rnd.nextDouble() * 120
            val cLon = -100 + rnd.nextDouble() * 200
            val south = cLat - spanLon / 2; val north = cLat + spanLon / 2
            val west = cLon - spanLon; val east = cLon + spanLon
            val expected = wlat.indices.count { wlat[it] in south..north && wlon[it] in west..east }
            val r = index.query(west, south, east, north, zoom, budget = Int.MAX_VALUE / 8)
            assertThat(r.clustered).isFalse()
            assertThat(r.hits.size).isEqualTo(expected)
            assertThat(r.hits.map { it.id }.toSet()).hasSize(expected)
            for (h in r.hits) assertThat(h.lat in south..north && h.lon in west..east).isTrue()
        }
    }

    @Test fun viewportCrossingTheAntimeridianFindsBothSides() {
        val (index, w, _) = build(SyntheticGpx.Spec(waypoints = 20_000, seed = 11))
        val wlat = w.lat!!; val wlon = w.lon!!
        val expected = wlat.indices.count { wlat[it] in -25.0..-5.0 && (wlon[it] >= 178.5 || wlon[it] <= -178.5) }
        assertThat(expected).isGreaterThan(10)
        // west 178.5 .. east 181.5 is the same strip as 178.5..180 + -180..-178.5
        val r = index.query(178.5, -25.0, 181.5, -5.0, 8.0, budget = Int.MAX_VALUE / 8)
        assertThat(r.hits.size).isEqualTo(expected)
        assertThat(r.hits.map { it.id }.toSet()).hasSize(expected)
        // Over-wide viewports (world copies) return everything once.
        val all = index.query(-540.0, -90.0, 540.0, 90.0, 0.0, budget = Int.MAX_VALUE / 8)
        assertThat(all.hits.size).isEqualTo(20_000)
    }

    @Test fun clusterCountsSumToTotalAtEveryLevelAndForCoarseViewports() {
        val (index, _, _) = build(SyntheticGpx.Spec(waypoints = 20_000, seed = 5))
        assertThat(index.clusterLevels).isGreaterThan(5)
        for (level in 1..index.clusterLevels) {
            assertThat(index.clusterCells(level).sumOf { it.count }).isEqualTo(20_000)
        }
        for (zoom in listOf(0.0, 1.0, 2.5, 4.0, 6.0, 8.0)) {
            val r = index.query(-180.0, -90.0, 180.0, 90.0, zoom, budget = 500)
            assertThat(r.clustered).isTrue()
            assertThat(r.hits.sumOf { it.count }).isEqualTo(20_000)
            assertThat(r.hits.size).isAtMost(20_000)
        }
        // Few enough points: individual points, never clusters.
        val few = index.query(-180.0, -90.0, 180.0, 90.0, 3.0, budget = 100_000)
        assertThat(few.clustered).isFalse()
        assertThat(few.hits).hasSize(20_000)
    }

    @Test fun denseViewportAtHighZoomIsCappedNotDropped() {
        // 20k points all within ~1 km: at z17 the clusters are coarser than the screen so points are sampled.
        val gpx = File(dir, "d.gpx")
        gpx.bufferedWriter().use { w ->
            w.write("<gpx version=\"1.1\" creator=\"t\" xmlns=\"http://www.topografix.com/GPX/1/1\">")
            val r = Random(1)
            repeat(20_000) { w.write("<wpt lat=\"${48 + r.nextDouble() * 0.005}\" lon=\"${14 + r.nextDouble() * 0.005}\"/>") }
            w.write("</gpx>")
        }
        val f = File(dir, "d.ftidx")
        gpx.inputStream().use { LayerIndexBuilder.build(it, gpx.length(), f) }
        val index = LayerIndex.open(f)!!
        val r = index.query(13.99, 47.99, 14.01, 48.01, 17.0, budget = 1000)
        assertThat(r.hits.size).isAtMost(4000 + 1)
        assertThat(r.hits.size).isGreaterThan(0)
    }

    @Test fun simplificationStaysWithinTolerance() {
        val rnd = Random(9)
        val n = 4000
        val lat = IntArray(n); val lon = IntArray(n)
        var a = 48.0; var b = 14.0; var h = 0.0
        for (i in 0 until n) {
            h += rnd.nextGaussian() * 0.2; a += Math.sin(h) * 0.0003; b += Math.cos(h) * 0.0003
            lat[i] = Geo.e7(a); lon[i] = Geo.e7(b)
        }
        val imp = FloatArray(n)
        Simplify.importance(lat, lon, 0, n, imp)
        var previous = n + 1
        for (tol in listOf(0.5, 2.0, 10.0, 50.0, 300.0)) {
            val keep = (0 until n).filter { imp[it] >= tol }
            assertThat(keep.first()).isEqualTo(0)
            assertThat(keep.last()).isEqualTo(n - 1)
            assertThat(keep.size).isAtMost(previous)
            previous = keep.size
            assertThat(Simplify.maxDeviation(lat, lon, 0, keep)).isAtMost(tol * 1.001 + 0.05)
        }
        assertThat(previous).isLessThan(n / 4)
    }

    @Test fun linesAreSimplifiedPerZoomAndClippedToTheViewport() {
        val (index, _, _) = build(SyntheticGpx.Spec(waypoints = 10, tracks = 2, trackPoints = 20_000, seed = 2))
        assertThat(index.segmentCount).isEqualTo(2)
        val b = index.bounds!!
        val lowZoom = index.lines(b.minLon, b.minLat, b.maxLon, b.maxLat, 6.0)
        val highZoom = index.lines(b.minLon, b.minLat, b.maxLon, b.maxLat, 16.0, maxPoints = 1_000_000)
        val lowPts = lowZoom.sumOf { it.coords.size / 2 }
        val highPts = highZoom.sumOf { it.coords.size / 2 }
        assertThat(lowPts).isLessThan(highPts)
        assertThat(lowPts).isLessThan(2000)
        // Empty viewport far away.
        assertThat(index.lines(-10.0, -10.0, -9.0, -9.0, 10.0)).isEmpty()
        // Budget is honoured by coarsening.
        val capped = index.lines(b.minLon, b.minLat, b.maxLon, b.maxLat, 18.0, maxPoints = 500)
        assertThat(capped.sumOf { it.coords.size / 2 }).isAtMost(500)
    }

    @Test fun staleOrCorruptIndexIsRejected() {
        val (index, _, gpx) = build(SyntheticGpx.Spec(waypoints = 100))
        index.close()
        val f = File(dir, "l.ftidx")
        assertThat(LayerIndexBuilder.isCurrent(f, gpx.length())).isTrue()
        assertThat(LayerIndexBuilder.isCurrent(f, gpx.length() + 1)).isFalse()
        assertThat(LayerIndexBuilder.isCurrent(File(dir, "missing.ftidx"), 1)).isFalse()
        f.writeBytes(f.readBytes().copyOf(f.length().toInt() - 7)) // truncated
        assertThat(LayerIndex.open(f)).isNull()
        f.writeBytes(ByteArray(300))
        assertThat(LayerIndex.open(f)).isNull()
    }

    @Test fun cancelAndBadInputLeaveNoFilesBehind() {
        val gpx = File(dir, "l.gpx")
        SyntheticGpx.write(gpx, SyntheticGpx.Spec(waypoints = 5000))
        val target = File(dir, "x.ftidx")
        var calls = 0
        val e = runCatching {
            gpx.inputStream().use { LayerIndexBuilder.build(it, gpx.length(), target, checkCancelled = { if (++calls > 3) throw IllegalStateException("cancelled") }) }
        }.exceptionOrNull()
        assertThat(e).isNotNull()
        assertThat(target.exists()).isFalse()
        assertThat(dir.listFiles()!!.map { it.name }).containsExactly("l.gpx")
        val bad = runCatching { LayerIndexBuilder.build("<gpx><wpt".byteInputStream(), 9, target) }.exceptionOrNull()
        assertThat(bad).isNotNull()
        assertThat(dir.listFiles()!!.map { it.name }).containsExactly("l.gpx")
    }

    @Test fun stylesGroupsHiddenPointsAndMultibyteNamesSurvive() {
        val xml = """<gpx version="1.1" creator="t" xmlns="http://www.topografix.com/GPX/1/1" xmlns:osmand="https://osmand.net">
            <wpt lat="50" lon="14"><name>Žhavé místo</name><desc>${"ž".repeat(3000)}</desc><type>A</type></wpt>
            <wpt lat="50.1" lon="14.1"><type>B</type><extensions><osmand:color>#ff0000</osmand:color></extensions></wpt>
            <wpt lat="50.2" lon="14.2"><type>C</type></wpt>
            <wpt lat="50.3" lon="14.3"><type>H</type></wpt>
            <trk><extensions><osmand:color>#00ff00</osmand:color></extensions><trkseg><trkpt lat="50" lon="14"/><trkpt lat="50.5" lon="14.5"/></trkseg></trk>
            <extensions><osmand:points_groups>
              <group name="A" color="#0000ff"/><group name="H" hidden="true"/>
            </osmand:points_groups></extensions>
            </gpx>""".trimIndent()
        val f = File(dir, "s.ftidx")
        val stats = LayerIndexBuilder.build(xml.byteInputStream(), xml.length.toLong(), f)
        assertThat(stats.points).isEqualTo(3)
        assertThat(stats.segments).isEqualTo(1)
        val idx = LayerIndex.open(f)!!
        val byName = (0 until 3).associate { idx.label(it)!!.let { l -> l.lat to it } }
        val a = byName.getValue(50.0)
        assertThat(idx.label(a)!!.name).isEqualTo("Žhavé místo")
        // A long plain description survives up to the record's text cap (v1 clipped it to 1200 bytes).
        assertThat(idx.label(a)!!.record.text).matches("ž+")
        assertThat(idx.label(a)!!.record.text.length).isEqualTo(3000)
        assertThat(idx.palette[idx.colorId(a)]).isEqualTo("#0000ff")      // group colour
        assertThat(idx.palette[idx.colorId(byName.getValue(50.1))]).isEqualTo("#ff0000") // own colour wins
        assertThat(idx.colorId(byName.getValue(50.2))).isEqualTo(0)       // uncoloured
        assertThat(idx.lines(14.0, 50.0, 14.5, 50.5, 5.0).single().colorId.let { idx.palette[it] }).isEqualTo("#00ff00")
    }

    @Test fun readerStreamsWithoutRetainingGeometry() {
        val gpx = File(dir, "l.gpx")
        SyntheticGpx.write(gpx, SyntheticGpx.Spec(waypoints = 500, tracks = 1, trackPoints = 300))
        val r = gpx.inputStream().use { GpxReader.readForMap(it) }
        assertThat(r.layer.waypoints).hasSize(500)
        val idx = File(dir, "l.ftidx")
        val stats = gpx.inputStream().use { LayerIndexBuilder.build(it, gpx.length(), idx) }
        assertThat(stats.points).isEqualTo(500)
        assertThat(stats.pathPoints).isEqualTo(300)
    }
}
