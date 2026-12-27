package app.fieldtick.data.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.fieldtick.data.T0
import app.fieldtick.data.TestGraph
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.db.SchemaSeeder
import app.fieldtick.data.group.GroupDataGuard
import app.fieldtick.data.settings.SettingsRepository
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A backup ZIP written at ANY older schema (database generated from that version's exported schema and filled with
 * rows in every table) stages, restores and migrates in the current app with every backed-up row intact. Group tables
 * never leave the device (see [GroupDataGuard]) so they are the one thing a restore empties.
 */
@RunWith(RobolectricTestRunner::class)
class BackupOldSchemaRestoreTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val scopes = mutableListOf<CoroutineScope>()

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), FieldTickDatabase::class.java)

    @After fun tearDown() = scopes.forEach { it.cancel() }

    private fun settings(name: String): SettingsRepository {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        return SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(ctx.filesDir, "$name.preferences_pb") }, null)
    }

    private fun counts(db: File): Map<String, Long> {
        val d = SQLiteDatabase.openDatabase(db.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            val tables = d.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT IN ('android_metadata','room_master_table')", null)
                .use { c -> generateSequence { if (c.moveToNext()) c.getString(0) else null }.toList() }
            return tables.associateWith { t -> d.rawQuery("SELECT COUNT(*) FROM `$t`", null).use { c -> c.moveToFirst(); c.getLong(0) } }
        } finally {
            d.close()
        }
    }

    @Test fun backupsFromEveryOlderSchemaRestoreAndMigrate() = runBlocking<Unit> {
        for (v in 1 until FieldTickDatabase.VERSION) {
            val name = "old-$v.db"
            helper.createDatabase(name, v).use { SchemaSeeder.seed(it, SchemaSeeder.load(v)) }
            val dbFile = ctx.getDatabasePath(name)
            val expectedPerTable = counts(dbFile)
            val zipFile = File(ctx.cacheDir, "old-$v.zip")
            ZipOutputStream(zipFile.outputStream()).use { z ->
                z.putNextEntry(ZipEntry("manifest.json"))
                z.write("""{"format":1,"createdAt":1,"dbVersion":$v,"sessions":3,"finds":3,"rockMeasurements":3,"spectra":3,"photos":0}""".toByteArray())
                z.closeEntry()
                z.putNextEntry(ZipEntry("database/fieldtick.db"))
                z.write(dbFile.readBytes())
                z.closeEntry()
            }
            val g = TestGraph(db = FieldTickDatabase.build(ctx))
            val src = BackupSource(ctx, g.db, settings("s$v"), g.files, Dispatchers.IO) { T0 }
            assertWithMessage("stage v$v").that(src.stageRestore(zipFile).dbVersion).isEqualTo(v)
            g.close()
            PendingRestore.confirm(ctx, System.currentTimeMillis())
            assertWithMessage("apply v$v").that(PendingRestore.applyIfPresent(ctx, photosDir = g.files.photosDir)).isTrue()
            FieldTickDatabase.build(ctx).also { it.openHelper.writableDatabase.close(); it.close() }
            val after = counts(ctx.getDatabasePath(FieldTickDatabase.NAME))
            for ((table, n) in expectedPerTable) {
                // The seeder's outing archives are not valid archive JSON: an archive that cannot be read cannot have friends' finds
                // reduced to counts, so the restore drops it (deliberate, group fix round 1 C4; the app could not show it either).
                val want = if (table in GroupDataGuard.GROUP_TABLES || table in GroupDataGuard.FRIEND_TABLES || table == "outing_archives") 0L else n
                assertWithMessage("v$v $table rows").that(after[table]).isEqualTo(want)
            }
            for (t in listOf("sessions", "finds", "rock_measurements", "spectra", "samples", "events").filter { it in expectedPerTable }) {
                assertWithMessage("v$v $t not empty").that(after.getValue(t)).isGreaterThan(0L)
            }
        }
    }
}
