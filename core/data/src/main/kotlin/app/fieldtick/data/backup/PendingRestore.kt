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
     */
    fun applyIfPresent(context: Context, dbName: String = FieldTickDatabase.NAME, photosDir: File = File(context.filesDir, FileStore.PHOTOS)): Boolean {
        val pending = pendingDir(context)
        if (!File(pending, BackupSource.READY).isFile) {
            if (pending.exists()) pending.deleteRecursively() // incomplete staging
            return false
        }
        val dbFile = context.getDatabasePath(dbName)
        val previous = previousDir(context)
        try {
            if (!File(pending, MOVED_OLD).exists()) {
                previous.deleteRecursively()
                FileStore.ensureDir(previous)
                for (suffix in DB_SUFFIXES) {
                    val f = File(dbFile.path + suffix)
                    if (f.exists() && !f.renameTo(File(previous, f.name))) f.delete()
                }
                if (photosDir.exists() && !photosDir.renameTo(File(previous, FileStore.PHOTOS))) {
                    throw IOException("Cannot move current photos aside")
                }
                File(pending, MOVED_OLD).createNewFile()
            }
            // Fresh DB (copy then rename so a crash never leaves a half-written database in place).
            dbFile.parentFile?.let(FileStore::ensureDir)
            for (suffix in DB_SUFFIXES.drop(1)) File(dbFile.path + suffix).delete()
            val tmp = File(dbFile.path + ".restoring")
            File(pending, BackupSource.DB_ENTRY).copyTo(tmp, overwrite = true)
            if (dbFile.exists()) dbFile.delete()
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
            pending.deleteRecursively()
            Log.i(TAG, "Backup restored")
            return true
        } catch (e: IOException) {
            Log.e(TAG, "Applying restore failed; will retry on next start", e)
            return false
        }
    }

    private val DB_SUFFIXES = listOf("", "-wal", "-shm", "-journal")
}
