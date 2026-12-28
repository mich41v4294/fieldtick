package app.fieldtick.export.layerindex

import app.fieldtick.export.GpxAreas
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Random

/**
 * Opt-in timing of the big-layer pipeline on real, user-supplied files (never committed; keep them in the gitignored
 * `local-test-data/gpx/`). Run: `gw.sh :core:export:gpxRealBenchmark -Pfieldtick.gpxRealFiles=local-test-data/gpx/a.gpx,...`
 * (paths relative to the repo root are accepted). Prints preview-analysis time, index build time, sampled heap, index
 * size and viewport query time at zoom 6/10/14/17 centred on the data.
 */
class LayerIndexRealFilesTest {
    private fun usedMb(): Double { val r = Runtime.getRuntime(); return (r.totalMemory() - r.freeMemory()) / 1048576.0 }

    @Test fun realFiles() {
        val raw = System.getProperty("fieldtick.gpxRealFiles").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        assumeTrue("no real files configured (-Pfieldtick.gpxRealFiles=...)", raw.isNotEmpty())
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.firstOrNull { File(it, "settings.gradle.kts").isFile } ?: File("").absoluteFile
        for (path in raw) {
            val f = File(path).takeIf { it.isAbsolute } ?: File(root, path)
            if (!f.isFile) { println("REAL skip (missing): ${f.name}"); continue }
            val dir = File(System.getProperty("java.io.tmpdir"), "ft-real-${System.nanoTime()}").also { it.mkdirs() }
            try {
                println("REAL ${f.name}: ${"%.1f".format(f.length() / 1048576.0)} MiB")
                var t = System.nanoTime()
                val a = f.inputStream().buffered(256 * 1024).use { GpxAreas.analyze(it) }
                println("REAL   import preview analysis: ${(System.nanoTime() - t) / 1_000_000} ms; points=${a.result.stats.pointCount} lineSegments=${a.lineSegments} areaSegments=${a.areaSegments} markers=${a.markers}")
                for (areas in listOf(true, false)) {
                    if (!areas && a.areaSegments == 0) continue
                    System.gc()
                    val base = usedMb()
                    var peak = 0.0
                    val sampler = Thread { while (!Thread.currentThread().isInterrupted) { peak = maxOf(peak, usedMb()); try { Thread.sleep(10) } catch (e: InterruptedException) { return@Thread } } }.also { it.isDaemon = true; it.start() }
                    val target = File(dir, "x-$areas.ftidx")
                    t = System.nanoTime()
                    val st = f.inputStream().buffered(256 * 1024).use { LayerIndexBuilder.build(it, f.length(), target, importAreas = areas) }
                    val ms = (System.nanoTime() - t) / 1_000_000
                    sampler.interrupt()
                    println("REAL   index build (areas=$areas): $ms ms, peak sampled heap +${"%.0f".format(peak - base)} MiB (incl. garbage), index ${"%.1f".format(target.length() / 1048576.0)} MiB, points=${st.points} segments=${st.segments} areas=${st.areas} levels=${st.clusterLevels}")
                    val idx = LayerIndex.open(target)!!
                    val b = idx.bounds ?: continue
                    val rnd = Random(1)
                    for (zoom in listOf(6, 10, 14, 17)) {
                        val spanLon = 1080.0 / 512.0 * 360.0 / Math.pow(2.0, zoom.toDouble()) * 1.5
                        val spanLat = spanLon * 1.3
                        val times = ArrayList<Double>(); var hits = 0; var linePts = 0
                        repeat(100) {
                            // Random viewport centred on a random indexed point so deep zooms hit data.
                            val id = rnd.nextInt(idx.pointCount.coerceAtLeast(1))
                            val cLat = if (idx.pointCount > 0) idx.latitude(id) else (b.minLat + b.maxLat) / 2
                            val cLon = if (idx.pointCount > 0) idx.longitude(id) else (b.minLon + b.maxLon) / 2
                            val s = System.nanoTime()
                            val q = idx.query(cLon - spanLon / 2, cLat - spanLat / 2, cLon + spanLon / 2, cLat + spanLat / 2, zoom.toDouble())
                            val l = idx.lines(cLon - spanLon / 2, cLat - spanLat / 2, cLon + spanLon / 2, cLat + spanLat / 2, zoom.toDouble())
                            times += (System.nanoTime() - s) / 1e6
                            hits += q.hits.size; linePts += l.sumOf { it.coords.size / 2 }
                        }
                        times.sort()
                        println("REAL     z$zoom query+lines ms median/p95/max = ${"%.2f".format(times[50])}/${"%.2f".format(times[95])}/${"%.2f".format(times.last())}; avg features=${hits / 100} line vertices=${linePts / 100}")
                    }
                    System.gc()
                    println("REAL   heap with index open: +${"%.1f".format(usedMb() - base)} MiB")
                    printSampleDetails(idx)
                }
            } finally { dir.deleteRecursively() }
        }
    }

    /** What the tap details show for a few points: one with photos, one without, one without a stored name. */
    private fun printSampleDetails(idx: LayerIndex) {
        var t = System.nanoTime()
        var named = 0
        for (i in 0 until idx.pointCount) if (idx.name(i).isNotEmpty()) named++
        println("REAL   name scan of ${idx.pointCount} points: ${(System.nanoTime() - t) / 1_000_000} ms, $named with a name")
        val picks = LinkedHashMap<String, Int>()
        for (i in 0 until idx.pointCount) {
            val r = idx.label(i)?.record ?: continue
            if ("photos" !in picks && r.links.any { it.image }) picks["photos"] = i
            if ("no photos" !in picks && r.links.isEmpty() && r.name.isNotEmpty()) picks["no photos"] = i
            if ("no name" !in picks && r.name.isEmpty()) picks["no name"] = i
            if (picks.size == 3) break
        }
        for ((what, i) in picks) {
            t = System.nanoTime()
            val d = idx.label(i)!!.record.details()
            val us = (System.nanoTime() - t) / 1000
            println("REAL   sample ($what, read+details $us µs): title='${d.title}' at ${"%.5f".format(idx.latitude(i))}, ${"%.5f".format(idx.longitude(i))}")
            d.fields.forEach { println("REAL       ${it.label}: ${it.value}") }
            if (d.text.isNotEmpty()) println("REAL       text: ${d.text}")
            d.links.take(4).forEach { println("REAL       ${if (it.image) "photo" else "link"} '${it.label}' -> ${it.url}") }
            if (d.links.size > 4) println("REAL       … ${d.links.size} links in all")
        }
    }
}
