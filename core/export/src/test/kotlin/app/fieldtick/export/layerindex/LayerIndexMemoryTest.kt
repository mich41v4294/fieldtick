package app.fieldtick.export.layerindex

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

/**
 * The heap budget of the big-layer pipeline: a 1.06M-waypoint GPX (about 108 MiB, like the real geology export the
 * feature targets) is indexed, opened and queried in a deliberately small heap (task `gpxMemoryTest`, 128 MiB, and
 * `layerIndexMemoryTest`, 64 MiB). Building keeps about 24 bytes per point on the heap; queries read the mmap.
 */
class LayerIndexMemoryTest {
    @Test
    fun millionWaypointLayerIsIndexedAndQueriedInConstrainedHeap() {
        val dir = File(System.getProperty("java.io.tmpdir"), "ft-layerindex-mem-${System.nanoTime()}").also { it.mkdirs() }
        try {
            val gpx = File(dir, "big.gpx")
            SyntheticGpx.write(gpx, SyntheticGpx.Spec(waypoints = 1_060_000, tracks = 1, trackPoints = 200_000))
            val target = File(dir, "big.ftidx")
            val stats = gpx.inputStream().buffered(256 * 1024).use { LayerIndexBuilder.build(it, gpx.length(), target) }
            assertThat(stats.points).isEqualTo(1_060_000)
            gpx.delete()
            val index = LayerIndex.open(target)!!
            val world = index.query(-180.0, -90.0, 180.0, 90.0, 2.0)
            assertThat(world.clustered).isTrue()
            assertThat(world.hits.sumOf { it.count }).isEqualTo(1_060_000)
            val city = index.query(13.0, 49.5, 14.0, 50.5, 12.0)
            assertThat(city.hits.size).isAtMost(LayerIndex.DEFAULT_BUDGET * 4)
            assertThat(index.lines(10.0, 44.0, 16.0, 52.0, 8.0).sumOf { it.coords.size / 2 }).isAtMost(LayerIndex.DEFAULT_LINE_POINTS)
        } finally {
            dir.deleteRecursively()
        }
    }
}
