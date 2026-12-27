package app.fieldtick.export

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * Benchmark on real, user-supplied GPX files (never committed, never copied into the repo). Gated behind
 * `-Pfieldtick.gpxRealFiles=<path>[,<path>...]` (task `:core:export:gpxRealBenchmark`); skipped when absent.
 *
 * Per file (2 warm-ups, median of 5 measured runs) it times the stages of the import path and of the map-layer
 * load path, "before" next to "after":
 *  - import: staging copy+SHA-256, threat scan, preview [GpxReader.scan], then **before** `readBytes` (the BLOB
 *    allocation) vs **after** a streamed file-to-file copy into app storage;
 *  - map load: **before** [GpxReader.read] (every field, extension XML rebuilt) vs **after**
 *    [GpxReader.readForMap], plus the heap that stays retained by the parsed layer.
 * Files above the cap only check that they are rejected cleanly (and how fast).
 */
class GpxRealFileBenchmarkTest {
    @Test
    fun benchmarkRealFiles() {
        val paths = System.getProperty("fieldtick.gpxRealFiles").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        assumeTrue("no real files configured (-Pfieldtick.gpxRealFiles=...)", paths.isNotEmpty())
        val rt = Runtime.getRuntime()
        println("REALBENCH env: ${System.getProperty("java.vm.name")} ${System.getProperty("java.version")} maxHeap=${rt.maxMemory() / (1024 * 1024)} MiB cpus=${rt.availableProcessors()} os=${System.getProperty("os.name")} ${System.getProperty("os.arch")}")
        for (path in paths) {
            val src = File(path)
            if (!src.isFile) { println("REALBENCH skip (missing): $path"); continue }
            val mib = src.length() / (1024.0 * 1024.0)
            if (src.length() > GpxReader.DEFAULT_MAX_BYTES) {
                val t = System.nanoTime()
                val outcome = try {
                    FileInputStream(src).use { GpxReader.scan(it, GpxReader.DEFAULT_MAX_BYTES) }
                    "ACCEPTED (unexpected)"
                } catch (e: ExportFormatException) {
                    "rejected cleanly: ${e.message}"
                }
                println("REALBENCH ${src.name} %.1f MiB (> cap %d bytes): $outcome in %.0f ms (the importer rejects on size before reading)".format(mib, GpxReader.DEFAULT_MAX_BYTES, (System.nanoTime() - t) / 1e6))
                continue
            }
            val dir = File(System.getProperty("java.io.tmpdir"), "fieldtick-real-bench-${System.nanoTime()}").apply { mkdirs() }
            try {
                val stages = listOf("copy+sha", "threat", "preview(scan)", "BEFORE blob readBytes", "AFTER file copy", "BEFORE map read()", "AFTER map readForMap")
                val runs = ArrayList<DoubleArray>()
                var points = 0
                repeat(WARMUP + RUNS) { i ->
                    val r = DoubleArray(stages.size) { Double.NaN }
                    val staged = File(dir, "staged.gpx")
                    r[0] = time { stage(src, staged) }
                    r[1] = time { FileInputStream(staged).buffered().use { XmlSecurity.containsDoctypeOrEntity(it, GpxReader.DEFAULT_MAX_BYTES, "XML") } }
                    r[2] = time { points = FileInputStream(staged).use { GpxReader.scan(it, GpxReader.DEFAULT_MAX_BYTES).stats.pointCount } }
                    r[3] = time { check(staged.readBytes().size.toLong() == src.length()) }
                    val stored = File(dir, "stored.gpx")
                    r[4] = time { staged.inputStream().use { input -> stored.outputStream().use { input.copyTo(it, 256 * 1024) } } }
                    stored.delete()
                    r[5] = try { time { check(FileInputStream(staged).use { GpxReader.read(it, GpxReader.DEFAULT_MAX_BYTES).layer.totalPointCount } == points) } }
                    catch (_: OutOfMemoryError) { Double.NaN }
                    r[6] = time { check(FileInputStream(staged).use { GpxReader.readForMap(it, GpxReader.DEFAULT_MAX_BYTES).layer.totalPointCount } == points) }
                    staged.delete()
                    if (i >= WARMUP) runs += r
                }
                fun med(i: Int): Double {
                    val v = runs.map { it[i] }.filter { !it.isNaN() }.sorted()
                    return if (v.size < runs.size) Double.NaN else v[v.size / 2]
                }
                val sb = StringBuilder("REALBENCH ${src.name} %.1f MiB, %d points, median of %d runs:".format(mib, points, RUNS))
                stages.forEachIndexed { i, n -> sb.append("  $n=%.0f ms".format(med(i))) }
                println(sb)
                println("REALBENCH ${src.name} retained heap after parse: read()=${retained { GpxReader.read(FileInputStream(src), GpxReader.DEFAULT_MAX_BYTES) }} readForMap()=${retained { GpxReader.readForMap(FileInputStream(src), GpxReader.DEFAULT_MAX_BYTES) }}")
            } finally {
                dir.deleteRecursively()
            }
        }
    }

    private fun stage(src: File, dst: File) {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(src).use { input ->
            FileOutputStream(dst).use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                    out.write(buf, 0, n)
                }
            }
        }
    }

    private inline fun time(block: () -> Unit): Double {
        val t = System.nanoTime()
        block()
        return (System.nanoTime() - t) / 1e6
    }

    /** Heap kept alive by the parse result (after GC), in MiB; "OOM" if it does not fit. */
    private fun retained(parse: () -> GpxReader.Result): String {
        val rt = Runtime.getRuntime()
        fun used(): Long { repeat(3) { System.gc() }; return rt.totalMemory() - rt.freeMemory() }
        return try {
            val before = used()
            val result = parse()
            val after = used()
            check(result.layer.totalPointCount >= 0)
            "%.0f MiB".format((after - before) / (1024.0 * 1024.0))
        } catch (_: OutOfMemoryError) {
            "OOM"
        }
    }

    private companion object {
        const val WARMUP = 2
        const val RUNS = 5
    }
}
