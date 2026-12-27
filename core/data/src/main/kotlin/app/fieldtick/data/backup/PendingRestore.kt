package app.fieldtick.data.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.group.AndroidGroupIdentityWiper
import app.fieldtick.data.group.GroupDataGuard
import app.fieldtick.data.group.GroupDirs
import app.fieldtick.data.group.GroupIdentityWiper
import app.fieldtick.data.storage.FileStore
import java.io.File
import java.io.IOException

/** Where a staged restore stands (see [PendingRestore.status]). */
enum class PendingRestoreStatus {
    /** Nothing staged. */
    NONE,

    /** Staged; applied at the next process start. */
    PENDING,

    /**
     * Staged, but a start refused to apply it: the live database has data newer than the staging (or the
     * last confirmation). Applying would delete that data, so it waits for "Apply anyway" or "Discard".
     */
    BLOCKED,
}

/**
 * Applies a restore staged by [BackupSource.stageRestore]. Must run **before** the Room database and
 * the settings DataStore are opened in this process ([app.fieldtick.data.FieldTickData] does this).
 *
 * The previous database, photos, device-settings snapshots and map layers are moved to `filesDir/restore_previous/` (one
 * generation kept) so
 * a bad restore can be undone manually. Every step is idempotent, so a crash mid-way is resumed on
 * the next start.
 *
 * **Only when asked, never over recent data.** A staged restore is applied only after the user confirmed
 * it ([confirm] writes [CONFIRMED_AT] right before the user-requested restart); an unconfirmed one just
 * waits (the Settings banner offers "Restart now" / "Discard"), so a later cold start — possibly a
 * background start in the middle of a survey — never swaps the data under the user. And if the live
 * database holds a session, sample, find, rock or spectrum newer than the staging ([STAGED_AT]) and the
 * confirmation, the restore is **not** applied: it stays pending, a [BLOCKED] marker is written for the
 * UI, and [applyIfPresent] returns false.
 */
object PendingRestore {
    private const val TAG = "PendingRestore"

    /** Step 1 done: the originals are in `old/`. Its content lists what existed (`db`, `photos`, `snapshots`). */
    private const val MOVED_OLD = "STEP_MOVED_OLD"

    /** Step 2 done: the restored data is live. From here on, never roll back (the originals are only in `old/`). */
    private const val COMMITTED = "STEP_COMMITTED"

    /** Wall time (ms) the restore was staged. */
    internal const val STAGED_AT = "STAGED_AT"

    /** Wall time (ms) the user last confirmed applying it (restart now / apply anyway). */
    private const val CONFIRMED_AT = "CONFIRMED_AT"

    /** A start refused to apply it (newer live data); content = newest live data time, ms. */
    private const val BLOCKED = "BLOCKED"

    /**
     * A rollback is in progress. Content `1`: the partial restore is being moved to `partial/`; `2`: the
     * originals are being moved back from `old/`. A crash mid-rollback resumes the rollback, never step 2.
     */
    private const val ROLLING_BACK = "ROLLING_BACK"
    private const val PARTIAL = "partial"

    fun pendingDir(context: Context): File = File(context.filesDir, "restore_pending")
    fun previousDir(context: Context): File = File(context.filesDir, "restore_previous")

    /** Settings snapshot handed to SettingsRepository after the swap. */
    fun settingsImportFile(context: Context): File = File(context.filesDir, "restore_settings.json")

    fun isPending(context: Context): Boolean = File(pendingDir(context), BackupSource.READY).isFile

    fun status(context: Context): PendingRestoreStatus = when {
        !isPending(context) -> PendingRestoreStatus.NONE
        File(pendingDir(context), BLOCKED).isFile -> PendingRestoreStatus.BLOCKED
        else -> PendingRestoreStatus.PENDING
    }

    /** Newest live-data time that blocked the restore (null unless [status] is BLOCKED). */
    fun blockedByDataAt(context: Context): Long? =
        File(pendingDir(context), BLOCKED).takeIf { it.isFile }?.let { runCatching { it.readText().trim().toLong() }.getOrNull() }

    /**
     * The user asked to apply the staged restore now (call right before restarting the process, after the
     * survey stopped): data up to [nowMs] may be replaced. Clears a [BLOCKED] state. False if nothing is staged.
     */
    fun confirm(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val pending = pendingDir(context)
        if (!File(pending, BackupSource.READY).isFile) return false
        File(pending, CONFIRMED_AT).writeText(nowMs.toString())
        File(pending, BLOCKED).delete()
        return true
    }

