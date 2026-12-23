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

    @Test fun migrate2To3KeepsRocksAsQuickNonStandardMeasurements() {
        helper.createDatabase(DB, 2).use { db ->
            db.execSQL(
                "INSERT INTO rock_measurements (uuid, wallMs, durationS, netCps, netCpsSigma, grossCps, backgroundCps, ratio, " +
                    "contactMicroSvH, peakCps, deviceSerial, deviceModel, cpsPerMicroSvH, settled, score, backgroundKnown) " +
                    "VALUES ('old', 1, 60, 100, 2, 120, 20, 6, 1.5, 130, 'RC-110-1', 'RC-110', 77, 1, 1.3, 1)",
            )
        }
        val db = helper.runMigrationsAndValidate(DB, 3, true, *FieldTickDatabase.MIGRATIONS)
        db.query("SELECT uuid, score, backgroundKnown, protocolVersion, compliant, protocolFlags, spectrumId, geometry FROM rock_measurements").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getString(0)).isEqualTo("old")
            assertThat(c.getDouble(1)).isEqualTo(1.3)
            assertThat(c.getInt(2)).isEqualTo(1)
            assertThat(c.isNull(3)).isTrue()
            assertThat(c.getInt(4)).isEqualTo(0)
            assertThat(c.getInt(5)).isEqualTo(0)
            assertThat(c.isNull(6)).isTrue()
            assertThat(c.isNull(7)).isTrue()
        }
    }

    @Test fun roomReadsAndWritesProtocolFieldsAfterMigratingFromV2() {
        helper.createDatabase(DB, 2).close()
        helper.runMigrationsAndValidate(DB, 3, true, *FieldTickDatabase.MIGRATIONS).close()
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val room = androidx.room.Room.databaseBuilder(ctx, FieldTickDatabase::class.java, DB).addMigrations(*FieldTickDatabase.MIGRATIONS).allowMainThreadQueries().build()
        try {
            kotlinx.coroutines.runBlocking {
                val id = room.rockDao().insert(
                    DaoTest.rock(score = 2.0).copy(
                        protocolVersion = 1, compliant = true, protocolFlags = 0b100000000, geometry = "SPECIMEN", caseOn = false,
                        bagged = true, targetDurationS = 180.0, accumulatedS = 181.5, backgroundSource = "CAPTURED", backgroundAgeS = 300.0,
                        uWindowCps = 1.2, thWindowCps = 0.1, kWindowCps = 0.3, isotopeHint = "URANIUM", hintConfidence = "MEDIUM",
                    ),
                )
                val r = room.rockDao().get(id)!!
                assertThat(r.protocolVersion).isEqualTo(1)
                assertThat(r.compliant).isTrue()
                assertThat(r.protocolFlags).isEqualTo(256)
                assertThat(r.uWindowCps).isEqualTo(1.2)
                room.rockDao().update(r.copy(spectrumId = 42))
                assertThat(room.rockDao().get(id)!!.spectrumId).isEqualTo(42)
                // Quick measurements stay non-standard.
                val q = room.rockDao().insert(DaoTest.rock(score = 5.0))
                assertThat(room.rockDao().get(q)!!.compliant).isFalse()
                assertThat(room.rockDao().rankingSnapshot(onlyCompliant = true).map { it.id }).containsExactly(id)
                assertThat(room.rockDao().rankingSnapshot(onlyCompliant = false).map { it.id }).containsExactly(q, id).inOrder()
                val outcrop = room.rockDao().insert(DaoTest.rock(score = 9.0).copy(protocolVersion = 1, compliant = true, geometry = "OUTCROP"))
                assertThat(room.rockDao().rankingSnapshot(onlyCompliant = true, geometry = "SPECIMEN").map { it.id }).containsExactly(id)
                assertThat(room.rockDao().rankingSnapshot(onlyCompliant = true, geometry = "OUTCROP").map { it.id }).containsExactly(outcrop)
            }
        } finally {
            room.close()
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
