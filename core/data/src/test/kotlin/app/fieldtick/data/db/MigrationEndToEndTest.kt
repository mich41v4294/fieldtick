package app.fieldtick.data.db

import androidx.room.testing.MigrationTestHelper
import app.fieldtick.data.db.SchemaSeeder.Col
import app.fieldtick.data.db.SchemaSeeder.Table
import app.fieldtick.data.db.SchemaSeeder.load
import app.fieldtick.data.db.SchemaSeeder.q
import app.fieldtick.data.db.SchemaSeeder.schemaFile
import app.fieldtick.data.db.SchemaSeeder.seed
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * End-to-end data-safety tests for the schema chain (the exported schema JSON is the source of truth):
 *
 * - every version 1..[FieldTickDatabase.VERSION] has an exported JSON whose `version` and identity hash are self-consistent;
 * - for EVERY starting version, a database created from that version's JSON is filled with rows in every table that
 *   exists there (generated from the JSON, so a table added later is covered automatically), then migrated one step
 *   at a time with `runMigrationsAndValidate` (the result must equal the next JSON), and after every step every
 *   row must still be there with identical values in every column that existed before; new columns must read
 *   their declared default (NULL when none), except the few columns that a migration deliberately derives;
 * - the final database is opened by Room itself (identity hash == the current entities) and queried through the DAOs;
 * - a realistic v1 survey (sessions with samples, events, finds with photo references, rocks, spectra) is read back
 *   with the current DAOs after the whole chain.
 */