    /**
     * Discards a staged restore that was not started. Returns false (keeping it) if an interrupted apply is in
     * progress (`old/` holds the original data, which the next start must finish or roll back).
     */
    fun cancel(context: Context): Boolean {
        val pending = pendingDir(context)
        if (!pending.exists()) return true
        val ready = File(pending, BackupSource.READY).isFile
        if (ready && (File(pending, MOVED_OLD).exists() || File(pending, OLD).exists())) return false
        if (!ready && File(pending, OLD).exists()) return setAsideLeftover(context, pending)
        discard(pending)
        return true
    }

    /**
     * A finished (committed or rolled back) apply left originals in `pending/old/` that could not become
     * `restore_previous`: keep them, but out of the way (`restore_leftover-<ms>/`), so nothing is wedged and
     * nothing is deleted. False only if even that rename fails.
     */
    private fun setAsideLeftover(context: Context, pending: File): Boolean {
        val old = File(pending, OLD)
        if (preserveOld(context, old)) {
            pending.deleteRecursively()
            return true
        }
        val aside = File(context.filesDir, "restore_leftover-${System.currentTimeMillis()}")
        return if (pending.renameTo(aside)) {
            Log.w(TAG, "Kept previous data in ${aside.path}")
            true
        } else {
            Log.e(TAG, "Leftover original data in ${old.path}; keeping it")
            false
        }
    }

