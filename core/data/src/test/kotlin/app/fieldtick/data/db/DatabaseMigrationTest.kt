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

    @Test fun migrate1To2DerivesRockBackgroundKnown() {
        helper.createDatabase(DB, 1).use { db ->
            fun rock(uuid: String, bg: Double, ratio: Double) = db.execSQL(
                "INSERT INTO rock_measurements (uuid, wallMs, durationS, netCps, netCpsSigma, grossCps, backgroundCps, ratio, " +
                    "contactMicroSvH, peakCps, deviceSerial, deviceModel, cpsPerMicroSvH, settled, score) " +
                    "VALUES ('$uuid', 1, 60, 100, 2, 120, $bg, $ratio, 1.5, 130, 'RC-110-1', 'RC-110', 77, 1, 1.3)",
            )
            rock("known", 20.0, 6.0)
            // v1 writer: unknown background stored backgroundCps = 0 and ratio = 0 (null → 0.0).
            rock("unknown", 0.0, 0.0)
        }
        val db = helper.runMigrationsAndValidate(DB, 2, true, *FieldTickDatabase.MIGRATIONS)
        db.query("SELECT uuid, backgroundKnown, ratio FROM rock_measurements ORDER BY uuid").use { c ->
            val rows = buildList { while (c.moveToNext()) add(Triple(c.getString(0), c.getInt(1), c.getDouble(2))) }
            assertThat(rows).containsExactly(Triple("known", 1, 6.0), Triple("unknown", 0, 0.0)).inOrder()
        }
    }

    @Test fun roomOpensMigratedV1Database() {
        helper.createDatabase(DB, 1).close()
        helper.runMigrationsAndValidate(DB, FieldTickDatabase.VERSION, true, *FieldTickDatabase.MIGRATIONS).close()
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val room = androidx.room.Room.databaseBuilder(ctx, FieldTickDatabase::class.java, DB).addMigrations(*FieldTickDatabase.MIGRATIONS).allowMainThreadQueries().build()
        try {
            kotlinx.coroutines.runBlocking {
                val id = room.rockDao().insert(DaoTest.rock(score = 1.0, ratio = 0.0).copy(backgroundCps = 0.0))
                assertThat(room.rockDao().get(id)!!.backgroundKnown).isFalse()
                val id2 = room.rockDao().insert(DaoTest.rock(score = 1.0))
                assertThat(room.rockDao().get(id2)!!.backgroundKnown).isTrue()
            }
        } finally {
            room.close()
        }
    }

    private companion object {
        const val DB = "migration-test.db"
    }
}
