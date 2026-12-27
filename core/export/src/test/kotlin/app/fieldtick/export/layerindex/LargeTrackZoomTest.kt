package app.fieldtick.export.layerindex

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File
import java.util.Random
import kotlin.math.cos
import kotlin.math.sin

/**
 * A 20 000-point track (a surveyed layer that fits in memory but janks the map when every vertex is drawn) and a 200 000-point
 * one: the index serves a zoom-dependent Douglas-Peucker simplification, so a zoomed-out view draws a few hundred vertices.
 * Prints the build time and the vertex count per zoom (`LARGETRACK ...`).
 */
class LargeTrackZoomTest {
    /** A smooth random walk, about 1.5 m per vertex with 0.4 m of GNSS jitter, as a single track segment. */
    private fun writeTrack(file: File, points: Int) {
        val rnd = Random(7)
        var lat = 48.45
        var lon = 18.91
        var heading = 0.0
        file.bufferedWriter().use { w ->
            w.write("<?xml version=\"1.0\"?><gpx version=\"1.1\" creator=\"t\" xmlns=\"http://www.topografix.com/GPX/1/1\"><trk><name>walk</name><trkseg>\n")
            repeat(points) {
                heading += rnd.nextGaussian() * 0.05
                lat += cos(heading) * 1.5 / 111_320.0 + rnd.nextGaussian() * 0.4 / 111_320.0
                lon += sin(heading) * 1.5 / 73_000.0 + rnd.nextGaussian() * 0.4 / 73_000.0
                w.write("<trkpt lat=\"%.7f\" lon=\"%.7f\"/>\n".format(java.util.Locale.ROOT, lat, lon))
            }
            w.write("</trkseg></trk></gpx>\n")
        }
    }

    private fun run(points: Int) {
        val dir = File(System.getProperty("java.io.tmpdir"), "ft-largetrack-${System.nanoTime()}").also { it.mkdirs() }
        try {
            val gpx = File(dir, "t.gpx")
            writeTrack(gpx, points)
            val idx = File(dir, "t.ftidx")
            val t0 = System.nanoTime()
            gpx.inputStream().buffered().use { LayerIndexBuilder.build(it, gpx.length(), idx) }
            val buildMs = (System.nanoTime() - t0) / 1_000_000
            val index = LayerIndex.open(idx)!!
            val counts = LinkedHashMap<Int, Int>()
            val ms = LinkedHashMap<Int, Double>()
            for (zoom in listOf(8, 10, 12, 14, 16, 18, 20)) {
                val s = System.nanoTime()
                val lines = index.lines(18.0, 48.0, 19.8, 49.5, zoom.toDouble())
                ms[zoom] = (System.nanoTime() - s) / 1e6
                counts[zoom] = lines.sumOf { it.coords.size / 2 }
            }
            println("LARGETRACK points=$points build=${buildMs}ms vertices per zoom=$counts query ms=${ms.mapValues { "%.1f".format(it.value) }}")
            index.close()
            // Zoomed out: a handful of vertices, never the whole track; zoomed in the detail comes back; never more than the draw budget.
            assertThat(counts.getValue(8)).isLessThan(points / 20)
            assertThat(counts.getValue(10)).isAtMost(counts.getValue(14))
            assertThat(counts.getValue(14)).isAtMost(counts.getValue(18))
            for (c in counts.values) assertThat(c).isAtMost(LayerIndex.DEFAULT_LINE_POINTS)
            // A pan frame costs milliseconds, not the 1.3 s per frame of drawing every vertex.
            assertThat(ms.getValue(12)).isLessThan(250.0)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun twentyThousandPoints() = run(20_000)

    @Test fun twoHundredThousandPoints() = run(200_000)
}
