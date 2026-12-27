package app.fieldtick.ui.map

import app.fieldtick.data.db.CustomMapLayerInfo
import app.fieldtick.export.GpxReader
import app.fieldtick.map.CustomMapGeoJson
import java.io.File
import java.io.FileInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Map-layer load benchmark on real files, skipped unless env `FIELDTICK_REAL_GPX=<path>[,<path>...]` is set (keep such files in the gitignored `local-test-data/gpx/`, never in src/)
 * (files are only read, never copied). Measures what the Map tab does per layer: parse the payload file
 * ([CustomLayerLoader], `readForMap`) and build the GeoJSON pushed to MapLibre, against the previous approach
 * (`GpxReader.read`). Median of 5 after 2 warm-ups.
 */
@RunWith(RobolectricTestRunner::class)
class CustomLayerRealBenchmarkTest {
    @Test
    fun benchmarkMapLoad() {
        val paths = System.getenv("FIELDTICK_REAL_GPX").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        assumeTrue("FIELDTICK_REAL_GPX not set", paths.isNotEmpty())
        println("MAPBENCH env: ${System.getProperty("java.vm.name")} ${System.getProperty("java.version")} maxHeap=${Runtime.getRuntime().maxMemory() / (1024 * 1024)} MiB cpus=${Runtime.getRuntime().availableProcessors()}")
        for (path in paths) {
            val file = File(path)
            if (!file.isFile || file.length() > GpxReader.DEFAULT_MAX_BYTES) continue
            // Each file gets a fresh view of the draw budget: ${CustomLayerLoader.MAX_DRAWN_POINTS} points per layer.
            val info = CustomMapLayerInfo(1, "h", "bench", "", file.name, file.length(), 1, true)
            fun median(block: () -> Unit): Double {
                repeat(2) { block() }
                val t = DoubleArray(5) { val s = System.nanoTime(); block(); (System.nanoTime() - s) / 1e6 }
                return t.sorted()[2]
            }
            var jsonChars = 0
            var points = 0
            val after = try {
                median {
                    val set = runBlocking { CustomLayerLoader({ file }, dispatcher = Dispatchers.Unconfined).load(listOf(info)) }
                    points = set.layers.firstOrNull()?.waypoints?.size ?: -1 // -1: refused (over the draw budget) or failed
                    jsonChars = CustomMapGeoJson.layers(set.layers).length
                }
            } catch (e: OutOfMemoryError) { Double.NaN }
            val before = try {
                median {
                    val layer = FileInputStream(file).use { GpxReader.read(it).layer }
                    CustomMapGeoJson.layers(listOf(layer))
                }
            } catch (e: OutOfMemoryError) { Double.NaN }
            println("MAPBENCH ${file.name} %.1f MiB: waypoints=%d geojson=%.1f M chars  BEFORE(read+geojson)=%.0f ms  AFTER(readForMap+geojson; -1 points = refused by the draw budget)=%.0f ms".format(file.length() / 1048576.0, points, jsonChars / 1e6, before, after))
        }
    }
}
