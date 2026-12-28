package app.fieldtick.ui.map

import app.fieldtick.data.db.CustomMapLayerInfo
import app.fieldtick.export.layerindex.LayerIndexBuilder
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression (CI flake, then fix): a big layer whose index build finished while the first (all "indexing") set was being
 * published was never published again, so the last emitted set kept listing it as indexing. The test makes that window
 * deterministic: the consumer of the first set does not return until the build has finished.
 */
@RunWith(RobolectricTestRunner::class)
class CustomLayerLoaderPublishRaceTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun bigGpx(n: Int) = buildString {
        append("<gpx version=\"1.1\" creator=\"t\" xmlns=\"http://www.topografix.com/GPX/1/1\"><metadata><name>Big</name></metadata>")
        for (i in 0 until n) append("<wpt lat=\"${49 + i * 0.0001}\" lon=\"${14 + i * 0.0001}\"><name>P$i</name><desc>d$i</desc></wpt>")
        append("</gpx>")
    }

    @Test fun anIndexFinishedWhileTheFirstSetIsPublishedIsPublishedAgain() = runBlocking<Unit> {
        val gpxFile = File(tmp.root, "big.gpx").apply { writeText(bigGpx(30_000)) }
        val indexDir = File(tmp.root, "ix")
        val big = CustomMapLayerInfo(1, "h1", "Big", "", "big.gpx", gpxFile.length(), 1, true)
        val loader = CustomLayerLoader({ File(tmp.root, it.fileName) }, dispatcher = Dispatchers.Default, indexDir = indexDir, bigLayerBytes = 1000)
        val updates = ArrayList<CustomLayerSet>()
        loader.loadProgressive(listOf(big)) { set ->
            updates += set
            if (updates.size == 1) {
                // Hold the first publication until the build has completed on its own.
                withTimeout(60_000) {
                    while (indexDir.listFiles().orEmpty().none { it.name.endsWith(".ftidx") && LayerIndexBuilder.isCurrent(it, gpxFile.length()) }) delay(10)
                }
                delay(500) // let the build job itself complete after it wrote the file
            }
        }
        assertThat(updates.first().indexing.map { it.name }).containsExactly("Big")
        val last = updates.last()
        assertThat(last.indexing).isEmpty()
        assertThat(last.failedNames).isEmpty()
        assertThat(last.indexed.single().index.pointCount).isEqualTo(30_000)
        last.indexed.forEach { it.index.close() }
    }
}
