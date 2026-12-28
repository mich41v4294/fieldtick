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

    @Test fun migrate6To7AddsEmptyHeatCacheAndKeepsSamples() {
        helper.createDatabase(DB, 6).use { db ->
            db.execSQL("INSERT INTO sessions (id, uuid, startWallMs, deviceSerial, deviceModel, firmware, name, note, maxDoseRate, maxCps, sessionDoseMicroSv, distanceM, sampleCount, isPrivate, deviceDriver, deviceKey) VALUES (1, 'u', 1, 's', 'm', 'f', 'n', '', 0, 0, 0, 0, 1, 1, 'radiacode', 's')")
            db.execSQL("INSERT INTO samples (sessionId, wallMs, elapsedMs, cps, cpsErrPct, doseRateMicroSvH, doseRateErrPct, lat, lon, accuracyM) VALUES (1, 1, 1, 20, 5, 0.2, 0, 49.0, 17.0, 4)")
        }
        val db = helper.runMigrationsAndValidate(DB, 7, true, *FieldTickDatabase.MIGRATIONS)
        db.query("SELECT COUNT(*) FROM heat_cells").use { c -> c.moveToFirst(); assertThat(c.getInt(0)).isEqualTo(0) }
        db.query("SELECT COUNT(*) FROM heat_state").use { c -> c.moveToFirst(); assertThat(c.getInt(0)).isEqualTo(0) }
        db.query("SELECT COUNT(*) FROM samples").use { c -> c.moveToFirst(); assertThat(c.getInt(0)).isEqualTo(1) }
        db.close()
        // The lazily built cache picks up the pre-existing samples.
        val room = openRoom()
        try {
            kotlinx.coroutines.runBlocking {
                val repo = app.fieldtick.data.HeatHistoryRepository(room, kotlinx.coroutines.Dispatchers.IO)
                assertThat(repo.catchUp()).isEqualTo(1)
                val box = app.fieldtick.data.HeatBox(48.9, 16.9, 49.1, 17.1)
                assertThat(repo.queryLevel(box, 21).cells.single().n).isEqualTo(1)
            }
        } finally {
            room.close()
        }
    }

    /** v8 adds the shared-trip origin columns: old rows read as the user's own (NULL) and stay intact. */
    @Test fun migrate7To8AddsNullableOriginColumnsToSessionsAndFinds() {
        helper.createDatabase(DB, 7).use { db ->
            db.execSQL("INSERT INTO sessions (id, uuid, startWallMs, deviceSerial, deviceModel, firmware, name, note, maxDoseRate, maxCps, sessionDoseMicroSv, distanceM, sampleCount, isPrivate, deviceDriver, deviceKey) VALUES (1, 'su', 1, 's', 'm', 'f', 'n', '', 0, 0, 0, 0, 0, 1, 'radiacode', 's')")
            db.execSQL("INSERT INTO finds (id, uuid, sessionId, wallMs, name, note, photoPaths, peakDoseRate, peakCps, isPrivate) VALUES (1, 'fu', 1, 5, 'rock', '', '', 1.5, 20, 1)")
        }
        val db = helper.runMigrationsAndValidate(DB, 8, true, *FieldTickDatabase.MIGRATIONS)
        db.query("SELECT originTripUuid, originLabel, name FROM sessions").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.isNull(0)).isTrue()
            assertThat(c.isNull(1)).isTrue()
            assertThat(c.getString(2)).isEqualTo("n")
        }
        db.query("SELECT originTripUuid, originLabel, name FROM finds").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.isNull(0)).isTrue()
            assertThat(c.isNull(1)).isTrue()
            assertThat(c.getString(2)).isEqualTo("rock")
        }
        db.close()
        // Room reads the migrated rows and can write an origin.
        val room = openRoom()
        try {
            kotlinx.coroutines.runBlocking {
                val s = room.sessionDao().get(1)!!
                assertThat(s.originTripUuid).isNull()
                room.sessionDao().update(s.copy(originTripUuid = "t", originLabel = "Trip"))
                assertThat(room.sessionDao().get(1)!!.originLabel).isEqualTo("Trip")
            }
        } finally {
            room.close()
        }
    }

    /** v9 adds the voice notes table: existing finds simply have none, and a note is removed with its find. */
    @Test fun migrate8To9AddsVoiceNotesTableThatCascadesWithFinds() {
        helper.createDatabase(DB, 8).use { db ->
            db.execSQL("INSERT INTO finds (id, uuid, wallMs, name, note, photoPaths, peakDoseRate, peakCps, isPrivate) VALUES (1, 'fu', 5, 'rock', '', '', 1.5, 20, 1)")
        }
        val db = helper.runMigrationsAndValidate(DB, 9, true, *FieldTickDatabase.MIGRATIONS)
        db.query("SELECT COUNT(*) FROM voice_notes").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getInt(0)).isEqualTo(0)
        }
        db.close()
        val room = openRoom()
        try {
            kotlinx.coroutines.runBlocking {
                val id = room.voiceNoteDao().insert(app.fieldtick.data.db.VoiceNote(findId = 1, fileName = "a.m4a", durationMs = 4_000, createdAtWallMs = 9, label = "Spot"))
                assertThat(room.voiceNoteDao().forFind(1).map { it.fileName }).containsExactly("a.m4a")
                assertThat(room.voiceNoteDao().get(id)!!.label).isEqualTo("Spot")
                room.findDao().delete(1)
                assertThat(room.voiceNoteDao().count()).isEqualTo(0)
            }
        } finally {
            room.close()
        }
    }

    /** v10 adds the nullable barometer reading to samples: old rows read NULL and stay intact; new rows keep a value. */
    @Test fun migrate9To10AddsNullablePressureToSamples() {
        helper.createDatabase(DB, 9).use { db ->
            db.execSQL("INSERT INTO sessions (id, uuid, startWallMs, deviceSerial, deviceModel, firmware, name, note, maxDoseRate, maxCps, sessionDoseMicroSv, distanceM, sampleCount, isPrivate, deviceDriver, deviceKey) VALUES (1, 'u', 1, 's', 'm', 'f', 'n', '', 0, 0, 0, 0, 1, 1, 'radiacode', 's')")
            db.execSQL("INSERT INTO samples (sessionId, wallMs, elapsedMs, cps, cpsErrPct, doseRateMicroSvH, doseRateErrPct, lat, lon, accuracyM, altitudeM) VALUES (1, 1, 1, 20, 5, 0.2, 0, 49.0, 17.0, 4, 312.5)")
        }
        val db = helper.runMigrationsAndValidate(DB, 10, true, *FieldTickDatabase.MIGRATIONS)
        db.query("SELECT pressureHpa, altitudeM FROM samples").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.isNull(0)).isTrue()
            assertThat(c.getDouble(1)).isEqualTo(312.5)
        }
        db.close()
        val room = openRoom()
        try {
            kotlinx.coroutines.runBlocking {
                val dao = room.sampleDao()
                assertThat(dao.all(1).single().pressureHpa).isNull()
                dao.insertAll(listOf(SamplePoint(sessionId = 1, wallMs = 2, elapsedMs = 2, cps = 1.0, cpsErrPct = 1.0, doseRateMicroSvH = 0.1, pressureHpa = 975.25)))
                assertThat(dao.all(1).map { it.pressureHpa }).containsExactly(null, 975.25).inOrder()
            }
        } finally {
            room.close()
        }
    }

    /** v11 adds the check-source tables: nothing else changes, and runs cascade-delete with their source. */
    @Test fun migrate10To11AddsCheckSourceTables() {
        helper.createDatabase(DB, 10).use { db ->
            db.execSQL("INSERT INTO sessions (id, uuid, startWallMs, deviceSerial, deviceModel, firmware, name, note, maxDoseRate, maxCps, sessionDoseMicroSv, distanceM, sampleCount, isPrivate, deviceDriver, deviceKey) VALUES (1, 'u', 1, 's', 'm', 'f', 'n', '', 0, 0, 0, 0, 0, 1, 'radiacode', 's')")
        }
        val db = helper.runMigrationsAndValidate(DB, 11, true, *FieldTickDatabase.MIGRATIONS)
        db.query("SELECT COUNT(*) FROM sessions").use { c -> c.moveToFirst(); assertThat(c.getInt(0)).isEqualTo(1) }
        db.query("SELECT COUNT(*) FROM check_sources").use { c -> c.moveToFirst(); assertThat(c.getInt(0)).isEqualTo(0) }
        db.close()
        val room = openRoom()
        try {
            kotlinx.coroutines.runBlocking {
                val dao = room.checkSourceDao()
                val id = dao.insertSource(CheckSourceRecord(name = "Salt", createdAtWallMs = 1))
                dao.insertRun(app.fieldtick.data.CheckSourceRepositoryTest.record(id, wallMs = 5))
                assertThat(dao.runsOfSource(id)).hasSize(1)
                dao.deleteSource(id)
                assertThat(dao.allRuns()).isEmpty()
            }
        } finally {
            room.close()
        }
    }

    /** v12 adds the coverage cache and the survey areas: nothing else changes; cells cascade with their session. */
    @Test fun migrate11To12AddsCoverageTablesThatCascadeWithSessions() {
        helper.createDatabase(DB, 11).use { db ->
            db.execSQL("INSERT INTO sessions (id, uuid, startWallMs, deviceSerial, deviceModel, firmware, name, note, maxDoseRate, maxCps, sessionDoseMicroSv, distanceM, sampleCount, isPrivate, deviceDriver, deviceKey) VALUES (1, 'u', 1, 's', 'm', 'f', 'n', '', 0, 0, 0, 0, 1, 1, 'radiacode', 's')")
            db.execSQL("INSERT INTO samples (sessionId, wallMs, elapsedMs, cps, cpsErrPct, doseRateMicroSvH, doseRateErrPct, lat, lon, accuracyM) VALUES (1, 1, 1, 20, 5, 0.2, 0, 49.0, 17.0, 4)")
        }
        val db = helper.runMigrationsAndValidate(DB, 12, true, *FieldTickDatabase.MIGRATIONS)
        db.query("SELECT COUNT(*) FROM samples").use { c -> c.moveToFirst(); assertThat(c.getInt(0)).isEqualTo(1) }
        db.query("SELECT COUNT(*) FROM coverage_cells").use { c -> c.moveToFirst(); assertThat(c.getInt(0)).isEqualTo(0) }
        db.query("SELECT COUNT(*) FROM survey_areas").use { c -> c.moveToFirst(); assertThat(c.getInt(0)).isEqualTo(0) }
        db.close()
        val room = openRoom()
        try {
            kotlinx.coroutines.runBlocking {
                val dao = room.coverageDao()
                dao.insertCells(listOf(CoverageCellRow(1, 100, 200), CoverageCellRow(1, 100, 200), CoverageCellRow(1, 101, 200)))
                assertThat(dao.cellCount(1)).isEqualTo(2)
                val id = dao.insertArea(SurveyArea(name = "A", polygon = "1.0,1.0;1.0,2.0;2.0,2.0", createdWallMs = 5))
                assertThat(dao.area(id)!!.sweepActive).isFalse()
                // The pre-existing sample is marked lazily, from the watermark.
                assertThat(dao.state()).isNull()
                assertThat(dao.samples(0, dao.maxSampleRowId()!!, 10)).hasSize(1)
                room.sessionDao().delete(1)
                assertThat(dao.cellCount(1)).isEqualTo(0)
            }
        } finally {
            room.close()
        }
    }

    /** v13 adds the group tables and `sessions.groupOutingId`: existing sessions survive and stay unlinked. */
    @Test fun migrate12To13AddsGroupTablesAndSessionLink() {
        helper.createDatabase(DB, 12).use { db ->
            db.execSQL("INSERT INTO sessions (id, uuid, startWallMs, deviceSerial, deviceModel, firmware, name, note, maxDoseRate, maxCps, sessionDoseMicroSv, distanceM, sampleCount, isPrivate, deviceDriver, deviceKey) VALUES (1, 'u', 1, 's', 'm', 'f', 'n', '', 0, 0, 0, 0, 1, 1, 'radiacode', 's')")
        }
        val db = helper.runMigrationsAndValidate(DB, 13, true, *FieldTickDatabase.MIGRATIONS)
        db.query("SELECT COUNT(*), COUNT(groupOutingId) FROM sessions").use { c ->
            c.moveToFirst(); assertThat(c.getInt(0)).isEqualTo(1); assertThat(c.getInt(1)).isEqualTo(0)
        }
        for (t in app.fieldtick.data.group.GroupDataGuard.GROUP_TABLES - "group_kv") { // group_kv arrives with v16
            db.query("SELECT COUNT(*) FROM $t").use { c -> c.moveToFirst(); assertThat(c.getInt(0)).isEqualTo(0) }
        }
        db.close()
    }

    /** v14 adds the area-management columns: existing areas (also a running group sweep) keep everything and read as drawn. */
    @Test fun migrate13To14KeepsAreasAndDefaultsTheNewColumns() {
        helper.createDatabase(DB, 13).use { db ->
            db.execSQL("INSERT INTO survey_areas (id, name, polygon, createdWallMs, sourceLabel, sweepActive, sweepSpacingM, sweepBearingDeg, sweepStartedWallMs, groupPlanId) VALUES (1, 'Halda', '50.0,14.0;50.0,14.001;50.001,14.001', 5, 'layer', 1, 4.0, 90.0, 6, 'plan-1')")
        }
        val db = helper.runMigrationsAndValidate(DB, 14, true, *FieldTickDatabase.MIGRATIONS)
        db.query("SELECT name, sourceLabel, sweepActive, groupPlanId, kind, circleLat, circleRadiusM, lastSweptWallMs, elevationSamples, sweepPlan, groupProposerHex FROM survey_areas").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getString(0)).isEqualTo("Halda")
            assertThat(c.getString(1)).isEqualTo("layer")
            assertThat(c.getInt(2)).isEqualTo(1)
            assertThat(c.getString(3)).isEqualTo("plan-1")
            assertThat(c.getString(4)).isEqualTo("DRAWN")
            for (i in 5..10) assertThat(c.isNull(i)).isTrue()
        }
        db.close()
    }

    /** v15 adds `finds.shareWithGroup`: private finds stay Private, public finds stay Public, nothing becomes Group by itself. */
    @Test fun migrate14To15KeepsFindVisibility() {
        helper.createDatabase(DB, 14).use { db ->
            for ((id, priv) in listOf(1 to 1, 2 to 0)) {
                db.execSQL("INSERT INTO finds (id, uuid, wallMs, name, note, photoPaths, peakDoseRate, peakCps, isPrivate) VALUES ($id, 'f$id', 5, 'n', '', '', 1.0, 2.0, $priv)")
            }
        }
        val db = helper.runMigrationsAndValidate(DB, 15, true, *FieldTickDatabase.MIGRATIONS)
        db.query("SELECT id, isPrivate, shareWithGroup FROM finds ORDER BY id").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getInt(1)).isEqualTo(1); assertThat(c.getInt(2)).isEqualTo(0)
            assertThat(c.moveToNext()).isTrue()
            assertThat(c.getInt(1)).isEqualTo(0); assertThat(c.getInt(2)).isEqualTo(0)
        }
        db.close()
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

    /** v16 adds `group_kv` and the blob bookkeeping columns: existing blob rows read as received/not own/thumbnail. */
    @Test fun migrate15To16AddsGroupKvAndTheBlobColumns() {
        helper.createDatabase(DB, 15).use { db ->
            db.execSQL("INSERT INTO group_blobs (blobId, groupId, outingId, size, sha256, state, path) VALUES ('ab', 'g', 'o', 10, x'01', 1, NULL)")
        }
        val db = helper.runMigrationsAndValidate(DB, 16, true, *FieldTickDatabase.MIGRATIONS)
        db.query("SELECT blobId, received, own, lastUsedMs, kind FROM group_blobs").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getString(0)).isEqualTo("ab")
            for (i in 1..4) assertThat(c.getLong(i)).isEqualTo(0L)
        }
        db.execSQL("INSERT INTO group_kv (groupId, `key`, value) VALUES ('g', 'k', x'0102')")
        db.query("SELECT COUNT(*) FROM group_kv").use { c -> c.moveToFirst(); assertThat(c.getInt(0)).isEqualTo(1) }
        db.close()
    }

    /** v17 adds `outing_archives` (a normal, backed-up table): nothing existing changes and the group tables stay out of it. */
    @Test fun migrate16To17AddsTheOutingArchiveTable() {
        helper.createDatabase(DB, 16).use { db ->
            db.execSQL("INSERT INTO sessions (id, uuid, startWallMs, deviceSerial, deviceModel, firmware, name, note, maxDoseRate, maxCps, sessionDoseMicroSv, distanceM, sampleCount, isPrivate, deviceDriver, deviceKey) VALUES (1, 'u', 1, 's', 'm', 'f', 'n', '', 0, 0, 0, 0, 1, 1, 'radiacode', 's')")
        }
        val db = helper.runMigrationsAndValidate(DB, 17, true, *FieldTickDatabase.MIGRATIONS)
        db.query("SELECT COUNT(*) FROM sessions").use { c -> c.moveToFirst(); assertThat(c.getInt(0)).isEqualTo(1) }
        db.query("SELECT COUNT(*) FROM outing_archives").use { c -> c.moveToFirst(); assertThat(c.getInt(0)).isEqualTo(0) }
        db.execSQL("INSERT INTO outing_archives (outingKey, groupKey, groupName, outingName, startMs, endMs, savedAtMs, json) VALUES ('o', 'g', 'G', 'O', 1, NULL, 2, '{}')")
        assertThat(app.fieldtick.data.group.GroupDataGuard.GROUP_TABLES).doesNotContain("outing_archives")
        db.close()
    }

    /**
     * v18 adds the cubic term and the calibration provenance to `spectra`: an existing row keeps its coefficients and
     * reads a3 = 0 and "not recorded"; Room then reads and writes the new columns.
     */
    /** v19 keys `group_finds` by (outing, find): rows keep every column, and the same find can then live in two outings. */
    @Test fun migrate18To19KeysGroupFindsPerOuting() {
        helper.createDatabase(DB, 18).use { db ->
            db.execSQL("INSERT INTO group_finds VALUES ('f1', 'o1', 'm1', 5, 1, 2, 30, 'Rock', 'n', 10, 20, 1500, 2, '{\"publishable\":true,\"photos\":[]}', 0, 42)")
        }
        helper.runMigrationsAndValidate(DB, 19, true, *FieldTickDatabase.MIGRATIONS).use { db ->
            db.query("SELECT outingId, name, photoBlobsJson, savedFindId FROM group_finds WHERE findUuid = 'f1'").use { c ->
                assertThat(c.moveToFirst()).isTrue()
                assertThat(c.getString(0)).isEqualTo("o1"); assertThat(c.getString(1)).isEqualTo("Rock")
                assertThat(c.getString(2)).isEqualTo("{\"publishable\":true,\"photos\":[]}"); assertThat(c.getLong(3)).isEqualTo(42L)
            }
            db.execSQL("INSERT INTO group_finds VALUES ('f1', 'o2', 'm1', 5, 1, 2, 30, 'Rock', 'n', 10, 20, 1500, 2, '[]', 0, NULL)")
            db.query("SELECT COUNT(*) FROM group_finds WHERE findUuid = 'f1'").use { c -> c.moveToFirst(); assertThat(c.getInt(0)).isEqualTo(2) }
        }
    }

    /** v20 indexes `group_finds.findUuid` (the kept-copy lookup of every upsert) in place of the redundant `outingId` index. */
    @Test fun migrate19To20IndexesGroupFindsByUuid() {
        helper.createDatabase(DB, 19).use { db ->
            db.execSQL("INSERT INTO group_finds VALUES ('f1', 'o1', 'm1', 5, 1, 2, 30, 'Rock', 'n', 10, 20, 1500, 2, '[]', 0, 42)")
            db.execSQL("INSERT INTO group_finds VALUES ('f1', 'o2', 'm1', 5, 1, 2, 30, 'Rock', 'n', 10, 20, 1500, 2, '[]', 0, NULL)")
        }
        helper.runMigrationsAndValidate(DB, 20, true, *FieldTickDatabase.MIGRATIONS).use { db ->
            db.query("SELECT COUNT(*), MAX(savedFindId) FROM group_finds WHERE findUuid = 'f1'").use { c ->
                assertThat(c.moveToFirst()).isTrue(); assertThat(c.getInt(0)).isEqualTo(2); assertThat(c.getLong(1)).isEqualTo(42L)
            }
            val plan = db.query("EXPLAIN QUERY PLAN SELECT savedFindId FROM group_finds WHERE findUuid = 'f1'").use { c ->
                buildString { while (c.moveToNext()) append(c.getString(c.getColumnIndexOrThrow("detail"))) }
            }
            assertThat(plan).contains("index_group_finds_findUuid")
            db.query("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name IN ('group_events', 'group_finds')").use { c ->
                val names = buildList { while (c.moveToNext()) add(c.getString(0)) }
                assertThat(names).containsAtLeast("index_group_finds_findUuid", "index_group_events_groupId_scope_memberId_seq")
                assertThat(names).containsNoneOf("index_group_finds_outingId", "index_group_events_groupId_type_hlcMs")
            }
        }
    }

    /**
     * v21 adds `session_spectra` (the spectrum along the walk): existing sessions are untouched and have no slices, a slice is stored
     * and read back through its BLOB converter, and deleting the session removes its slices (CASCADE).
     */
    @Test fun migrate20To21AddsSessionSpectra() {
        helper.createDatabase(DB, 20).use { db ->
            db.execSQL("INSERT INTO sessions (id, uuid, startWallMs, deviceSerial, deviceModel, firmware, name, note, maxDoseRate, maxCps, sessionDoseMicroSv, distanceM, sampleCount, isPrivate, deviceDriver, deviceKey) VALUES (1, 'u', 1, 's', 'm', 'f', 'n', '', 0, 0, 0, 0, 1, 1, 'radiacode', 's')")
        }
        helper.runMigrationsAndValidate(DB, 21, true, *FieldTickDatabase.MIGRATIONS).close()
        val room = openRoom()
        try {
            kotlinx.coroutines.runBlocking {
                val dao = room.sessionSpectrumDao()
                assertThat(dao.count(1)).isEqualTo(0)
                val counts = longArrayOf(0, 3, 0, 0, 7, 1)
                dao.insert(SessionSpectrumRow(sessionId = 1, startWallMs = 100, endWallMs = 120_000, liveTimeS = 19.5, a0 = -4.0, a1 = 2.9, a2 = 0.0003, channels = 6, totalCounts = 11, counts = counts))
                val back = dao.forSession(1).single()
                assertThat(back.counts).isEqualTo(counts)
                assertThat(back.liveTimeS).isEqualTo(19.5)
                assertThat(dao.inRange(1, 120_001, 200_000)).isEmpty()
                assertThat(dao.inRange(1, 50_000, 60_000)).hasSize(1)
                room.sessionDao().delete(1)
                assertThat(dao.count(1)).isEqualTo(0)
            }
        } finally {
            room.close()
        }
    }

    @Test fun migrate17To18AddsCalibrationProvenanceToSpectra() {
        helper.createDatabase(DB, 17).use { db ->
            db.execSQL(
                "INSERT INTO spectra (uuid, startWallMs, endWallMs, realTimeS, liveTimeS, a0, a1, a2, counts, channels, totalCounts, " +
                    "deviceSerial, deviceModel, name, note, isBackground, deviceDriver, deviceKey) VALUES ('p17', 1, 600000, 600, 598, -5, 2.9, 0.0004, ?, 4, 10, " +
                    "'RC-110-000001', 'RC-110', 'old', '', 0, 'radiacode', 'RC-110-000001')",
                arrayOf<Any>(SpectrumCodec.encode(longArrayOf(1, 2, 3, 4))),
            )
        }
        helper.runMigrationsAndValidate(DB, 18, true, *FieldTickDatabase.MIGRATIONS).use { db ->
            db.query("SELECT a0, a1, a2, a3, calSource, calId, calVersion, calCreatedWallMs, calDeviceCoefficients, calStale FROM spectra").use { c ->
                assertThat(c.moveToFirst()).isTrue()
                assertThat(c.getDouble(0)).isEqualTo(-5.0)
                assertThat(c.getDouble(2)).isEqualTo(0.0004)
                assertThat(c.getDouble(3)).isEqualTo(0.0)
                for (i in 4..8) assertThat(c.isNull(i)).isTrue()
                assertThat(c.getInt(9)).isEqualTo(0)
            }
        }
        val room = openRoom()
        try {
            kotlinx.coroutines.runBlocking {
                val old = room.spectrumDao().get(1L)!!
                assertThat(old.calibrationProvenance).isNull()
                assertThat(old.a3).isEqualTo(0.0)
                val p = app.fieldtick.model.CalibrationProvenance(
                    app.fieldtick.model.CalibrationSourceKind.IN_APP, "rec-1", 3, 1_700_000_000_000L, listOf(-6.0, 2.95, 2.0e-5), stale = true,
                )
                val id = room.spectrumDao().insert(old.copy(id = 0, uuid = "p18", a3 = -1.5e-9, calibration = p))
                val back = room.spectrumDao().get(id)!!
                assertThat(back.a3).isEqualTo(-1.5e-9)
                assertThat(back.calibrationProvenance).isEqualTo(p)
            }
        } finally {
            room.close()
        }
    }
}
