package app.fieldtick.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CustomMapLayerTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), FieldTickDatabase::class.java)

    @get:Rule
    val tmp = TemporaryFolder()

    private val layersDir: File by lazy { File(tmp.root, "map-layers") }

    @Test
    fun migrationCreatesLayerTableAndRepositoryDeduplicatesOriginalXml() {
        helper.createDatabase(DB, 4).close()
        helper.runMigrationsAndValidate(DB, 6, true, *FieldTickDatabase.migrations(layersDir)).close()
        val room = openRoom()
        try {
            runBlocking {
                val repository = CustomMapLayerRepository(room, Dispatchers.IO, layersDir)
                val xml = "<gpx version=\"1.1\" creator=\"test\"><wpt lat=\"49\" lon=\"14\"/></gpx>".toByteArray()
                val row = CustomMapLayerRecord(contentHash = "abc", name = "Layer", createdAtWallMs = 1)
                val id = repository.import(row, xml)
                assertThat(repository.import(row.copy(name = "Duplicate"), xml)).isEqualTo(id)
                assertThat(repository.all()).hasSize(1)
                assertThat(layersDir.listFiles()!!.filter { it.isFile }).hasSize(1)
                val stored = repository.findByHash("abc")!!
                assertThat(stored.name).isEqualTo("Layer")
                assertThat(stored.sizeBytes).isEqualTo(xml.size.toLong())
                assertThat(repository.fileOf(stored)!!.readBytes().contentEquals(xml)).isTrue()
                assertThat(repository.findIdByHash("abc")).isEqualTo(id)
                assertThat(repository.findIdByHash("missing")).isNull()
                val duplicateId = repository.import(row.copy(name = "Duplicate"), xml, allowDuplicate = true)
                assertThat(duplicateId).isNotEqualTo(id)
                assertThat(repository.all()).hasSize(2)
                assertThat(layersDir.listFiles()!!.filter { it.isFile }).hasSize(2)
            }
        } finally {
            room.close()
        }
    }

    @Test
    fun deleteRemovesTheFileAndOrphansAreSwept() {
        helper.createDatabase(DB, 5).close()
        helper.runMigrationsAndValidate(DB, 6, true, *FieldTickDatabase.migrations(layersDir)).close()
        val room = openRoom()
        try {
            runBlocking {
                val repository = CustomMapLayerRepository(room, Dispatchers.IO, layersDir)
                val id = repository.import(CustomMapLayerRecord(contentHash = "h", name = "L", createdAtWallMs = 1), byteArrayOf(1, 2, 3))
                val file = repository.fileOf(repository.all().single())!!
                assertThat(file.exists()).isTrue()
                val orphan = File(layersDir, "orphan.gpx").apply { writeBytes(byteArrayOf(9)); setLastModified(1_000) }
                val fresh = File(layersDir, "fresh.gpx").apply { writeBytes(byteArrayOf(9)) }
                assertThat(repository.deleteOrphanFiles(minAgeMs = 60_000)).isEqualTo(1)
                assertThat(orphan.exists()).isFalse()
                assertThat(fresh.exists()).isTrue()
                assertThat(file.exists()).isTrue()
                assertThat(repository.delete(id)).isTrue()
                assertThat(file.exists()).isFalse()
                assertThat(repository.all()).isEmpty()
            }
        } finally {
            room.close()
        }
    }

    @Test
    fun migrationMovesLargeBlobsOutOfTheRowWithoutLoadingThemThroughACursor() {
        // 3.5 MiB is above the ~2 MiB CursorWindow, and not a multiple of the 1 MiB migration chunk.
        val big = ByteArray(3 * 1024 * 1024 + 512 * 1024).also { Random(7).nextBytes(it) }
        val small = "<gpx/>".toByteArray()
        val empty = ByteArray(0)
        helper.createDatabase(DB, 5).apply {
            insertLayer(1, "big", big, 30)
            insertLayer(2, "small", small, 20)
            insertLayer(3, "empty", empty, 10)
            close()
        }
        val db = helper.runMigrationsAndValidate(DB, 6, true, *FieldTickDatabase.migrations(layersDir))
        db.query("SELECT id, name, fileName, sizeBytes, visible, legacyXml IS NULL FROM custom_map_layers ORDER BY id").use { c ->
            val byId = HashMap<Long, Triple<String, Long, Boolean>>()
            while (c.moveToNext()) {
                assertThat(c.getInt(4)).isEqualTo(1)
                assertThat(c.getInt(5)).isEqualTo(1)
                byId[c.getLong(0)] = Triple(c.getString(2), c.getLong(3), true)
            }
            assertThat(File(layersDir, byId[1]!!.first).readBytes().contentEquals(big)).isTrue()
            assertThat(byId[1]!!.second).isEqualTo(big.size.toLong())
            assertThat(File(layersDir, byId[2]!!.first).readBytes().contentEquals(small)).isTrue()
            assertThat(File(layersDir, byId[3]!!.first).length()).isEqualTo(0L)
        }
        // The migrated table has no BLOB column left to trip a cursor, and keeps its indices.
        db.query("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'custom_map_layers'").use { c ->
            val names = generateSequence { if (c.moveToNext()) c.getString(0) else null }.toList()
            assertThat(names).containsAtLeast("index_custom_map_layers_contentHash", "index_custom_map_layers_createdAtWallMs")
        }
        assertThat(layersDir.listFiles()!!.none { it.name.endsWith(".part") }).isTrue()
        db.close()
    }

    @Test
    fun rowThatCannotBeMovedIsKeptAndFlaggedNotLost() {
        val bytes = ByteArray(1500) { it.toByte() }
        helper.createDatabase(DB, 5).apply {
            insertLayer(1, "stuck", bytes, 5)
            close()
        }
        // A regular file where the directory should be: every write fails.
        val blocker = File(tmp.root, "blocked").apply { writeText("x") }
        val db = helper.runMigrationsAndValidate(DB, 6, true, *FieldTickDatabase.migrations(File(blocker, "map-layers")))
        db.query("SELECT name, fileName, sizeBytes, legacyXml FROM custom_map_layers").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getString(0)).isEqualTo("stuck")
            assertThat(c.getString(1)).isEmpty()
            assertThat(c.getLong(2)).isEqualTo(bytes.size.toLong())
            assertThat(c.getBlob(3).contentEquals(bytes)).isTrue()
        }
        db.close()
        val room = openRoom()
        try {
            runBlocking {
                val repository = CustomMapLayerRepository(room, Dispatchers.IO, layersDir)
                val layer = repository.all().single()
                assertThat(layer.hasFile).isFalse()
                assertThat(repository.fileOf(layer)).isNull()
            }
        } finally {
            room.close()
        }
    }

    @Test
    fun areaOptionsSurviveEachOtherAndBumpTheVersion() {
        helper.createDatabase(DB, 5).close()
        helper.runMigrationsAndValidate(DB, 6, true, *FieldTickDatabase.migrations(layersDir)).close()
        val room = openRoom()
        try {
            runBlocking {
                val repository = CustomMapLayerRepository(room, Dispatchers.IO, layersDir)
                val id = repository.import(CustomMapLayerRecord(contentHash = "o", name = "Opt", createdAtWallMs = 1), "<gpx/>".toByteArray())
                val info = repository.all().single()
                assertThat(repository.options(info)).isEqualTo(LayerOptions())
                val v0 = repository.optionsVersion.value
                assertThat(repository.setShowAreas(id, false)).isTrue()
                assertThat(repository.setImportAreas(id, false)).isTrue()
                assertThat(repository.options(info)).isEqualTo(LayerOptions(importAreas = false, showAreas = false))
                assertThat(repository.optionsVersion.value).isEqualTo(v0 + 2)
                // Either order, neither key wipes the other.
                assertThat(repository.setImportAreas(id, true)).isTrue()
                assertThat(repository.options(info)).isEqualTo(LayerOptions(importAreas = true, showAreas = false))
                assertThat(repository.setShowAreas(id, true)).isTrue()
                assertThat(repository.options(info)).isEqualTo(LayerOptions())
                assertThat(layersDir.listFiles()!!.none { it.name.endsWith(".opts") || it.name.endsWith(".part") }).isTrue()
                // Files written by the first version of the option stay readable.
                File(layersDir, repository.fileOf(info)!!.name + ".opts").writeText("areas=false\n")
                assertThat(repository.importAreas(info)).isFalse()
                assertThat(repository.showAreas(info)).isTrue()
                assertThat(repository.setImportAreas(9999, false)).isFalse()
            }
        } finally {
            room.close()
        }
    }

    private fun androidx.sqlite.db.SupportSQLiteDatabase.insertLayer(id: Long, name: String, xml: ByteArray, createdAt: Long) {
        execSQL(
            "INSERT INTO custom_map_layers (id, contentHash, name, sourceLabel, xml, createdAtWallMs, visible) VALUES (?, ?, ?, '', ?, ?, 1)",
            arrayOf<Any?>(id, "hash-$id", name, xml, createdAt),
        )
    }

    private fun openRoom(): FieldTickDatabase {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return androidx.room.Room.databaseBuilder(context, FieldTickDatabase::class.java, DB)
            .addMigrations(*FieldTickDatabase.migrations(layersDir)).allowMainThreadQueries().build()
    }

    private companion object {
        const val DB = "custom-map-layer-test.db"
    }
}
