package app.fieldtick.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CustomMapLayerTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), FieldTickDatabase::class.java)

    @Test
    fun migrationCreatesLayerTableAndRepositoryDeduplicatesOriginalXml() {
        helper.createDatabase(DB, 4).close()
        helper.runMigrationsAndValidate(DB, 5, true, *FieldTickDatabase.MIGRATIONS).close()
        val room = openRoom()
        try {
            runBlocking {
                val repository = CustomMapLayerRepository(room, Dispatchers.IO)
                val xml = "<gpx version=\"1.1\" creator=\"test\"><wpt lat=\"49\" lon=\"14\"/></gpx>".toByteArray()
                val row = CustomMapLayerRecord(contentHash = "abc", name = "Layer", xml = xml, createdAtWallMs = 1)
                val id = repository.import(row)
                assertThat(repository.import(row.copy(name = "Duplicate"))).isEqualTo(id)
                assertThat(repository.all()).hasSize(1)
                val stored = repository.findByHash("abc")!!
                assertThat(stored.name).isEqualTo("Layer")
                assertThat(stored.xml.contentEquals(xml)).isTrue()
                val duplicateId = repository.import(row.copy(name = "Duplicate"), allowDuplicate = true)
                assertThat(duplicateId).isNotEqualTo(id)
                assertThat(repository.all()).hasSize(2)
            }
        } finally {
            room.close()
        }
    }

    private fun openRoom(): FieldTickDatabase {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return androidx.room.Room.databaseBuilder(context, FieldTickDatabase::class.java, DB)
            .addMigrations(*FieldTickDatabase.MIGRATIONS).allowMainThreadQueries().build()
    }

    private companion object {
        const val DB = "custom-map-layer-test.db"
    }
}