    /**
     * Performs the staged swap if one is pending. Returns true if a restore was applied.
     * Blocking file I/O; called once at process start.
     *
     * Algorithm (each step idempotent, so a crash mid-way resumes on the next start):
     * 0. Wait (keep pending) until the user confirmed; refuse (keep pending, mark [BLOCKED]) if the live data
     *    is newer than staging/confirmation.
     * 1. Move the live DB files, photos and device snapshots into `pending/old/`, then write the `STEP_MOVED_OLD`
     *    marker listing what existed.
     * 2. Copy the staged DB into place (copy + atomic rename), move staged photos, device snapshots and settings
     *    into place, then write `STEP_COMMITTED`. An archive without device snapshots (older backups) restores
     *    to none, like an archive without photos; the replaced ones stay in `restore_previous/`.
     * 3. Commit: `pending/old/` becomes `restore_previous/`; then `READY` is deleted first, then the rest.
     *    If `old/` can't be kept as `restore_previous/`, only `READY` is deleted: `old/` stays in the pending
     *    dir and is retried on the next start — the originals are never deleted.
     * On a failure before the commit, the original files are moved back and the staged restore is
     * discarded, so the app always opens either the complete original or the complete restored data.
     *
     * @param newestLiveDataMs newest timestamp in the live database (null = no database / unknown).
     */
    fun applyIfPresent(
        context: Context,
        dbName: String = FieldTickDatabase.NAME,
        photosDir: File = File(context.filesDir, FileStore.PHOTOS),
        newestLiveDataMs: (File) -> Long? = ::newestDataMs,
        snapshotsDir: File = File(context.filesDir, FileStore.DEVICE_SNAPSHOTS),
        layersDir: File = File(context.filesDir, FileStore.MAP_LAYERS),
        voiceDir: File = File(context.filesDir, FileStore.VOICE_NOTES),
        groupWiper: GroupIdentityWiper = AndroidGroupIdentityWiper(context),
    ): Boolean {
        val pending = pendingDir(context)
        val ready = File(pending, BackupSource.READY)
        val old = File(pending, OLD)
        if (!ready.isFile) {
            if (pending.exists()) {
                if (old.exists()) {
                    // A finished apply whose originals could not be kept yet: retry, never delete them.
                    setAsideLeftover(context, pending)
                } else {
                    pending.deleteRecursively() // incomplete staging, nothing was touched yet
                }
            }
            return false
        }
        val dbFile = context.getDatabasePath(dbName)
        val moved = File(pending, MOVED_OLD)
        val committed = File(pending, COMMITTED)
        if (File(pending, ROLLING_BACK).exists()) {
            // A rollback was interrupted: finish it (never re-run step 2 over the originals).
            rollback(dbFile, photosDir, snapshotsDir, layersDir, voiceDir, old, moved, pending)
            settingsImportFile(context).delete()
            finish(context, pending, old)
            return false
        }
        if (!committed.exists()) {
            try {
                if (!File(pending, BackupSource.DB_ENTRY).isFile) throw IOException("Staged database missing")
                // Step 0: only when the user asked for it, and never over data recorded after that.
                if (!moved.exists()) {
                    val confirmedAt = readLong(File(pending, CONFIRMED_AT))
                    if (confirmedAt == null) {
                        Log.i(TAG, "Staged restore waits for the user's confirmation")
                        return false
                    }
                    val newest = runCatching { newestLiveDataMs(dbFile) }.getOrNull()
                    val threshold = maxOf(readLong(File(pending, STAGED_AT)) ?: ready.lastModified(), confirmedAt)
                    if (newest != null && newest > threshold) {
                        Log.w(TAG, "Restore postponed: live data at $newest is newer than staging/confirmation at $threshold")
                        // Best effort: a failed marker write must not discard the stage the user confirmed.
                        runCatching { File(pending, BLOCKED).writeText(newest.toString()) }
                        return false
                    }
                }
                // Step 1: move originals aside, recording what existed.
                if (!moved.exists()) {
                    FileStore.ensureDir(old)
                    val hadDb = dbFile.exists()
                    val hadPhotos = photosDir.exists()
                    val hadSnapshots = snapshotsDir.exists()
                    val hadLayers = layersDir.exists()
                    val hadVoice = voiceDir.exists()
                    for (suffix in DB_SUFFIXES) {
                        val f = File(dbFile.path + suffix)
                        if (f.exists() && !f.renameTo(File(old, f.name))) throw IOException("Cannot move ${f.name} aside")
                    }
                    if (hadPhotos && !photosDir.renameTo(File(old, FileStore.PHOTOS))) {
                        throw IOException("Cannot move current photos aside")
                    }
                    if (hadSnapshots && !snapshotsDir.renameTo(File(old, FileStore.DEVICE_SNAPSHOTS))) {
                        throw IOException("Cannot move current device snapshots aside")
                    }
                    if (hadLayers && !layersDir.renameTo(File(old, FileStore.MAP_LAYERS))) {
                        throw IOException("Cannot move current map layers aside")
                    }
                    if (hadVoice && !voiceDir.renameTo(File(old, FileStore.VOICE_NOTES))) {
                        throw IOException("Cannot move current voice notes aside")
                    }
                    moved.writeText(
                        listOfNotNull(
                            if (hadDb) "db" else null, if (hadPhotos) "photos" else null,
                            if (hadSnapshots) "snapshots" else null, if (hadLayers) "layers" else null,
                            if (hadVoice) "voice" else null,
                        )
                            .joinToString(","),
                    )
                }
                // Step 2: put the restored data in place.
                dbFile.parentFile?.let(FileStore::ensureDir)
                for (suffix in DB_SUFFIXES.drop(1)) File(dbFile.path + suffix).delete()
                val tmp = File(dbFile.path + ".restoring")
                File(pending, BackupSource.DB_ENTRY).copyTo(tmp, overwrite = true)
                if (dbFile.exists() && !dbFile.delete()) throw IOException("Cannot replace database")
                if (!tmp.renameTo(dbFile)) throw IOException("Cannot move restored database into place")

                val newPhotos = File(pending, BackupSource.PHOTOS_PREFIX.trimEnd('/'))
                if (newPhotos.isDirectory) {
                    if (photosDir.exists()) photosDir.deleteRecursively()
                    if (!newPhotos.renameTo(photosDir)) throw IOException("Cannot move restored photos into place")
                }
                FileStore.ensureDir(photosDir)

                val newSnapshots = File(pending, BackupSource.DEVICE_SNAPSHOTS_PREFIX.trimEnd('/'))
                // Like photos: only when still staged, so a resumed step 2 never deletes snapshots already moved in.
                if (newSnapshots.isDirectory) {
                    if (snapshotsDir.exists()) snapshotsDir.deleteRecursively()
                    if (!newSnapshots.renameTo(snapshotsDir)) throw IOException("Cannot move restored device snapshots into place")
                }

                val newLayers = File(pending, BackupSource.MAP_LAYERS_PREFIX.trimEnd('/'))
                if (newLayers.isDirectory) {
                    if (layersDir.exists()) layersDir.deleteRecursively()
                    if (!newLayers.renameTo(layersDir)) throw IOException("Cannot move restored map layers into place")
                }

                // An archive without voice notes (older backups) restores to none, like one without photos.
                val newVoice = File(pending, BackupSource.VOICE_NOTES_PREFIX.trimEnd('/'))
                if (newVoice.isDirectory) {
                    if (voiceDir.exists()) voiceDir.deleteRecursively()
                    if (!newVoice.renameTo(voiceDir)) throw IOException("Cannot move restored voice notes into place")
                }

                val settings = File(pending, BackupSource.SETTINGS)
                if (settings.isFile) {
                    val target = settingsImportFile(context)
                    target.delete()
                    if (!settings.renameTo(target)) settings.copyTo(target, overwrite = true)
                }

                // In-app energy calibrations are merged into this device's file, never replaced (and a failure here must
                // not fail the restore: the data is additive and the archive's copy is still in the backup file).
                val calibration = File(pending, BackupSource.CALIBRATION)
                if (calibration.isFile && readCalibrationFormat(pending) <= BackupSource.CALIBRATION_FORMAT) {
                    val merged = EnergyCalibrationBackup.mergeInto(File(context.filesDir, EnergyCalibrationBackup.FILE_NAME), calibration)
                    if (!merged) Log.w(TAG, "Energy calibrations of the backup could not be merged")
                }
                if (!committed.createNewFile() && !committed.exists()) throw IOException("Cannot write commit marker")
            } catch (e: Exception) {
                Log.e(TAG, "Applying restore failed; rolling back to the original data", e)
                rollback(dbFile, photosDir, snapshotsDir, layersDir, voiceDir, old, moved, pending)
                settingsImportFile(context).takeIf { moved.exists() }?.delete()
                finish(context, pending, old)
                return false
            }
        }
        // A restored phone is a new group member: no group rows, keys or identity may survive (seq/nonce reuse). The replaced
        // database (kept in old/ for a manual undo, with its WAL beside it) loses its group data too.
        GroupDataGuard.purgeAfterRestore(dbFile, GroupDirs(context), groupWiper, previousDbFile = File(old, dbFile.name))
        // Step 3: commit.
        finish(context, pending, old)
        Log.i(TAG, "Backup restored")
        return true
    }

