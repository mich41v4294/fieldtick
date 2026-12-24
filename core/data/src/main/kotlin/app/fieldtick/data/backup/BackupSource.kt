package app.fieldtick.data.backup

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.settings.SettingsRepository
import app.fieldtick.data.storage.FileStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Describes a backup archive (stored as `manifest.json` inside it). */
data class BackupManifest(
    val format: Int,
    val createdAt: Long,
    val dbVersion: Int,
    val sessions: Int,
    val finds: Int,
    val rockMeasurements: Int,
    val spectra: Int,
    val photos: Int,
    /** Device-settings snapshot files in the archive (0 for archives written before they were backed up). */
    val deviceSnapshots: Int = 0,
)

/** A created backup file plus its manifest. */
data class BackupArchive(val file: File, val manifest: BackupManifest)

/** Thrown when an archive cannot be restored (corrupt, foreign, too new, unsafe paths). */
class BackupException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Produces and restores FieldTick backup zips (database + photos + settings). Transport-agnostic:
 * the Drive [BackupManager] (later) and the SAF export both use this.
 *
 * Archive layout:
 * ```
 * manifest.json            BackupManifest
 * database/fieldtick.db    consistent snapshot (VACUUM INTO; fallback: WAL checkpoint + copy)
 * settings.json            SettingsRepository.exportSnapshot()
 * photos/<name>            find photos
 * device-snapshots/<name>  device-settings snapshot files (flat; added with DB v4, absent in older archives)
 * ```
 *
 * Restore is **staged**: [stageRestore] validates and unpacks into a pending directory; the swap is
 * performed by [PendingRestore.applyIfPresent] on the next process start, before the database opens.
 * The caller should restart the process (or ask the user to) after a successful stage.
 */
