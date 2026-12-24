package app.fieldtick.data.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.fieldtick.data.T0
import app.fieldtick.data.TestGraph
import app.fieldtick.data.db.CustomMapLayerRecord
import app.fieldtick.data.db.DaoTest
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.db.Find
import app.fieldtick.data.fix
import app.fieldtick.data.sample
import app.fieldtick.data.settings.DeviceBackground
import app.fieldtick.data.settings.SettingsRepository
import app.fieldtick.model.SoundMode
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
class BackupRoundTripTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val scopes = mutableListOf<CoroutineScope>()

    @After fun tearDown() = scopes.forEach { it.cancel() }

    private fun settings(name: String, pending: File? = null): SettingsRepository {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        return SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(ctx.filesDir, "$name.preferences_pb") }, pending)
    }

    private fun source(g: TestGraph, s: SettingsRepository, now: Long = T0) = BackupSource(ctx, g.db, s, g.files, Dispatchers.IO) { now }

    @Test fun backupStageApplyRestoresEverything() = runBlocking<Unit> {
        val g = TestGraph(db = FieldTickDatabase.build(ctx))
        val settingsA = settings("a")
        val saved = settingsA.update {
            it.copy(
                audio = it.audio.copy(soundMode = SoundMode.VARIO),
                sharing = it.sharing.copy(sharePrivateFindsViaMqtt = true),
            )
        }
        settingsA.saveBackground("RC-110-1", DeviceBackground(19.0, 0.25, T0))

        val rec = g.sessions.startSession("RC-110-1", "RC-110", "4.15", name = "Jáchymov")
        repeat(500) { rec.append(sample(it * 0.5, cps = 20.0 + it), fix(it * 0.5, northM = it * 0.5)) }
        rec.finish()
        val photo = g.photo(bytes = ByteArray(5000) { it.toByte() })
        val snapshot = File(g.files.deviceSnapshotsDir.apply { mkdirs() }, "RC-110-1_20261223.txt").apply { writeText("alarm1=0.5\n") }
        val findId = g.finds.create(Find(sessionId = rec.sessionId, wallMs = T0, name = "Hot rock", photoPaths = listOf(photo.name)))
        g.rocks.save(DaoTest.rock(findId = findId, score = 42.0))
        val counts = LongArray(1024) { it.toLong() % 13 }
        g.spectra.save(DaoTest.spectrum(counts).copy(findId = findId))

        val archive = source(g, settingsA).createBackup()
        assertThat(archive.file.exists()).isTrue()
        assertThat(archive.file.parentFile!!.parentFile).isEqualTo(g.files.backupsDir)
        with(archive.manifest) {
            assertThat(sessions).isEqualTo(1); assertThat(finds).isEqualTo(1)
            assertThat(rockMeasurements).isEqualTo(1); assertThat(spectra).isEqualTo(1); assertThat(photos).isEqualTo(1)
            assertThat(deviceSnapshots).isEqualTo(1)
            assertThat(dbVersion).isEqualTo(FieldTickDatabase.VERSION)
        }
        ZipFile(archive.file).use { z ->
            assertThat(z.entries().toList().map { it.name })
                .containsExactly(
                    "manifest.json", "database/fieldtick.db", "settings.json", "photos/${photo.name}", "device-snapshots/${snapshot.name}",
                )
        }

        // Changes after the backup must disappear on restore.
        g.finds.create(Find(wallMs = T0 + 1, name = "after backup"))
        val laterPhoto = g.photo()
        val laterSnapshot = File(g.files.deviceSnapshotsDir, "later.txt").apply { writeText("later") }
        snapshot.writeText("changed after backup")

        // Staged (and confirmed) after those changes, as in real time.
        val later = source(g, settingsA, now = T0 + 3_600_000)
        val manifest = later.stageRestore(archive.file)
        assertThat(manifest).isEqualTo(archive.manifest)
        assertThat(PendingRestore.isPending(ctx)).isTrue()

        // "Process restart" without the user's confirmation: nothing happens, it stays pending.
        g.close()
        assertThat(PendingRestore.applyIfPresent(ctx, photosDir = g.files.photosDir)).isFalse()
        assertThat(PendingRestore.status(ctx)).isEqualTo(PendingRestoreStatus.PENDING)
        assertThat(PendingRestore.confirm(ctx, T0 + 3_600_000)).isTrue()
        // "Process restart": close everything, apply before reopening.
        assertThat(PendingRestore.applyIfPresent(ctx, photosDir = g.files.photosDir)).isTrue()
        assertThat(PendingRestore.isPending(ctx)).isFalse()
        assertThat(PendingRestore.applyIfPresent(ctx, photosDir = g.files.photosDir)).isFalse()
        assertThat(File(PendingRestore.previousDir(ctx), FieldTickDatabase.NAME).exists()).isTrue()

        val g2 = TestGraph(db = FieldTickDatabase.build(ctx))
        try {
            val finds = g2.db.findDao().observeNewest().first()
            assertThat(finds.map { it.find.name }).containsExactly("Hot rock")
            assertThat(finds.single().rock!!.score).isEqualTo(42.0)
            assertThat(g2.db.sampleDao().count(rec.sessionId)).isEqualTo(500)
            assertThat(g2.db.sessionDao().get(rec.sessionId)!!.name).isEqualTo("Jáchymov")
            assertThat(g2.spectra.get(finds.single().find.spectrumId!!)!!.counts).isEqualTo(counts)
            assertThat(g2.files.photoFile(photo.name).readBytes()).isEqualTo(ByteArray(5000) { it.toByte() })
            assertThat(g2.files.photoFile(laterPhoto.name).exists()).isFalse()
            assertThat(File(g2.files.deviceSnapshotsDir, snapshot.name).readText()).isEqualTo("alarm1=0.5\n")
            assertThat(File(g2.files.deviceSnapshotsDir, laterSnapshot.name).exists()).isFalse()
            // The replaced generation is kept.
            assertThat(File(PendingRestore.previousDir(ctx), "device-snapshots/${laterSnapshot.name}").readText()).isEqualTo("later")
            val s = g2.db.sessionDao().get(rec.sessionId)!!
            assertThat(s.deviceKey).isEqualTo("RC-110-1")
        } finally {
            g2.close()
        }

        val settingsB = settings("b", PendingRestore.settingsImportFile(ctx))
        assertThat(settingsB.current()).isEqualTo(saved)
        assertThat(settingsB.currentDevice().backgrounds["RC-110-1"]).isEqualTo(DeviceBackground(19.0, 0.25, T0))
        assertThat(PendingRestore.settingsImportFile(ctx).exists()).isFalse()
    }

    @Test fun backupWhileRecordingIsConsistent() = runBlocking<Unit> {
        val g = TestGraph(db = FieldTickDatabase.build(ctx), recorderConfig = app.fieldtick.data.RecorderConfig(flushIntervalMs = 20, flushBatchSize = 5))
        try {
            val rec = g.sessions.startSession("s", "RC-110", "4.15")
            val writer = Thread { repeat(3000) { rec.append(sample(it * 0.5), null); if (it % 50 == 0) Thread.sleep(1) } }
            writer.start()
            val archive = source(g, settings("c")).createBackup(File(ctx.cacheDir, "live.zip"))
            writer.join()
            rec.finish()
            val out = File(ctx.cacheDir, "live-db").apply { deleteRecursively(); mkdirs() }
            ZipFile(archive.file).use { z ->
                z.getInputStream(z.getEntry("database/fieldtick.db")).use { i -> File(out, "x.db").outputStream().use { i.copyTo(it) } }
            }
            val d = SQLiteDatabase.openDatabase(File(out, "x.db").path, null, SQLiteDatabase.OPEN_READONLY)
            d.rawQuery("PRAGMA integrity_check", null).use { it.moveToFirst(); assertThat(it.getString(0)).isEqualTo("ok") }
            d.close()
        } finally {
            g.close()
        }
    }

    @get:Rule
    val migrationHelper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), FieldTickDatabase::class.java)

    /** Backups made by the first release (schema v1) restore and migrate to the current schema. */
    @Test fun v1BackupRestoresAndMigrates() = runBlocking<Unit> {
        val v1Name = "v1-backup-source.db"
        migrationHelper.createDatabase(v1Name, 1).use { db ->
            for ((uuid, bg, ratio) in listOf(Triple("known", 20.0, 6.0), Triple("unknown", 0.0, 0.0))) db.execSQL(
                "INSERT INTO rock_measurements (uuid, wallMs, durationS, netCps, netCpsSigma, grossCps, backgroundCps, ratio, " +
                    "contactMicroSvH, peakCps, deviceSerial, deviceModel, cpsPerMicroSvH, settled, score) " +
                    "VALUES ('$uuid', 1, 60, 100, 2, 120, $bg, $ratio, 1.5, 130, 'RC-110-1', 'RC-110', 77, 1, 1.3)",
            )
        }
        val f = File(ctx.cacheDir, "v1.zip")
        zip(f, mapOf("manifest.json" to manifestJson(dbVersion = 1), "database/fieldtick.db" to ctx.getDatabasePath(v1Name).readBytes()))
        val g = TestGraph(db = FieldTickDatabase.build(ctx))
        assertThat(source(g, settings("v1")).stageRestore(f).dbVersion).isEqualTo(1)
        g.close()
        PendingRestore.confirm(ctx, System.currentTimeMillis())
        assertThat(PendingRestore.applyIfPresent(ctx, photosDir = g.files.photosDir)).isTrue()
        val g2 = TestGraph(db = FieldTickDatabase.build(ctx))
        try {
            val rocks = g2.db.rockDao().observeNewest(false).first().associateBy { it.uuid }
            assertThat(rocks.getValue("known").backgroundKnown).isTrue()
            assertThat(rocks.getValue("unknown").backgroundKnown).isFalse()
        } finally {
            g2.close()
        }
    }

    /** Backups of schema v3 (before the driver layer) restore through the v3 → v4 migration. */
    @Test fun v3BackupRestoresAndMigratesDeviceKeys() = runBlocking<Unit> {
        val v3Name = "v3-backup-source.db"
        migrationHelper.createDatabase(v3Name, 3).use { db ->
            db.execSQL(
                "INSERT INTO sessions (uuid, startWallMs, deviceSerial, deviceModel, firmware, name, note, maxDoseRate, maxCps, " +
                    "sessionDoseMicroSv, distanceM, sampleCount, isPrivate) VALUES ('s3', 1, 'RC-110-1', 'RC-110', '4.15', 'v3', '', 0, 0, 0, 0, 0, 1)",
            )
            db.execSQL(
                "INSERT INTO spectra (uuid, startWallMs, endWallMs, realTimeS, a0, a1, a2, counts, channels, totalCounts, " +
                    "deviceSerial, deviceModel, name, note, isBackground) VALUES ('p3', 1, 600000, 600, -5, 2.9, 0.0004, ?, 2, 3, " +
                    "'RC-110-1', 'RC-110', 'bg', '', 1)",
                arrayOf<Any>(app.fieldtick.data.db.SpectrumCodec.encode(longArrayOf(1, 2))),
            )
        }
        val f = File(ctx.cacheDir, "v3.zip")
        zip(f, mapOf("manifest.json" to manifestJson(dbVersion = 3), "database/fieldtick.db" to ctx.getDatabasePath(v3Name).readBytes()))
        val g = TestGraph(db = FieldTickDatabase.build(ctx))
        assertThat(source(g, settings("v3")).stageRestore(f).dbVersion).isEqualTo(3)
        g.close()
        PendingRestore.confirm(ctx, System.currentTimeMillis())
        assertThat(PendingRestore.applyIfPresent(ctx, photosDir = g.files.photosDir)).isTrue()
        val g2 = TestGraph(db = FieldTickDatabase.build(ctx))
        try {
            val s = g2.db.sessionDao().observeSummaries().first().single().session
            assertThat(s.deviceKey).isEqualTo("RC-110-1")
            assertThat(s.deviceDriver).isEqualTo("radiacode")
            assertThat(s.firmwareBuild).isNull()
            assertThat(g2.spectra.latestBackground("RC-110-1")!!.uuid).isEqualTo("p3")
        } finally {
            g2.close()
        }
    }

    private fun zip(file: File, entries: Map<String, ByteArray>) {
        ZipOutputStream(file.outputStream()).use { z -> entries.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
    }

    private fun manifestJson(dbVersion: Int = 1, format: Int = 1) =
        """{"format":$format,"createdAt":1,"dbVersion":$dbVersion,"sessions":0,"finds":0,"rockMeasurements":0,"spectra":0,"photos":0}""".toByteArray()

    private fun withGraph(block: suspend (BackupSource) -> Unit) = runBlocking {
        val g = TestGraph()
        try { block(source(g, settings("x"))) } finally { g.close() }
    }

    @Test fun zipSlipRejected() = withGraph { src ->
        val f = File(ctx.cacheDir, "evil.zip")
        zip(f, mapOf("manifest.json" to manifestJson(), "photos/../../evil.txt" to byteArrayOf(1)))
        assertThrows(BackupException::class.java) { runBlocking { src.stageRestore(f) } }
        assertThat(File(ctx.filesDir, "evil.txt").exists()).isFalse()
        assertThat(PendingRestore.isPending(ctx)).isFalse()
    }

    @Test fun newerSchemaRejected() = withGraph { src ->
        val f = File(ctx.cacheDir, "new.zip")
        zip(f, mapOf("manifest.json" to manifestJson(dbVersion = 99), "database/fieldtick.db" to byteArrayOf(1)))
        val e = assertThrows(BackupException::class.java) { runBlocking { src.stageRestore(f) } }
        assertThat(e).hasMessageThat().contains("newer")
        assertThat(PendingRestore.isPending(ctx)).isFalse()
    }

    @Test fun garbageRejected() = withGraph { src ->
        val f = File(ctx.cacheDir, "garbage.zip").apply { writeBytes(ByteArray(1000) { (it * 31).toByte() }) }
        assertThrows(BackupException::class.java) { runBlocking { src.stageRestore(f) } }
        val g2 = File(ctx.cacheDir, "nodb.zip")
        zip(g2, mapOf("manifest.json" to manifestJson(), "database/fieldtick.db" to "not sqlite".toByteArray()))
        assertThrows(BackupException::class.java) { runBlocking { src.stageRestore(g2) } }
        assertThat(PendingRestore.isPending(ctx)).isFalse()
    }

    @Test fun incompatibleRoomDatabaseRejected() = withGraph { src ->
        val foreign = File(ctx.cacheDir, "foreign-room.db").apply { delete() }
        val d = SQLiteDatabase.openOrCreateDatabase(foreign.path, null)
        try {
            d.execSQL("CREATE TABLE room_master_table (id TEXT PRIMARY KEY, identity_hash TEXT)")
            d.execSQL("INSERT INTO room_master_table VALUES ('room_master_table', 'not-fieldtick')")
            d.execSQL("PRAGMA user_version = ${FieldTickDatabase.VERSION}")
        } finally {
            d.close()
        }
        val f = File(ctx.cacheDir, "foreign-room.zip")
        zip(f, mapOf("manifest.json" to manifestJson(dbVersion = FieldTickDatabase.VERSION), "database/fieldtick.db" to foreign.readBytes()))
        val e = assertThrows(BackupException::class.java) { runBlocking { src.stageRestore(f) } }
        assertThat(e).hasMessageThat().contains("incompatible")
        assertThat(PendingRestore.isPending(ctx)).isFalse()
    }

    @Test fun cancelPendingRestore() = runBlocking<Unit> {
        val g = TestGraph(db = FieldTickDatabase.build(ctx, "other.db"))
        try {
            val src = source(g, settings("y"))
            val archive = src.createBackup()
            src.stageRestore(archive.file)
            assertThat(src.hasPendingRestore()).isTrue()
            src.cancelPendingRestore()
            assertThat(src.hasPendingRestore()).isFalse()
        } finally {
            g.close()
        }
    }

    @Test fun incompleteStageIsDiscardedWithoutTouchingLiveData() {
        val dbFile = ctx.getDatabasePath(FieldTickDatabase.NAME).apply { parentFile!!.mkdirs(); writeText("original") }
        val photos = File(ctx.filesDir, "photos").apply { mkdirs(); File(this, "p.jpg").writeText("orig photo") }
        val pending = PendingRestore.pendingDir(ctx).apply { mkdirs() }
        File(pending, BackupSource.READY).writeText("{}") // READY but no database/ (crash during cleanup)
        assertThat(PendingRestore.applyIfPresent(ctx, photosDir = photos)).isFalse()
        assertThat(dbFile.readText()).isEqualTo("original")
        assertThat(File(photos, "p.jpg").readText()).isEqualTo("orig photo")
        assertThat(pending.exists()).isFalse()
    }

    @Test fun resumesAfterCrashBetweenSteps() {
        val dbFile = ctx.getDatabasePath(FieldTickDatabase.NAME).apply { parentFile!!.mkdirs() }
        val photos = File(ctx.filesDir, "photos")
        val pending = PendingRestore.pendingDir(ctx).apply { mkdirs() }
        // State after step 1 completed and the process died: originals in pending/old, marker written.
        File(pending, "old").mkdirs()
        File(pending, "old/${FieldTickDatabase.NAME}").writeText("original db")
        File(pending, "old/photos").mkdirs(); File(pending, "old/photos/o.jpg").writeText("o")
        File(pending, "STEP_MOVED_OLD").createNewFile()
        File(pending, "database").mkdirs(); File(pending, BackupSource.DB_ENTRY).writeText("restored db")
        File(pending, "photos").mkdirs(); File(pending, "photos/r.jpg").writeText("r")
        File(pending, BackupSource.READY).writeText("{}")
        assertThat(PendingRestore.applyIfPresent(ctx, photosDir = photos)).isTrue()
        assertThat(dbFile.readText()).isEqualTo("restored db")
        assertThat(File(photos, "r.jpg").exists()).isTrue()
        assertThat(File(photos, "o.jpg").exists()).isFalse()
        val prev = PendingRestore.previousDir(ctx)
        assertThat(File(prev, FieldTickDatabase.NAME).readText()).isEqualTo("original db")
        assertThat(File(prev, "photos/o.jpg").exists()).isTrue()
        assertThat(pending.exists()).isFalse()
    }

    @Test fun failedSwapRollsBackToOriginal() {
        val dbFile = ctx.getDatabasePath(FieldTickDatabase.NAME).apply { parentFile!!.mkdirs(); writeText("original") }
        File(dbFile.path + "-wal").writeText("wal")
        val photos = File(ctx.filesDir, "photos").apply { mkdirs(); File(this, "p.jpg").writeText("orig") }
        val snapshots = File(ctx.filesDir, "device-snapshots").apply { mkdirs(); File(this, "s.txt").writeText("orig snap") }
        val pending = PendingRestore.pendingDir(ctx).apply { mkdirs() }
        File(pending, "database").mkdirs(); File(pending, BackupSource.DB_ENTRY).writeText("restored")
        File(pending, "photos").mkdirs(); File(pending, "photos/r.jpg").writeText("r")
        File(pending, "device-snapshots").mkdirs(); File(pending, "device-snapshots/r.txt").writeText("r")
        File(pending, BackupSource.READY).writeText("{}")
        PendingRestore.confirm(ctx)
        // A non-empty directory where the temp copy should go makes step 2 fail after step 1 moved originals.
        File(dbFile.path + ".restoring").apply { mkdirs(); File(this, "block").writeText("x") }
        assertThat(PendingRestore.applyIfPresent(ctx, photosDir = photos)).isFalse()
        assertThat(dbFile.readText()).isEqualTo("original")
        assertThat(File(dbFile.path + "-wal").readText()).isEqualTo("wal")
        assertThat(File(photos, "p.jpg").readText()).isEqualTo("orig")
        assertThat(File(photos, "r.jpg").exists()).isFalse()
        assertThat(File(snapshots, "s.txt").readText()).isEqualTo("orig snap")
        assertThat(File(snapshots, "r.txt").exists()).isFalse()
        assertThat(pending.exists()).isFalse()
        assertThat(PendingRestore.settingsImportFile(ctx).exists()).isFalse()
    }

    // ---- staged restore safety (no "Later" trap, never over newer data, rollback markers) ----------------

    /** A real FieldTick DB at the live path with one session starting at [sessionStart]. */
    private fun liveDbWithSession(sessionStart: Long) = runBlocking {
        val g = TestGraph(db = FieldTickDatabase.build(ctx))
        val rec = g.sessions.startSession("RC-110-1", "RC-110", "4.15", name = "live")
        rec.finish()
        g.db.openHelper.writableDatabase.execSQL("UPDATE sessions SET startWallMs = $sessionStart, endWallMs = ${sessionStart + 1000}")
        g.close()
    }

    private fun stagePending(stagedAt: Long) {
        val pending = PendingRestore.pendingDir(ctx).apply { deleteRecursively(); mkdirs() }
        File(pending, "database").mkdirs(); File(pending, BackupSource.DB_ENTRY).writeText("restored")
        File(pending, PendingRestore.STAGED_AT).writeText(stagedAt.toString())
        File(pending, BackupSource.READY).writeText("{}")
    }

    @Test fun unconfirmedRestoreNeverAppliesOnAColdStart() {
        val photos = File(ctx.filesDir, "photos")
        val dbFile = ctx.getDatabasePath(FieldTickDatabase.NAME).apply { parentFile!!.mkdirs(); writeText("original") }
        stagePending(stagedAt = 1_000)
        repeat(3) { assertThat(PendingRestore.applyIfPresent(ctx, photosDir = photos, newestLiveDataMs = { null })).isFalse() }
        assertThat(dbFile.readText()).isEqualTo("original")
        assertThat(PendingRestore.status(ctx)).isEqualTo(PendingRestoreStatus.PENDING)
    }

    @Test fun confirmedRestoreIsHeldBackWhenNewerDataWasRecorded() {
        val photos = File(ctx.filesDir, "photos")
        liveDbWithSession(sessionStart = 5_000)
        stagePending(stagedAt = 1_000)
        PendingRestore.confirm(ctx, nowMs = 2_000) // confirmed, but a survey recorded at 5 000 (e.g. restart never happened)
        assertThat(PendingRestore.newestDataMs(ctx.getDatabasePath(FieldTickDatabase.NAME))).isEqualTo(6_000)
        assertThat(PendingRestore.applyIfPresent(ctx, photosDir = photos)).isFalse()
        assertThat(PendingRestore.status(ctx)).isEqualTo(PendingRestoreStatus.BLOCKED)
        assertThat(PendingRestore.blockedByDataAt(ctx)).isEqualTo(6_000)
        // The live database is untouched and still holds the session.
        assertThat(PendingRestore.newestDataMs(ctx.getDatabasePath(FieldTickDatabase.NAME))).isEqualTo(6_000)
        // "Apply anyway" (a fresh confirmation after the data) lets the next start apply it.
        PendingRestore.confirm(ctx, nowMs = 7_000)
        assertThat(PendingRestore.status(ctx)).isEqualTo(PendingRestoreStatus.PENDING)
        assertThat(PendingRestore.applyIfPresent(ctx, photosDir = photos)).isTrue()
        assertThat(ctx.getDatabasePath(FieldTickDatabase.NAME).readText()).isEqualTo("restored")
    }

    @Test fun customMapLayerIsIncludedInRestoreSafetyTimestamp() = runBlocking {
        val g = TestGraph(db = FieldTickDatabase.build(ctx))
        try {
            g.db.customMapLayerDao().insert(
                CustomMapLayerRecord(contentHash = "map", name = "Map", xml = byteArrayOf(1), createdAtWallMs = 9_000),
            )
        } finally {
            g.close()
        }
        assertThat(PendingRestore.newestDataMs(ctx.getDatabasePath(FieldTickDatabase.NAME))).isEqualTo(9_000)
    }

    @Test fun discardKeepsTheLiveDataAndRemovesTheStage() = runBlocking<Unit> {
        val g = TestGraph(db = FieldTickDatabase.build(ctx, "discard.db"))
        try {
            val src = source(g, settings("d"))
            src.stageRestore(src.createBackup().file)
            assertThat(src.pendingRestoreStatus()).isEqualTo(PendingRestoreStatus.PENDING)
            assertThat(File(PendingRestore.pendingDir(ctx), PendingRestore.STAGED_AT).readText()).isEqualTo(T0.toString())
            assertThat(src.cancelPendingRestore()).isTrue()
            assertThat(src.pendingRestoreStatus()).isEqualTo(PendingRestoreStatus.NONE)
            assertThat(PendingRestore.pendingDir(ctx).exists()).isFalse()
        } finally {
            g.close()
        }
    }

    @Test fun rollbackWithoutAnOriginalDatabaseRemovesThePartialRestore() {
        // Fresh install: no database and no photos before the restore.
        val dbFile = ctx.getDatabasePath(FieldTickDatabase.NAME).apply { parentFile!!.mkdirs(); delete() }
        // The photos dir's parent doesn't exist, so moving the restored photos fails *after* the restored DB landed.
        val photos = File(ctx.filesDir, "no-such-parent/photos")
        stagePending(stagedAt = 1_000)
        val pending = PendingRestore.pendingDir(ctx)
        File(pending, "photos").mkdirs(); File(pending, "photos/r.jpg").writeText("r")
        PendingRestore.confirm(ctx, 2_000)
        assertThat(PendingRestore.applyIfPresent(ctx, photosDir = photos, newestLiveDataMs = { null })).isFalse()
        // The half-applied restore is gone: no restored DB without its photos/settings.
        assertThat(dbFile.exists()).isFalse()
        assertThat(PendingRestore.settingsImportFile(ctx).exists()).isFalse()
        assertThat(pending.exists()).isFalse()
    }

    @Test fun originalsAreNeverDeletedWhenTheyCannotBeKept() {
        val dbFile = ctx.getDatabasePath(FieldTickDatabase.NAME).apply { parentFile!!.mkdirs(); writeText("original") }
        val photos = File(ctx.filesDir, "photos").apply { mkdirs(); File(this, "p.jpg").writeText("orig") }
        stagePending(stagedAt = 1_000)
        PendingRestore.confirm(ctx, 2_000)
        // restore_previous can't be replaced: a *file* that can't be deleted stands in for it.
        val previous = PendingRestore.previousDir(ctx).apply { deleteRecursively() }
        previous.mkdirs(); File(previous, "keep").writeText("x")
        previous.setWritable(false)
        try {
            assertThat(PendingRestore.applyIfPresent(ctx, photosDir = photos, newestLiveDataMs = { null })).isTrue()
            val old = File(PendingRestore.pendingDir(ctx), "old")
            if (old.exists()) {
                // Could not keep the generation: the stage is done (READY gone) but the originals survive.
                assertThat(PendingRestore.isPending(ctx)).isFalse()
                assertThat(File(old, FieldTickDatabase.NAME).readText()).isEqualTo("original")
                // The next start never deletes them: it sets them aside (restore_leftover-*), so nothing is wedged.
                assertThat(PendingRestore.applyIfPresent(ctx, photosDir = photos)).isFalse()
                assertThat(PendingRestore.pendingDir(ctx).exists()).isFalse()
                val leftover = ctx.filesDir.listFiles()!!.single { it.name.startsWith("restore_leftover-") }
                assertThat(File(leftover, "old/${FieldTickDatabase.NAME}").readText()).isEqualTo("original")
                assertThat(PendingRestore.cancel(ctx)).isTrue()
                leftover.deleteRecursively()
            } else {
                // The platform let us replace it anyway: the originals are in restore_previous.
                assertThat(File(PendingRestore.previousDir(ctx), FieldTickDatabase.NAME).readText()).isEqualTo("original")
            }
            assertThat(dbFile.readText()).isEqualTo("restored")
        } finally {
            previous.setWritable(true)
        }
    }

    @Test fun interruptedRollbackResumesTheRollbackNotTheRestore() {
        val dbFile = ctx.getDatabasePath(FieldTickDatabase.NAME).apply { parentFile!!.mkdirs() }
        val photos = File(ctx.filesDir, "photos").apply { deleteRecursively() }
        for (phase in listOf("1", "2")) {
            stagePending(stagedAt = 1_000)
            PendingRestore.confirm(ctx, 2_000)
            val pending = PendingRestore.pendingDir(ctx)
            File(pending, "STEP_MOVED_OLD").writeText("db,photos")
            File(pending, "ROLLING_BACK").writeText(phase)
            File(pending, "old/photos").mkdirs(); File(pending, "old/photos/o.jpg").writeText("o")
            if (phase == "1") {
                // Died while moving the partial restore aside: live DB is the partial one, original still in old/.
                dbFile.writeText("partial restore")
                File(pending, "old/${FieldTickDatabase.NAME}").writeText("original db")
            } else {
                // Died after the original DB was already moved back: it must survive (no re-run of step 2).
                dbFile.writeText("original db")
            }
            assertThat(PendingRestore.applyIfPresent(ctx, photosDir = photos, newestLiveDataMs = { null })).isFalse()
            assertThat(dbFile.readText()).isEqualTo("original db")
            assertThat(File(photos, "o.jpg").readText()).isEqualTo("o")
            assertThat(pending.exists()).isFalse()
            photos.deleteRecursively()
        }
    }
}
