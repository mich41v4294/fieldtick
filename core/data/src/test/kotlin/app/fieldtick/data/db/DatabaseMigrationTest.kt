package app.fieldtick.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Guards the exported schema. When adding version N+1, add a `migrate(N → N+1)` test here using
 * `helper.runMigrationsAndValidate(DB, N + 1, true, *FieldTickDatabase.MIGRATIONS)`.
 */
@RunWith(RobolectricTestRunner::class)
class DatabaseMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), FieldTickDatabase::class.java)

    @Test fun createV1FromExportedSchemaAndOpenWithRoom() {
        helper.createDatabase(DB, 1).use { db ->
            db.execSQL("INSERT INTO sessions (uuid, startWallMs, deviceSerial, deviceModel, firmware, name, note, maxDoseRate, maxCps, sessionDoseMicroSv, distanceM, sampleCount, isPrivate) VALUES ('u', 1, 's', 'm', 'f', 'n', '', 0, 0, 0, 0, 0, 1)")
        }
        // Validates the live schema equals the exported v1 schema (identity hash + tables).
        val db = helper.runMigrationsAndValidate(DB, FieldTickDatabase.VERSION, true, *FieldTickDatabase.MIGRATIONS)
        db.query("SELECT COUNT(*) FROM sessions").use { c -> c.moveToFirst(); assertThat(c.getInt(0)).isEqualTo(1) }
    }

    private companion object {
        const val DB = "migration-test.db"
    }
}