class BackupSource internal constructor(
    private val context: Context,
    private val db: FieldTickDatabase,
    private val settings: SettingsRepository,
    private val files: FileStore,
    private val io: CoroutineDispatcher,
    private val nowWallMs: () -> Long = System::currentTimeMillis,
) {
    private val stageMutex = Mutex()

    /** Writes a backup zip (default: a timestamped file in [FileStore.backupsDir]). */
    suspend fun createBackup(target: File? = null): BackupArchive = withContext(io) {
        val now = nowWallMs()
        val out = target ?: files.newBackupFile("fieldtick-backup-${stamp(now)}.zip")
        out.parentFile?.let(FileStore::ensureDir)
        val work = File(files.backupsDir, ".work-${System.nanoTime()}").apply { FileStore.ensureDir(this) }
        try {
            val dbCopy = File(work, DB_ENTRY_NAME)
            snapshotDatabase(dbCopy)
            val counts = countRows(dbCopy)
            val settingsJson = settings.exportSnapshot()
            val photos = flatFiles(files.photosDir)
            val snapshots = flatFiles(files.deviceSnapshotsDir)
            val manifest = BackupManifest(
                format = FORMAT, createdAt = now, dbVersion = FieldTickDatabase.VERSION,
                sessions = counts[0], finds = counts[1], rockMeasurements = counts[2], spectra = counts[3],
                photos = photos.size, deviceSnapshots = snapshots.size,
            )
            val tmp = File(out.path + ".part")
            ZipOutputStream(BufferedOutputStream(FileOutputStream(tmp))).use { zip ->
                zip.putNextEntry(ZipEntry(MANIFEST))
                zip.write(manifest.toJson().toByteArray())
                zip.closeEntry()
                zip.putNextEntry(ZipEntry(DB_ENTRY))
                dbCopy.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
                zip.putNextEntry(ZipEntry(SETTINGS))
                zip.write(settingsJson.toByteArray())
                zip.closeEntry()
                for ((prefix, list) in listOf(PHOTOS_PREFIX to photos, DEVICE_SNAPSHOTS_PREFIX to snapshots)) {
                    for (p in list) {
                        // A file deleted while backing up is simply skipped (opened before its entry is written).
                        val input = try { p.inputStream() } catch (_: java.io.FileNotFoundException) { continue }
                        input.use {
                            zip.putNextEntry(ZipEntry(prefix + p.name).apply { time = p.lastModified() })
                            it.copyTo(zip)
                            zip.closeEntry()
                        }
                    }
                }
            }
            if (out.exists()) out.delete()
            if (!tmp.renameTo(out)) throw IOException("Cannot move backup into place: $out")
            BackupArchive(out, manifest)
        } finally {
            File(out.path + ".part").delete()
            work.deleteRecursively()
        }
    }

    /** Validates [zip] and stages it for restore on next start. Returns its manifest. */
    suspend fun stageRestore(zip: File): BackupManifest = stageMutex.withLock {
        withContext(io) { zip.inputStream().use { stageFrom(it) } }
    }

    /** Same as [stageRestore] for a stream (SAF document, Drive download). The stream is not closed. */
    suspend fun stageRestore(input: InputStream): BackupManifest = stageMutex.withLock {
        withContext(io) { stageFrom(input) }
    }

    /**
     * Last modification of the live data on disk (database + WAL, photos), epoch ms; 0 if none. Used to
     * tell whether an archive snapshotted earlier is stale.
     */
    fun lastLocalChangeWallMs(): Long {
        val name = db.openHelper.databaseName
        val dbFiles = if (name == null) emptyList() else listOf("", "-wal").map { File(context.getDatabasePath(name).path + it) }
        val dirs = listOf(files.photosDir, files.deviceSnapshotsDir)
        val dirFiles = dirs.flatMap { it.listFiles()?.toList().orEmpty() }
        return (dbFiles + dirs + dirFiles).filter { it.exists() }.maxOfOrNull { it.lastModified() } ?: 0L
    }

    /** Plain files directly in [dir] with safe names (none if it does not exist). */
    private fun flatFiles(dir: File): List<File> =
        (dir.listFiles() ?: emptyArray()).filter { it.isFile && FileStore.isSafeName(it.name) }

    /** True if a validated restore is waiting for the next process start. */
    fun hasPendingRestore(): Boolean = PendingRestore.isPending(context)

    /** NONE / PENDING / BLOCKED (a start refused it because newer data was recorded since). */
    fun pendingRestoreStatus(): PendingRestoreStatus = PendingRestore.status(context)

    /** When BLOCKED: the newest data recorded after staging (that applying would remove), epoch ms. */
    fun pendingRestoreBlockedAt(): Long? = PendingRestore.blockedByDataAt(context)

    /**
     * The user chose to apply the staged restore now: call right before restarting the process (after the
     * survey stopped). Data recorded until now may be replaced; clears a BLOCKED state.
     */
    fun confirmPendingRestore(): Boolean = PendingRestore.confirm(context, nowWallMs())

    /** Discards a staged (not yet applied) restore. False if an interrupted apply must finish first. */
    fun cancelPendingRestore(): Boolean = PendingRestore.cancel(context)

    private fun stageFrom(input: InputStream): BackupManifest {
        val staging = File(context.filesDir, "restore_staging")
        staging.deleteRecursively()
        FileStore.ensureDir(staging)
        try {
            unzipSafely(input, staging)
            val manifestFile = File(staging, MANIFEST)
            if (!manifestFile.isFile) throw BackupException("Not a FieldTick backup (no manifest)")
            val manifest = try {
                parseManifest(manifestFile.readText())
            } catch (e: Exception) {
                throw BackupException("Corrupt backup manifest", e)
            }
            if (manifest.format > FORMAT) throw BackupException("Backup format ${manifest.format} is newer than this app supports")
            if (manifest.dbVersion > FieldTickDatabase.VERSION) {
                throw BackupException("Backup is from a newer app version (database v${manifest.dbVersion}); update the app first")
            }
            val dbFile = File(staging, DB_ENTRY)
            if (!dbFile.isFile) throw BackupException("Backup has no database")
            validateDatabase(dbFile)
            File(staging, PendingRestore.STAGED_AT).writeText(nowWallMs().toString())
            File(staging, READY).writeText(manifest.toJson())
            val pending = PendingRestore.pendingDir(context)
            // An interrupted apply (originals in pending/old) must finish first; never delete those originals.
            if (!PendingRestore.cancel(context)) throw IOException("A previous restore is still being applied; restart the app first")
            pending.deleteRecursively()
            if (!staging.renameTo(pending)) throw IOException("Cannot stage restore")
            return manifest
        } catch (e: Exception) {
            staging.deleteRecursively()
            throw if (e is IOException) e else BackupException("Restore failed: ${e.message}", e)
        }
    }

    private fun unzipSafely(input: InputStream, dest: File) {
        val root = dest.canonicalFile
        var total = 0L
        val zis = ZipInputStream(input)
        while (true) {
            val entry = zis.nextEntry ?: break
            val name = entry.name
            if (name.startsWith("/") || name.startsWith("\\") || name.split('/', '\\').any { it == ".." }) {
                throw BackupException("Unsafe path in backup: $name")
            }
            val allowed = name == MANIFEST || name == DB_ENTRY || name == SETTINGS ||
                (name.startsWith(PHOTOS_PREFIX) && FileStore.isSafeName(name.removePrefix(PHOTOS_PREFIX))) ||
                (name.startsWith(DEVICE_SNAPSHOTS_PREFIX) && FileStore.isSafeName(name.removePrefix(DEVICE_SNAPSHOTS_PREFIX)))
            if (entry.isDirectory || !allowed) {
                zis.closeEntry()
                continue // ignore unknown entries (forward compatible)
            }
            val target = File(root, name).canonicalFile
            if (!target.path.startsWith(root.path + File.separator)) throw BackupException("Unsafe path in backup: $name")
            target.parentFile?.let(FileStore::ensureDir)
            FileOutputStream(target).use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = zis.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_UNCOMPRESSED) throw BackupException("Backup too large")
                    out.write(buf, 0, n)
                }
            }
            zis.closeEntry()
        }
    }

    private fun snapshotDatabase(dest: File) {
        dest.delete()
        val sdb = db.openHelper.writableDatabase
        try {
            // Consistent snapshot even while the recorder is writing (read transaction under WAL).
            sdb.execSQL("VACUUM INTO ?", arrayOf<Any>(dest.absolutePath))
            return
        } catch (e: Exception) {
            Log.w(TAG, "VACUUM INTO failed, falling back to checkpoint+copy", e)
            dest.delete()
        }
        val name = db.openHelper.databaseName ?: throw IOException("In-memory database without VACUUM INTO support")
        sdb.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
        context.getDatabasePath(name).copyTo(dest, overwrite = true)
    }

    private fun countRows(dbFile: File): IntArray {
        val d = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            return arrayOf("sessions", "finds", "rock_measurements", "spectra").map { t ->
                d.rawQuery("SELECT COUNT(*) FROM $t", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
            }.toIntArray()
        } finally {
            d.close()
        }
    }

    private fun validateDatabase(dbFile: File) {
        val d = try {
            SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY)
        } catch (e: Exception) {
            throw BackupException("Backup database cannot be opened", e)
        }
        try {
            val version = d.rawQuery("PRAGMA user_version", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
            if (version < 1 || version > FieldTickDatabase.VERSION) throw BackupException("Unsupported database version $version")
            val hasRoom = d.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='room_master_table'", null)
                .use { it.moveToFirst() }
            if (!hasRoom) throw BackupException("Not a FieldTick database")
            val integrity = d.rawQuery("PRAGMA integrity_check", null).use { c -> if (c.moveToFirst()) c.getString(0) else null }
            if (integrity != "ok") throw BackupException("Backup database is corrupt: $integrity")
        } finally {
            d.close()
        }
        validateWithRoom(dbFile)
    }

    /**
     * SQLite's header check cannot tell a FieldTick database from a foreign Room database (or a database
     * whose schema does not match this app). Open a copy through Room's own open helper so Room performs
     * its identity-hash check and any required migrations before the staged file is allowed to replace the
     * live database. The copy is deliberate: validating an old backup must not migrate the staged archive.
     */
    private fun validateWithRoom(dbFile: File) {
        val validation = File(context.cacheDir, "restore-validation-${System.nanoTime()}.db")
        try {
            dbFile.copyTo(validation, overwrite = true)
            val roomContext = object : ContextWrapper(context) {
                override fun getApplicationContext(): Context = this
                override fun getDatabasePath(name: String): File = validation
            }
            val room = FieldTickDatabase.build(roomContext)
            try {
                room.openHelper.writableDatabase
            } finally {
                room.close()
            }
        } catch (e: Exception) {
            throw BackupException("Backup database is incompatible with this app: ${e.message}", e)
        } finally {
            validation.delete()
            for (suffix in listOf("-wal", "-shm", "-journal")) File(validation.path + suffix).delete()
        }
    }

    internal companion object {
        private const val TAG = "BackupSource"
        const val FORMAT = 1
        const val MANIFEST = "manifest.json"
        const val DB_ENTRY_NAME = "fieldtick.db"
        const val DB_ENTRY = "database/$DB_ENTRY_NAME"
        const val SETTINGS = "settings.json"
        const val PHOTOS_PREFIX = "photos/"
        const val DEVICE_SNAPSHOTS_PREFIX = "${FileStore.DEVICE_SNAPSHOTS}/"
        const val READY = "READY"
        const val MAX_UNCOMPRESSED = 8L * 1024 * 1024 * 1024

        fun stamp(ms: Long): String = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))

        fun BackupManifest.toJson(): String = JSONObject()
            .put("format", format).put("createdAt", createdAt).put("dbVersion", dbVersion)
            .put("sessions", sessions).put("finds", finds).put("rockMeasurements", rockMeasurements)
            .put("spectra", spectra).put("photos", photos).put("deviceSnapshots", deviceSnapshots).put("app", "FieldTick")
            .put("entries", JSONArray(listOf(MANIFEST, DB_ENTRY, SETTINGS)))
            .toString()

        fun parseManifest(json: String): BackupManifest {
            val o = JSONObject(json)
            return BackupManifest(
                format = o.getInt("format"), createdAt = o.optLong("createdAt"), dbVersion = o.getInt("dbVersion"),
                sessions = o.optInt("sessions"), finds = o.optInt("finds"), rockMeasurements = o.optInt("rockMeasurements"),
                spectra = o.optInt("spectra"), photos = o.optInt("photos"), deviceSnapshots = o.optInt("deviceSnapshots"),
            )
        }
    }
}
