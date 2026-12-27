package app.fieldtick.ui.map

import app.fieldtick.data.db.CustomMapLayerInfo
import app.fieldtick.export.GpxReader
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.junit.rules.TemporaryFolder

@RunWith(RobolectricTestRunner::class)
class CustomLayerLoaderTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun info(id: Long, name: String, file: String, visible: Boolean = true, hash: String = "h$id") =
        CustomMapLayerInfo(id, hash, name, "", file, 10, id, visible)

    private fun gpx(name: String) = "<gpx version=\"1.1\" creator=\"t\"><metadata><name>$name</name></metadata><wpt lat=\"49\" lon=\"14\"/></gpx>"

    @Test
    fun oneBrokenLayerDoesNotBreakTheOthersAndIsReportedByName() = runBlocking<Unit> {
        File(tmp.root, "a.gpx").writeText(gpx("Alpha"))
        File(tmp.root, "bad.gpx").writeText("<gpx version=\"1.1\"><wpt lat=\"1\"")
        val loader = CustomLayerLoader({ File(tmp.root, it.fileName) }, dispatcher = Dispatchers.Unconfined)
        val set = loader.load(
            listOf(info(1, "Alpha", "a.gpx"), info(2, "Broken", "bad.gpx"), info(3, "Missing", "nope.gpx"), info(4, "NoFile", "")),
        )
        assertThat(set.layers.map { it.name }).containsExactly("Alpha")
        assertThat(set.failedNames).containsExactly("Broken", "Missing", "NoFile").inOrder()
    }

    @Test
    fun parsedLayersAreCachedAndHiddenOnesAreNotLoaded() = runBlocking<Unit> {
        File(tmp.root, "a.gpx").writeText(gpx("Alpha"))
        File(tmp.root, "b.gpx").writeText(gpx("Beta"))
        val parses = AtomicInteger()
        val loader = CustomLayerLoader(
            { File(tmp.root, it.fileName) },
            parse = { parses.incrementAndGet(); GpxReader.readForMap(it).layer },
            dispatcher = Dispatchers.Unconfined,
        )
        val a = info(1, "Alpha", "a.gpx")
        val b = info(2, "Beta", "b.gpx", visible = false)
        val first = loader.load(listOf(a, b))
        assertThat(parses.get()).isEqualTo(1)
        val second = loader.load(listOf(a, b.copy(visible = true)))
        assertThat(parses.get()).isEqualTo(2)
        assertThat(second.layers.first()).isSameInstanceAs(first.layers.single())
        // Same id but new content: reparsed.
        loader.load(listOf(a.copy(contentHash = "other"), b))
        assertThat(parses.get()).isEqualTo(3)
        // Hidden layers are dropped and nothing is parsed for them.
        assertThat(loader.load(listOf(a.copy(visible = false), b.copy(visible = false))).layers).isEmpty()
        assertThat(parses.get()).isEqualTo(3)
    }

    @Test
    fun outOfMemoryWhileParsingIsAFailedLayerNotACrash() = runBlocking<Unit> {
        File(tmp.root, "a.gpx").writeText(gpx("Alpha"))
        val loader = CustomLayerLoader({ File(tmp.root, it.fileName) }, parse = { throw OutOfMemoryError("test") }, dispatcher = Dispatchers.Unconfined)
        val set = loader.load(listOf(info(1, "Huge", "a.gpx")))
        assertThat(set.layers).isEmpty()
        assertThat(set.failedNames).containsExactly("Huge")
    }

    private fun bigGpx(n: Int, ring: Boolean = false) = buildString {
        append("<gpx version=\"1.1\" creator=\"t\" xmlns=\"http://www.topografix.com/GPX/1/1\"><metadata><name>Big</name></metadata>")
        for (i in 0 until n) append("<wpt lat=\"${49 + i * 0.0001}\" lon=\"${14 + i * 0.0001}\"><name>P$i</name><desc>d$i</desc></wpt>")
        if (ring) append("<trk><trkseg><trkpt lat=\"50\" lon=\"14\"/><trkpt lat=\"50\" lon=\"14.01\"/><trkpt lat=\"50.01\" lon=\"14.01\"/><trkpt lat=\"50\" lon=\"14\"/></trkseg></trk>")
        append("</gpx>")
    }

    @Test
    fun bigLayerIsIndexedOnFirstDisplayWithoutAnyPointLimitAndReusedLater() = runBlocking<Unit> {
        val gpxFile = File(tmp.root, "big.gpx").apply { writeText(bigGpx(3000)) }
        val indexDir = File(tmp.root, "ix")
        val big = info(1, "Big", "big.gpx").copy(sizeBytes = gpxFile.length())
        val updates = ArrayList<CustomLayerSet>()
        val loader = CustomLayerLoader({ File(tmp.root, it.fileName) }, dispatcher = Dispatchers.Default, indexDir = indexDir, bigLayerBytes = 1000)
        loader.loadProgressive(listOf(big)) { updates += it }
        // Early update: nothing drawable yet, the layer is listed as being indexed; final update: served from the index.
        assertThat(updates.first().indexing.map { it.name }).containsExactly("Big")
        val final = updates.last()
        assertThat(final.indexing).isEmpty()
        assertThat(final.failedNames).isEmpty()
        assertThat(final.layers).isEmpty()
        val index = final.indexed.single().index
        assertThat(index.pointCount).isEqualTo(3000)
        assertThat(index.label(0)!!.name).startsWith("P")
        val built = indexDir.listFiles()!!.single { it.name.endsWith(".ftidx") }
        val stamp = built.lastModified()
        // A fresh loader (next app start) maps the existing file instead of rebuilding it.
        Thread.sleep(20)
        val again = CustomLayerLoader({ File(tmp.root, it.fileName) }, dispatcher = Dispatchers.Default, indexDir = indexDir, bigLayerBytes = 1000).load(listOf(big))
        assertThat(again.indexed.single().index.pointCount).isEqualTo(3000)
        assertThat(built.lastModified()).isEqualTo(stamp)
    }

    @Test
    fun smallFileOverThePointBudgetFallsBackToTheIndexInsteadOfBeingRefused() = runBlocking<Unit> {
        File(tmp.root, "dense.gpx").writeText(bigGpx(50))
        val loader = CustomLayerLoader(
            { File(tmp.root, it.fileName) },
            parse = { GpxReader.readForMap(it, maxPoints = 10).layer },
            dispatcher = Dispatchers.Default,
            indexDir = File(tmp.root, "ix"),
        )
        val set = loader.load(listOf(info(1, "Dense", "dense.gpx")))
        assertThat(set.failedNames).isEmpty()
        assertThat(set.indexed.single().index.pointCount).isEqualTo(50)
    }

    @Test
    fun realErrorsOfBigLayersAreStillReportedAndStaleIndexesAreSwept() = runBlocking<Unit> {
        val indexDir = File(tmp.root, "ix").apply { mkdirs() }
        File(indexDir, "ix-old-1-a1-v1.ftidx").writeText("stale")
        File(tmp.root, "bad.gpx").writeText("<gpx version=\"1.1\"><wpt lat=\"1\"")
        val loader = CustomLayerLoader({ File(tmp.root, it.fileName) }, dispatcher = Dispatchers.Default, indexDir = indexDir, bigLayerBytes = 5)
        val set = loader.load(listOf(info(1, "Broken", "bad.gpx"), info(2, "Missing", "nope.gpx")))
        assertThat(set.failedNames).containsExactly("Broken", "Missing")
        assertThat(set.indexed).isEmpty()
        assertThat(indexDir.listFiles()!!.map { it.name }).doesNotContain("ix-old-1-a1-v1.ftidx")
    }

    @Test
    fun theAreaChoiceDecidesWhetherClosedRingsDrawAndRebuildsTheLayer() = runBlocking<Unit> {
        File(tmp.root, "r.gpx").writeText(bigGpx(5, ring = true))
        var areas = true
        val loader = CustomLayerLoader({ File(tmp.root, it.fileName) }, dispatcher = Dispatchers.Default, importAreasOf = { areas })
        val a = info(1, "R", "r.gpx")
        assertThat(loader.load(listOf(a)).layers.single().areas).hasSize(1)
        areas = false
        val off = loader.load(listOf(a)).layers.single()
        assertThat(off.areas).isEmpty()
        assertThat(off.tracks).isEmpty()
    }

    @Test
    fun areaCountsAndLayerIdsAreReportedForSmallAndIndexedLayers() = runBlocking<Unit> {
        File(tmp.root, "r.gpx").writeText(bigGpx(5, ring = true))
        var areas = true
        val dir = File(tmp.root, "ix").apply { mkdirs() }
        val loader = CustomLayerLoader(
            { File(tmp.root, it.fileName) }, dispatcher = Dispatchers.Default, indexDir = dir,
            importAreasOf = { areas },
        )
        val small = info(1, "R", "r.gpx")
        val set = loader.load(listOf(small))
        assertThat(set.areaCounts[1]).isEqualTo(LoadedAreas(1, true))
        assertThat(set.layers.single().sourceId).isEqualTo(1)
        areas = false
        assertThat(loader.load(listOf(small)).areaCounts[1]).isEqualTo(LoadedAreas(0, false))

        // Same through an on-disk index (size limit 0 forces it).
        val indexedLoader = CustomLayerLoader(
            { File(tmp.root, it.fileName) }, dispatcher = Dispatchers.Default, indexDir = dir, bigLayerBytes = 0,
            importAreasOf = { areas },
        )
        val big = info(2, "R2", "r.gpx", hash = "other")
        areas = true
        assertThat(indexedLoader.load(listOf(big)).areaCounts[2]).isEqualTo(LoadedAreas(1, true))
        areas = false
        assertThat(indexedLoader.load(listOf(big)).areaCounts[2]).isEqualTo(LoadedAreas(0, false))
    }
}
