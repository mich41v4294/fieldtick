package app.fieldtick.export.layerindex

import com.google.common.truth.Truth.assertThat
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Random
import java.util.concurrent.atomic.AtomicLong

/**
 * Big-layer pipeline benchmark on a synthetic 1.06M-waypoint GPX (`-Pfieldtick.gpxBenchmark=true`,
 * task `:core:export:gpxBenchmark`; `-Pfieldtick.gpxBenchmarkPoints=N` changes the point count). Prints the numbers the
 * docs quote: file size, index build time, peak sampled heap during the build, index size, open time, viewport
 * query latency per zoom and the heap held by an open index (about zero: the file is memory-mapped).
 */
class LayerIndexBenchmarkTest {
    private fun usedMb(): Double { val r = Runtime.getRuntime(); return (r.totalMemory() - r.freeMemory()) / 1048576.0 }

    @Test
    fun benchmarkMillionWaypointIndex() {
        assumeTrue("run with -Pfieldtick.gpxBenchmark=true", System.getProperty("fieldtick.gpxBenchmark") == "true")
        val n = System.getProperty("fieldtick.gpxBenchmarkPoints")?.toIntOrNull()?.takeIf { it >= 100_000 } ?: 1_060_000
        val dir = File(System.getProperty("java.io.tmpdir"), "ft-layerindex-bench-${System.nanoTime()}").also { it.mkdirs() }
        try {
            val gpx = File(dir, "bench.gpx")
            var t = System.nanoTime()
            SyntheticGpx.write(gpx, SyntheticGpx.Spec(waypoints = n, tracks = 2, trackPoints = 150_000))
            println("LAYERINDEX generate: ${(System.nanoTime() - t) / 1_000_000} ms, gpx=${"%.1f".format(gpx.length() / 1048576.0)} MiB, waypoints=$n")
            val target = File(dir, "bench.ftidx")

            repeat(1) { System.gc() }
            val baseline = usedMb()
            val peak = AtomicLong(0)
            val sampler = Thread {
                while (!Thread.currentThread().isInterrupted) {
                    peak.accumulateAndGet((usedMb() * 100).toLong(), ::maxOf)
                    try { Thread.sleep(10) } catch (e: InterruptedException) { return@Thread }
                }
            }.also { it.isDaemon = true; it.start() }
            t = System.nanoTime()
            val stats = gpx.inputStream().buffered(256 * 1024).use { LayerIndexBuilder.build(it, gpx.length(), target) }
            val buildMs = (System.nanoTime() - t) / 1_000_000
            sampler.interrupt()
            println(
                "LAYERINDEX build: $buildMs ms (${"%.1f".format(gpx.length() / 1048576.0 / (buildMs / 1000.0))} MiB/s), " +
                    "peak sampled heap +${"%.1f".format(peak.get() / 100.0 - baseline)} MiB over baseline (includes uncollected garbage), " +
                    "index=${"%.1f".format(target.length() / 1048576.0)} MiB, cluster levels=${stats.clusterLevels}, path points=${stats.pathPoints}",
            )
            assertThat(stats.points).isEqualTo(n)

            System.gc()
            val before = usedMb()
            t = System.nanoTime()
            val index = LayerIndex.open(target)!!
            println("LAYERINDEX open: ${(System.nanoTime() - t) / 1_000_000} ms")

            val rnd = Random(42)
            println("LAYERINDEX query (360x? viewport of a 1080x2400 screen, 200 random viewports around data per zoom; ms = median / p95 / max, hits):")
            for (zoom in listOf(3, 5, 7, 9, 11, 13, 15, 17)) {
                val spanLon = 1080.0 / 512.0 * 360.0 / Math.pow(2.0, zoom.toDouble())
                val spanLat = spanLon * 2400.0 / 1080.0 * 0.65
                val times = ArrayList<Double>()
                var hits = 0
                repeat(200) {
                    val cLat = 35 + rnd.nextDouble() * 35
                    val cLon = -10 + rnd.nextDouble() * 50
                    val s = System.nanoTime()
                    val r = index.query(cLon - spanLon * 0.75, cLat - spanLat * 0.75, cLon + spanLon * 0.75, cLat + spanLat * 0.75, zoom.toDouble())
                    val l = index.lines(cLon - spanLon * 0.75, cLat - spanLat * 0.75, cLon + spanLon * 0.75, cLat + spanLat * 0.75, zoom.toDouble())
                    times += (System.nanoTime() - s) / 1e6
                    hits += r.hits.size + l.sumOf { it.coords.size / 2 }
                }
                times.sort()
                println("LAYERINDEX   z$zoom: ${"%.3f".format(times[100])} / ${"%.3f".format(times[190])} / ${"%.3f".format(times.last())}  avg hits=${hits / 200}")
            }
            System.gc()
            println("LAYERINDEX heap held by an open index + query results: ${"%.1f".format(usedMb() - before)} MiB")
            index.close()
        } finally {
            dir.deleteRecursively()
        }
    }
}
