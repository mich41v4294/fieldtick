package app.fieldtick.data.backup

import android.content.Context
import android.util.Log
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.storage.FileStore
import java.io.File
import java.io.IOException

/**
 * Applies a restore staged by [BackupSource.stageRestore]. Must run **before** the Room database and
 * the settings DataStore are opened in this process ([app.fieldtick.data.FieldTickData] does this).
 *
 * The previous database and photos are moved to `filesDir/restore_previous/` (one generation kept) so
 * a bad restore can be undone manually. Every step is idempotent, so a crash mid-way is resumed on
 * the next start.
 */
object PendingRestore {
    private const val TAG = "PendingRestore"
    private const val MOVED_OLD = "STEP_MOVED_OLD"

    fun pendingDir(context: Context): File = File(context.filesDir, "restore_pending")
    fun previousDir(context: Context): File = File(context.filesDir, "restore_previous")

    /** Settings snapshot handed to SettingsRepository after the swap. */
    fun settingsImportFile(context: Context): File = File(context.filesDir, "restore_settings.json")

    fun isPending(context: Context): Boolean = File(pendingDir(context), BackupSource.READY).isFile

    /**
     * Performs the staged swap if one is pending. Returns true if a restore was applied.
     * Blocking file I/O; called once at process start.
     *
     * Algorithm (each step idempotent, so a crash mid-way resumes on the next start):
     * 1. Move the live DB files and photos into `pending/old/`, then write the `STEP_MOVED_OLD` marker.
     * 2. Copy the staged DB into place (copy + atomic rename), move staged photos and settings into place.
     * 3. Commit: `pending/old/` becomes `restore_previous/`; `READY` is deleted first, then the rest.
     * On any failure the original files are moved back and the staged restore is discarded, so the app
     * always opens either the complete original or the complete restored data — never an empty DB.
     */
    fun applyIfPresent(context: Context, dbName: String = FieldTickDatabase.NAME, photosDir: File = File(context.filesDir, FileStore.PHOTOS)): Boolean {
        val pending = pendingDir(context)
        val ready = File(pending, BackupSource.READY)
        if (!ready.isFile) {
            if (pending.exists()) pending.deleteRecursively() // incomplete staging, nothing was touched yet
            return false
        }
        val dbFile = context.getDatabasePath(dbName)
        val old = File(pending, OLD)
        val moved = File(pending, MOVED_OLD)
        try {
            if (!File(pending, BackupSource.DB_ENTRY).isFile) throw IOException("Staged database missing")
            // Step 1: move originals aside.
            if (!moved.exists()) {
                FileStore.ensureDir(old)
                for (suffix in DB_SUFFIXES) {
                    val f = File(dbFile.path + suffix)
                    if (f.exists() && !f.renameTo(File(old, f.name))) throw IOException("Cannot move ${f.name} aside")
                }
                if (photosDir.exists() && !photosDir.renameTo(File(old, FileStore.PHOTOS))) {
                    throw IOException("Cannot move current photos aside")
                }
                if (!moved.createNewFile() && !moved.exists()) throw IOException("Cannot write restore marker")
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

            val settings = File(pending, BackupSource.SETTINGS)
            if (settings.isFile) {
                val target = settingsImportFile(context)
                target.delete()
                if (!settings.renameTo(target)) settings.copyTo(target, overwrite = true)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Applying restore failed; rolling back to the original data", e)
            rollback(dbFile, photosDir, old, stepOneComplete = moved.exists())
            preserveOld(context, old)
            discard(pending)
            return false
        }
        // Step 3: commit.
        preserveOld(context, old)
        discard(pending)
        Log.i(TAG, "Backup restored")
        return true
    }

    /** Moves any original files still in [old] back into place. */
    private fun rollback(dbFile: File, photosDir: File, old: File, stepOneComplete: Boolean) {
        File(dbFile.path + ".restoring").delete()
        // Live files belong to the (partial) restore only if step 1 completed AND the originals are still
        // here to replace them; otherwise (e.g. a resumed commit) the live data is the only copy — keep it.
        if (stepOneComplete && File(old, dbFile.name).exists()) {
            for (suffix in DB_SUFFIXES) File(dbFile.path + suffix).delete()
        }
        if (stepOneComplete && File(old, FileStore.PHOTOS).exists()) photosDir.deleteRecursively()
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
    }

    /** Keeps whatever is left in [old] as the single `restore_previous` generation. */
    private fun preserveOld(context: Context, old: File) {
        if (!old.exists() || old.list().isNullOrEmpty()) return
        val previous = previousDir(context)
        previous.deleteRecursively()
        if (!old.renameTo(previous)) Log.e(TAG, "Could not keep previous data generation")
    }

    /** Deletes the pending dir with READY removed first, so a crash mid-delete is never mistaken for a valid stage. */
    private fun discard(pending: File) {
        File(pending, BackupSource.READY).delete()
        pending.deleteRecursively()
    }

    private const val OLD = "old"
    private val DB_SUFFIXES = listOf("", "-wal", "-shm", "-journal")
}