    /**
     * Keeps [old] as `restore_previous`, then removes the pending dir. If [old] can't be kept, only READY is
     * removed (the stage is done) and the originals stay in the pending dir for the next start.
     */
    private fun finish(context: Context, pending: File, old: File) {
        if (preserveOld(context, old)) {
            discard(pending)
        } else {
            File(pending, BackupSource.READY).delete()
            Log.e(TAG, "Could not keep the previous data generation; left it in ${old.path}")
        }
    }

    /**
     * Moves the original files in [old] back into place. Without the `STEP_MOVED_OLD` marker nothing was
     * replaced yet (step 1 was interrupted), so whatever is live is original. With it, the live files belong
     * to the partial restore: phase 1 moves them into `partial/` (dropped with the pending dir), phase 2 moves
     * the originals back. The phase is recorded in [ROLLING_BACK], so a crash mid-rollback resumes the rollback
     * at the right phase — originals already moved back are never mistaken for the partial restore.
     */
    private fun rollback(dbFile: File, photosDir: File, snapshotsDir: File, layersDir: File, voiceDir: File, old: File, movedMarker: File, pending: File) {
        File(dbFile.path + ".restoring").delete()
        val marker = File(pending, ROLLING_BACK)
        if (!movedMarker.exists() && !marker.exists()) {
            restoreFromOld(dbFile, photosDir, snapshotsDir, layersDir, voiceDir, old)
            return
        }
        if (readLong(marker) != 2L) {
            marker.writeText("1")
            val partial = File(pending, PARTIAL).also(FileStore::ensureDir)
            for (suffix in DB_SUFFIXES) {
                val f = File(dbFile.path + suffix)
                if (f.exists() && !f.renameTo(File(partial, f.name))) f.delete()
            }
            if (photosDir.exists() && !photosDir.renameTo(File(partial, FileStore.PHOTOS))) photosDir.deleteRecursively()
            if (snapshotsDir.exists() && !snapshotsDir.renameTo(File(partial, FileStore.DEVICE_SNAPSHOTS))) snapshotsDir.deleteRecursively()
            if (layersDir.exists() && !layersDir.renameTo(File(partial, FileStore.MAP_LAYERS))) layersDir.deleteRecursively()
            if (voiceDir.exists() && !voiceDir.renameTo(File(partial, FileStore.VOICE_NOTES))) voiceDir.deleteRecursively()
            marker.writeText("2")
        }
        restoreFromOld(dbFile, photosDir, snapshotsDir, layersDir, voiceDir, old)
    }

