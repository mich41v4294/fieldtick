package app.fieldtick.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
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

    /** v3 rows: one session, one rock and one background spectrum of the requested detector. */
    private fun createV3WithDeviceRows(serial: String = "RC-110-1", model: String = "RC-110") {
        helper.createDatabase(DB, 3).use { db ->
            db.execSQL(
                "INSERT INTO sessions (uuid, startWallMs, deviceSerial, deviceModel, firmware, name, note, maxDoseRate, maxCps, " +
                    "sessionDoseMicroSv, distanceM, sampleCount, isPrivate) VALUES ('s3', 1, '$serial', '$model', '4.15', 'n', '', 0, 0, 0, 0, 0, 1)",
            )
            db.execSQL(
                "INSERT INTO rock_measurements (uuid, wallMs, durationS, netCps, netCpsSigma, grossCps, backgroundCps, ratio, " +
                    "contactMicroSvH, peakCps, deviceSerial, deviceModel, cpsPerMicroSvH, settled, score, backgroundKnown) " +
                    "VALUES ('r3', 1, 60, 100, 2, 120, 20, 6, 1.5, 130, '$serial', '$model', 77, 1, 1.3, 1)",
            )
            db.execSQL(
                "INSERT INTO spectra (uuid, startWallMs, endWallMs, realTimeS, liveTimeS, a0, a1, a2, counts, channels, totalCounts, " +
                    "deviceSerial, deviceModel, name, note, isBackground) VALUES ('p3', 1, 600000, 600, 598, -5, 2.9, 0.0004, ?, 4, 10, " +
                    "'$serial', '$model', 'old bg', '', 1)",
                arrayOf<Any>(SpectrumCodec.encode(longArrayOf(1, 2, 3, 4))),
            )
        }
    }

    @Test fun migrate3To4FillsDeviceKeyAndDriver() {
        createV3WithDeviceRows()
        val db = helper.runMigrationsAndValidate(DB, 4, true, *FieldTickDatabase.MIGRATIONS)
        for (table in listOf("sessions", "rock_measurements", "spectra")) {
            db.query("SELECT deviceKey, deviceDriver, deviceSerial FROM $table").use { c ->
                assertThat(c.count).isEqualTo(1)
                assertThat(c.moveToFirst()).isTrue()
                assertThat(c.getString(0)).isEqualTo("RC-110-1")
                assertThat(c.getString(1)).isEqualTo("radiacode")
                assertThat(c.getString(2)).isEqualTo("RC-110-1")
            }
        }
        db.query("SELECT firmwareBuild, firmware FROM sessions").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.isNull(0)).isTrue()
            assertThat(c.getString(1)).isEqualTo("4.15")
        }
    }

    @Test fun migrate3To4MarksBuiltInSimulatorRows() {
        createV3WithDeviceRows(serial = "RC-110-000001", model = "RadiaCode-110 (simulated)")
        val db = helper.runMigrationsAndValidate(DB, 4, true, *FieldTickDatabase.MIGRATIONS)
        for (table in listOf("sessions", "rock_measurements", "spectra")) {
            db.query("SELECT deviceDriver, deviceKey FROM $table").use { c ->
                assertThat(c.moveToFirst()).isTrue()
                assertThat(c.getString(0)).isEqualTo("simulator")
                assertThat(c.getString(1)).isEqualTo("RC-110-000001")
            }
        }
        db.close()
    }

    /**
     * Background lookups match the storage key: a migrated RadiaCode background is found by key == serial, and a
     * spectrum of another driver that reports the same serial never answers for it (nor vice versa).
     */
    @Test fun backgroundLookupMatchesDeviceKeyAfterMigration() {
        createV3WithDeviceRows()
        helper.runMigrationsAndValidate(DB, 4, true, *FieldTickDatabase.MIGRATIONS).close()
        val room = openRoom()
        try {
            kotlinx.coroutines.runBlocking {
                val dao = room.spectrumDao()
                val old = dao.latestBackground("RC-110-1")!!
                assertThat(old.uuid).isEqualTo("p3")
                assertThat(old.deviceKey).isEqualTo("RC-110-1")
                assertThat(old.deviceDriver).isEqualTo("radiacode")
                assertThat(old.counts).isEqualTo(longArrayOf(1, 2, 3, 4))

                // A RadiaCode 'SC-1' (key == serial) and a ScintiCore 'SC-1' (key "scinticore:SC-1").
                val rc = dao.insert(DaoTest.spectrum(LongArray(8), isBackground = true, serial = "SC-1", end = 700_000))
                val sc = dao.insert(
                    DaoTest.spectrum(LongArray(8), isBackground = true, serial = "SC-1", end = 800_000)
                        .copy(deviceDriver = "scinticore", deviceKey = "scinticore:SC-1"),
                )
                assertThat(dao.latestBackground("SC-1")!!.id).isEqualTo(rc)
                assertThat(dao.latestBackground("scinticore:SC-1")!!.id).isEqualTo(sc)
                assertThat(dao.latestBackground("scinticore:RC-110-1")).isNull()
                assertThat(dao.latestBackground(null)!!.id).isEqualTo(sc)

                // "Only background of its detector" is per key too: the RadiaCode 'SC-1' background survives.
                assertThat(dao.setOnlyBackground(sc)).isGreaterThan(0)
                assertThat(dao.get(rc)!!.isBackground).isTrue()
                val rc2 = dao.insert(DaoTest.spectrum(LongArray(8), isBackground = false, serial = "SC-1", end = 900_000))
                assertThat(dao.setOnlyBackground(rc2)).isGreaterThan(0)
                assertThat(dao.get(rc)!!.isBackground).isFalse()
                assertThat(dao.get(rc2)!!.isBackground).isTrue()
                assertThat(dao.get(sc)!!.isBackground).isTrue()
                assertThat(dao.get(old.id)!!.isBackground).isTrue()
                assertThat(dao.setOnlyBackground(9_999)).isEqualTo(0)
                assertThat(dao.observeSummaries().first().first { it.id == sc }.deviceKey).isEqualTo("scinticore:SC-1")
            }
        } finally {
            room.close()
        }
    }

    private fun openRoom(): FieldTickDatabase {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        return androidx.room.Room.databaseBuilder(ctx, FieldTickDatabase::class.java, DB)
            .addMigrations(*FieldTickDatabase.MIGRATIONS).allowMainThreadQueries().build()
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
