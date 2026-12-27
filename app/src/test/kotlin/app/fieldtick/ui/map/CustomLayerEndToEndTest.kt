package app.fieldtick.ui.map

import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.FieldTickData
import app.fieldtick.data.db.CustomMapLayerRecord
import app.fieldtick.export.GpxReader
import app.fieldtick.map.CustomMapGeoJson
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Import -> store -> re-read for the map, through the real repository, Room and files (Robolectric), for an
 * OsmAnd-style GPX: waypoints with long HTML descriptions, per-point `osmand:*` extensions, Czech names.
 * When env `FIELDTICK_REAL_GPX` names files, the first one that fits the cap is run through the same path too.
 */
@RunWith(RobolectricTestRunner::class)
class CustomLayerEndToEndTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun osmAnd(points: Int): File = File(tmp.root, "osmand.gpx").also { f ->
        f.bufferedWriter().use { w ->
            w.write("<?xml version='1.0' encoding='utf-8'?>\n<gpx version=\"1.1\" creator=\"OsmAnd\" xmlns=\"http://www.topografix.com/GPX/1/1\" xmlns:osmand=\"https://osmand.net\">")
            w.write("<metadata><name>Důlní díla</name></metadata>")
            repeat(points) { i ->
                w.write("<wpt lat=\"${49 + i / 100000.0}\" lon=\"${15 + i / 100000.0}\"><extensions><osmand:icon>tunnel</osmand:icon><osmand:color>#ff0000</osmand:color></extensions>")
                w.write("<name>Štola č. $i</name><desc>&lt;b&gt;druh:&lt;/b&gt; Štola&lt;br/&gt;${"x".repeat(900)}</desc><sym>mine</sym></wpt>")
            }
            w.write("</gpx>")
        }
    }

    private fun sha(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }

    private fun roundTrip(source: File, expectedPoints: Int?) = runBlocking<Unit> {
        val data = FieldTickData.get(ApplicationProvider.getApplicationContext())
        val repo = data.mapLayers
        val hash = sha(source)
        val id = repo.import(CustomMapLayerRecord(contentHash = hash, name = "L", sourceLabel = source.name, createdAtWallMs = 1), source, allowDuplicate = true)
        try {
            val info = repo.all().first { it.id == id }
            assertThat(info.sizeBytes).isEqualTo(source.length())
            val stored = repo.fileOf(info)!!
            assertThat(stored.parentFile).isEqualTo(repo.layersDir)
            assertThat(sha(stored)).isEqualTo(hash) // byte-identical: nothing lost
            val set = CustomLayerLoader(repo::fileOf, dispatcher = Dispatchers.Unconfined).load(listOf(info))
            assertThat(set.failedNames).isEmpty()
            val layer = set.layers.single()
            expectedPoints?.let { assertThat(layer.waypoints).hasSize(it) }
            assertThat(layer.waypoints.size).isEqualTo(GpxReader.scan(source.inputStream()).stats.pointCount)
            val first = layer.waypoints.first()
            assertThat(first.name).isNotEmpty()
            assertThat(first.style.icon).isEqualTo("tunnel")
            val json = CustomMapGeoJson.layers(set.layers)
            assertThat(Regex("\"type\":\"Point\"").findAll(json).count()).isEqualTo(layer.waypoints.size)
            assertThat(repo.delete(id)).isTrue()
            assertThat(stored.exists()).isFalse()
        } finally {
            repo.delete(id)
        }
    }

    @Test
    fun osmAndStyleFileSurvivesImportStoreAndMapReload() = roundTrip(osmAnd(2_000), 2_000)

    @Test
    fun realUserFileIfProvided() {
        val real = System.getenv("FIELDTICK_REAL_GPX").orEmpty().split(',').map { File(it.trim()) }
            .firstOrNull { it.isFile && it.length() <= GpxReader.DEFAULT_MAX_BYTES && it.length() < 100L * 1024 * 1024 }
        org.junit.Assume.assumeTrue("FIELDTICK_REAL_GPX not set", real != null)
        roundTrip(real!!, null)
    }
}