    private fun restoreFromOld(dbFile: File, photosDir: File, snapshotsDir: File, layersDir: File, voiceDir: File, old: File) {
        for (suffix in DB_SUFFIXES) {
            val saved = File(old, dbFile.name + suffix)
            if (saved.exists()) {
                File(dbFile.path + suffix).delete()
                if (!saved.renameTo(File(dbFile.path + suffix))) Log.e(TAG, "Rollback could not restore ${saved.name}")
            }
        }
        val savedPhotos = File(old, FileStore.PHOTOS)
        if (savedPhotos.exists()) {
            photosDir.deleteRecursively()
            if (!savedPhotos.renameTo(photosDir)) Log.e(TAG, "Rollback could not restore photos")
        }
        val savedSnapshots = File(old, FileStore.DEVICE_SNAPSHOTS)
        if (savedSnapshots.exists()) {
            snapshotsDir.deleteRecursively()
            if (!savedSnapshots.renameTo(snapshotsDir)) Log.e(TAG, "Rollback could not restore device snapshots")
        }
        val savedLayers = File(old, FileStore.MAP_LAYERS)
        if (savedLayers.exists()) {
            layersDir.deleteRecursively()
            if (!savedLayers.renameTo(layersDir)) Log.e(TAG, "Rollback could not restore map layers")
        }
        val savedVoice = File(old, FileStore.VOICE_NOTES)
        if (savedVoice.exists()) {
            voiceDir.deleteRecursively()
            if (!savedVoice.renameTo(voiceDir)) Log.e(TAG, "Rollback could not restore voice notes")
        }
    }

    /** Keeps whatever is left in [old] as the single `restore_previous` generation. False if it could not. */
    private fun preserveOld(context: Context, old: File): Boolean {
        if (!old.exists()) return true
        if (old.list().isNullOrEmpty()) return old.delete() || !old.exists()
        val previous = previousDir(context)
        previous.deleteRecursively()
        return old.renameTo(previous)
    }

    /** Deletes the pending dir with READY removed first, so a crash mid-delete is never mistaken for a valid stage. */
    private fun discard(pending: File) {
        File(pending, BackupSource.READY).delete()
        pending.deleteRecursively()
    }

    /** `calibrationFormat` of the staged manifest (READY holds it); 0 when unreadable, so an unknown future format is skipped only when it says so. */
    private fun readCalibrationFormat(pending: File): Int =
        runCatching { org.json.JSONObject(File(pending, BackupSource.READY).readText()).optInt("calibrationFormat") }.getOrDefault(0)

    private fun readLong(f: File): Long? = if (f.isFile) runCatching { f.readText().trim().toLong() }.getOrNull() else null

    /**
     * Newest timestamp of user data in the database file [db] (sessions, samples, finds, rocks, spectra,
     * custom map layers), or null if there is no readable FieldTick database. Opened read-write (WAL needs
     * `-shm`) but never written.
     */
    fun newestDataMs(db: File): Long? {
        if (!db.isFile || !hasSqliteHeader(db)) return null
        val d = try {
            // No-op error handler: the default one *deletes* a database it finds corrupt.
            SQLiteDatabase.openDatabase(db.path, null, SQLiteDatabase.OPEN_READWRITE) { _ -> }
        } catch (e: Exception) {
            Log.w(TAG, "Live database unreadable; treating as no data", e)
            return null
        }
        try {
            var newest: Long? = null
            for (q in NEWEST_QUERIES) {
                val v = try {
                    d.rawQuery(q, null).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }
                } catch (e: Exception) {
                    null // table missing in an old/foreign schema
                }
                if (v != null && (newest == null || v > newest)) newest = v
            }
            return newest
        } finally {
            d.close()
        }
    }

    private fun hasSqliteHeader(f: File): Boolean = runCatching {
        val magic = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
        val head = ByteArray(magic.size)
        f.inputStream().use { it.read(head) } == magic.size && head.contentEquals(magic)
    }.getOrDefault(false)

    private val NEWEST_QUERIES = listOf(
        "SELECT MAX(startWallMs) FROM sessions",
        "SELECT MAX(endWallMs) FROM sessions",
        "SELECT MAX(wallMs) FROM samples",
        "SELECT MAX(wallMs) FROM finds",
        "SELECT MAX(wallMs) FROM rock_measurements",
        "SELECT MAX(endWallMs) FROM spectra",
        "SELECT MAX(createdAtWallMs) FROM custom_map_layers",
        "SELECT MAX(wallMs) FROM check_runs",
        "SELECT MAX(createdAtWallMs) FROM voice_notes",
    )

    private const val OLD = "old"
    private val DB_SUFFIXES = listOf("", "-wal", "-shm", "-journal")
}