@RunWith(RobolectricTestRunner::class)
class MigrationEndToEndTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), FieldTickDatabase::class.java)

    private fun normalise(v: Any?): Any? = if (v is ByteArray) v.joinToString("") { "%02x".format(it) } else v

    /** All rows of [t] (only the given columns), keyed by the primary key. */
    private fun snapshot(db: SupportSQLiteDatabase, t: Table, cols: List<String>): Map<List<Any?>, Map<String, Any?>> {
        val out = LinkedHashMap<List<Any?>, Map<String, Any?>>()
        db.query("SELECT ${cols.joinToString(",") { q(it) }} FROM ${q(t.name)}").use { c ->
            while (c.moveToNext()) {
                val row = cols.indices.associate { i ->
                    cols[i] to normalise(when (c.getType(i)) {
                        android.database.Cursor.FIELD_TYPE_NULL -> null
                        android.database.Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                        android.database.Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                        android.database.Cursor.FIELD_TYPE_BLOB -> c.getBlob(i)
                        else -> c.getString(i)
                    })
                }
                out[t.pk.map { row.getValue(it) }] = row
            }
        }
        return out
    }

    /** Columns a migration deliberately fills from old data instead of the declared default (table.column). */
    private val derived = setOf(
        "rock_measurements.backgroundKnown", // v1→2: ratio > 0 && backgroundCps > 0
        "sessions.deviceKey", "rock_measurements.deviceKey", "spectra.deviceKey", // v3→4: = deviceSerial
        "sessions.deviceDriver", "rock_measurements.deviceDriver", "spectra.deviceDriver", // v3→4: simulator rows
        "custom_map_layers.fileName", "custom_map_layers.sizeBytes", // v5→6: moved BLOB
    )

    private fun defaultOf(c: Col): Any? = c.default?.let { d ->
        val s = d.trim('\'')
        when (c.affinity) {
            "INTEGER" -> s.toLong()
            "REAL" -> s.toDouble()
            else -> s
        }
    }

    private fun assertIntegrity(db: SupportSQLiteDatabase, ctx: String) {
        db.query("PRAGMA foreign_key_check").use { assertThat(it.count).isEqualTo(0) }
        db.query("PRAGMA integrity_check").use { c -> c.moveToFirst(); assertThat(c.getString(0)).isEqualTo("ok") }
        db.query("PRAGMA user_version").use { c -> c.moveToFirst(); assertWithMessage(ctx).that(c.getInt(0)).isAtLeast(1) }
    }

    @Test fun everyVersionHasAnExportedSchemaAndTheCurrentOneIsLatest() {
        for (v in 1..FieldTickDatabase.VERSION) assertWithMessage("schema $v").that(schemaFile(v).isFile).isTrue()
        assertThat(schemaFile(FieldTickDatabase.VERSION + 1).exists()).isFalse()
    }

    @Test fun migrateFromEveryVersionKeepsEveryRowAndAppliesDefaults() {
        val stepMs = ArrayList<String>()
        for (start in 1 until FieldTickDatabase.VERSION) {
            var schema = load(start)
            helper.createDatabase(DB, start).use { seed(it, schema) }
            var current = schema
            for (to in start + 1..FieldTickDatabase.VERSION) {
                val next = load(to)
                val ctx = "start=$start step=${to - 1}->$to"
                val before = HashMap<String, Map<List<Any?>, Map<String, Any?>>>()
                helper.runMigrationsAndValidate(DB, to - 1, false).let { db -> // reopen at the same version to snapshot
                    for (t in current.values) before[t.name] = snapshot(db, t, t.cols.map { it.name })
                    db.close()
                }
                val t0 = System.nanoTime()
                val db = helper.runMigrationsAndValidate(DB, to, true, *FieldTickDatabase.MIGRATIONS)
                stepMs += "$ctx ${(System.nanoTime() - t0) / 1_000_000}ms"
                try {
                    assertIntegrity(db, ctx)
                    for (t in next.values) {
                        val old = current[t.name]
                        if (old == null) { // new table starts empty
                            db.query("SELECT COUNT(*) FROM ${q(t.name)}").use { c -> c.moveToFirst(); assertWithMessage("$ctx new ${t.name}").that(c.getLong(0)).isEqualTo(0L) }
                            continue
                        }
                        val common = t.cols.map { it.name }.filter { n -> old.cols.any { it.name == n } }
                        // A step that changes a table's primary key (v19 group_finds) is compared by the old key, which stays unique.
                        val keyed = if (old.pk != t.pk) Table(t.name, t.cols, old.pk, t.fks) else t
                        val after = snapshot(db, keyed, t.cols.map { it.name })
                        val was = before.getValue(t.name)
                        assertWithMessage("$ctx rows of ${t.name}").that(after.size).isEqualTo(was.size)
                        for ((pk, row) in was) {
                            val now = after[pk] ?: error("$ctx: ${t.name} row $pk vanished")
                            for (n in common) {
                                if ("${t.name}.$n" in derived && to in derivedStep(t.name, n)) continue
                                assertWithMessage("$ctx ${t.name}.$n of row $pk").that(now[n]).isEqualTo(row[n])
                            }
                            for (c in t.cols.filter { n -> old.cols.none { it.name == n.name } }) {
                                if ("${t.name}.${c.name}" in derived) continue
                                assertWithMessage("$ctx new column ${t.name}.${c.name} of row $pk").that(now[c.name]).isEqualTo(defaultOf(c))
                            }
                        }
                    }
                } finally {
                    db.close()
                }
                current = next
            }
            schema = current
        }
        println("MIGRATION-TIMING " + stepMs.joinToString("; "))
    }

    /** The versions at which a derived column is allowed to differ from the carried-over value. */
    private fun derivedStep(table: String, column: String): Set<Int> = when ("$table.$column") {
        "custom_map_layers.fileName", "custom_map_layers.sizeBytes" -> setOf(6)
        else -> emptySet()
    }

    @Test fun derivedColumnsAreComputedFromTheOldRowsNotJustDefaulted() {
        // Seeded rows: ratio=(i+1)*1.5.. > 0 and backgroundCps > 0 => known; deviceKey follows the serial.
        helper.createDatabase(DB, 3).use { seed(it, load(3)) }
        val db = helper.runMigrationsAndValidate(DB, 4, true, *FieldTickDatabase.MIGRATIONS)
        db.query("SELECT COUNT(*) FROM sessions WHERE deviceKey = deviceSerial AND deviceKey <> ''").use { c -> c.moveToFirst(); assertThat(c.getInt(0)).isEqualTo(3) }
        db.query("SELECT COUNT(*) FROM spectra WHERE deviceKey = deviceSerial AND deviceKey <> ''").use { c -> c.moveToFirst(); assertThat(c.getInt(0)).isEqualTo(3) }
        db.close()
    }

    @Test fun customMapLayerPayloadsSurviveV5ToV6AsFiles() {
        helper.createDatabase(DB, 5).use { db ->
            db.execSQL("INSERT INTO custom_map_layers (id, contentHash, name, sourceLabel, xml, createdAtWallMs, visible) VALUES (7, 'h', 'trail', 'gpx', ?, 5, 1)", arrayOf<Any>("<gpx>${"x".repeat(3000)}</gpx>".toByteArray()))
        }
        val db = helper.runMigrationsAndValidate(DB, 6, true, *FieldTickDatabase.MIGRATIONS)
        db.query("SELECT fileName, sizeBytes, legacyXml, name, visible FROM custom_map_layers WHERE id = 7").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            val file = c.getString(0)
            assertThat(c.getLong(1)).isEqualTo("<gpx>${"x".repeat(3000)}</gpx>".length.toLong())
            assertThat(c.getString(3)).isEqualTo("trail")
            assertThat(c.getInt(4)).isEqualTo(1)
            if (file.isEmpty()) assertThat(c.isNull(2)).isFalse() else assertThat(c.isNull(2)).isTrue() // moved, or kept as legacyXml
        }
        db.close()
    }

    /** A realistic v1 survey read back through the CURRENT DAOs after the whole chain. */
    @Test fun realisticV1SurveyReadsBackThroughRoomAtTheCurrentVersion() = runBlocking<Unit> {
        helper.createDatabase(DB, 1).use { db ->
            val serial = "RC-110-004217"
            db.execSQL("INSERT INTO sessions (id, uuid, startWallMs, endWallMs, deviceSerial, deviceModel, firmware, name, note, backgroundCps, backgroundMicroSvH, backgroundCapturedAt, maxDoseRate, maxCps, sessionDoseMicroSv, distanceM, sampleCount, isPrivate) VALUES (1, 'sess-1', 1700000000000, 1700003600000, '$serial', 'RC-110', '4.14', 'Krusne hory', 'dry', 12.5, 0.11, 1699999000000, 2.5, 310.0, 0.9, 4200.0, 600, 0)")
            db.execSQL("INSERT INTO sessions (id, uuid, startWallMs, deviceSerial, deviceModel, firmware, name, note, maxDoseRate, maxCps, sessionDoseMicroSv, distanceM, sampleCount, isPrivate) VALUES (2, 'sess-2-open', 1700100000000, '$serial', 'RC-110', '4.14', '', '', 0.2, 20, 0.01, 0, 0, 1)")
            db.beginTransaction()
            for (i in 0 until 600) {
                db.execSQL(
                    "INSERT INTO samples (sessionId, wallMs, elapsedMs, cps, cpsErrPct, doseRateMicroSvH, lat, lon, accuracyM, altitudeM) VALUES (1, ?, ?, ?, 5.0, ?, ?, ?, 4.5, ?)",
                    arrayOf<Any>(1700000000000L + i * 6000L, i * 6000L, 20.0 + i % 50, 0.1 + (i % 50) * 0.01, 50.4 + i * 1e-5, 12.8 + i * 1e-5, 800.0 + i % 9),
                )
            }
            db.setTransactionSuccessful(); db.endTransaction()
            db.execSQL("INSERT INTO events (sessionId, wallMs, kind, level, payload) VALUES (1, 1700000100000, 'ALARM', 2, '{\"threshold\":1.0}')")
            db.execSQL("INSERT INTO rock_measurements (id, uuid, findId, sessionId, wallMs, durationS, netCps, netCpsSigma, grossCps, backgroundCps, ratio, contactMicroSvH, peakCps, deviceSerial, deviceModel, cpsPerMicroSvH, settled, score) VALUES (1, 'rock-1', 1, 1, 1700000200000, 60, 100, 2, 120, 20, 6, 1.5, 130, '$serial', 'RC-110', 77, 1, 1.3)")
            db.execSQL("INSERT INTO spectra (id, uuid, sessionId, findId, startWallMs, endWallMs, realTimeS, liveTimeS, a0, a1, a2, counts, channels, totalCounts, deviceSerial, deviceModel, name, note, isBackground) VALUES (1, 'spec-1', 1, 1, 1700000200000, 1700000800000, 600, 598, -5, 2.9, 0.0004, ?, 4, 10, '$serial', 'RC-110', 'bg', '', 1)", arrayOf<Any>(SpectrumCodec.encode(longArrayOf(1, 2, 3, 4))))
            db.execSQL("INSERT INTO finds (id, uuid, sessionId, wallMs, lat, lon, accuracyM, name, note, photoPaths, peakDoseRate, peakCps, ratio, rockMeasurementId, spectrumId, isPrivate, sharedAt) VALUES (1, 'find-1', 1, 1700000200000, 50.41, 12.85, 3.5, 'Pitchblende', 'yellow crust', 'a.jpg\nb.jpg', 2.5, 310, 6.0, 1, 1, 0, 1700000300000)")
            db.execSQL("INSERT INTO finds (id, uuid, sessionId, wallMs, name, note, photoPaths, peakDoseRate, peakCps, isPrivate) VALUES (2, 'find-2', NULL, 1700000400000, 'Loose', '', '', 0.3, 25, 1)")
        }
        helper.runMigrationsAndValidate(DB, FieldTickDatabase.VERSION, true, *FieldTickDatabase.MIGRATIONS).close()
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val room = androidx.room.Room.databaseBuilder(ctx, FieldTickDatabase::class.java, DB)
            .addMigrations(*FieldTickDatabase.MIGRATIONS).allowMainThreadQueries().build()
        try {
            val sessions = room.sessionDao().observeSummaries().first().map { it.session }.associateBy { it.uuid }
            assertThat(sessions).hasSize(2)
            val s1 = sessions.getValue("sess-1")
            assertThat(s1.name).isEqualTo("Krusne hory")
            assertThat(s1.deviceKey).isEqualTo("RC-110-004217")
            assertThat(s1.deviceDriver).isEqualTo("radiacode")
            assertThat(s1.backgroundCps).isEqualTo(12.5)
            assertThat(s1.isPrivate).isFalse()
            assertThat(sessions.getValue("sess-2-open").endWallMs).isNull()
            assertThat(sessions.getValue("sess-2-open").originTripUuid).isNull()
            val samples = room.sampleDao().all(s1.id)
            assertThat(samples).hasSize(600)
            assertThat(samples.first().pressureHpa).isNull()
            assertThat(samples.last().lat).isWithin(1e-9).of(50.4 + 599 * 1e-5)
            val finds = listOf(room.findDao().get(1)!!, room.findDao().get(2)!!).associateBy { it.uuid }
            assertThat(finds.getValue("find-1").photoPaths).containsExactly("a.jpg", "b.jpg").inOrder()
            assertThat(finds.getValue("find-1").isPrivate).isFalse()
            assertThat(finds.getValue("find-1").shareWithGroup).isFalse()
            assertThat(finds.getValue("find-1").sharedAt).isEqualTo(1700000300000)
            assertThat(finds.getValue("find-2").sessionId).isNull()
            assertThat(finds.getValue("find-2").isPrivate).isTrue()
            assertThat(room.rockDao().get(1)!!.backgroundKnown).isTrue()
            assertThat(room.spectrumDao().get(1)!!.deviceKey).isEqualTo("RC-110-004217")
        } finally {
            room.close()
        }
    }

    /** A big database (1M samples = ~11 days of 1 Hz recording) migrates v1 -> current quickly and keeps every sample. */
    @Test fun oneMillionSamplesMigrateInReasonableTime() {
        val n = 1_000_000
        helper.createDatabase(DB, 1).use { db ->
            db.execSQL("INSERT INTO sessions (id, uuid, startWallMs, deviceSerial, deviceModel, firmware, name, note, maxDoseRate, maxCps, sessionDoseMicroSv, distanceM, sampleCount, isPrivate) VALUES (1, 'big', 1, 's', 'm', 'f', 'n', '', 0, 0, 0, 0, $n, 1)")
            db.beginTransaction()
            db.execSQL(
                "WITH RECURSIVE s(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM s WHERE i < $n) " +
                    "INSERT INTO samples (sessionId, wallMs, elapsedMs, cps, cpsErrPct, doseRateMicroSvH, lat, lon, accuracyM, altitudeM) " +
                    "SELECT 1, i * 1000, i * 1000, 20 + i % 50, 5.0, 0.1, 50.0 + i * 1e-6, 12.0, 4.0, 500.0 FROM s",
            )
            db.setTransactionSuccessful(); db.endTransaction()
        }
        val t0 = System.nanoTime()
        val db = helper.runMigrationsAndValidate(DB, FieldTickDatabase.VERSION, true, *FieldTickDatabase.MIGRATIONS)
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("MIGRATION-TIMING 1M samples v1->${FieldTickDatabase.VERSION}: ${ms}ms")
        db.query("SELECT COUNT(*), SUM(cps), COUNT(pressureHpa) FROM samples").use { c ->
            c.moveToFirst()
            assertThat(c.getLong(0)).isEqualTo(n.toLong())
            assertThat(c.getLong(2)).isEqualTo(0L)
        }
        db.close()
        assertThat(ms).isLessThan(60_000L)
    }

    private companion object {
        const val DB = "migration-e2e.db"
    }
}
