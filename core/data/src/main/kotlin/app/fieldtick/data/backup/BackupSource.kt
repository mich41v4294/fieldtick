package app.fieldtick.data.backup

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import app.fieldtick.data.JsonGuard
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
    /** Custom map-layer (GPX) files in the archive (0 for archives written before they were backed up). */
    val mapLayers: Int = 0,
    /** Voice-note audio files in the archive (0 for archives written before voice notes existed). */
    val voiceNotes: Int = 0,
    /**
     * Detectors with in-app energy calibrations in the archive (0 for archives written before they were backed up).
     * [calibrationFormat] is the version of that file (`fieldtick.energy-calibration`), 0 when absent.
     */
    val calibrationDevices: Int = 0,
    val calibrationFormat: Int = 0,
)

/** A created backup file plus its manifest. */
data class BackupArchive(val file: File, val manifest: BackupManifest)

/** Why an archive could not be restored; UIs map this to localised text instead of showing [BackupException.message]. */
enum class BackupError {
    NO_MANIFEST,
    CORRUPT_MANIFEST,
    FORMAT_TOO_NEW,
    APP_TOO_OLD,
    NO_DATABASE,
    UNSAFE_PATH,
    TOO_LARGE,
    DB_UNREADABLE,
    DB_VERSION_UNSUPPORTED,
    NOT_FIELDTICK_DB,
    DB_CORRUPT,
    DB_INCOMPATIBLE,
    RESTORE_FAILED,
    OTHER,

    ;

    /** Paths / sizes that indicate a hostile archive rather than an honest mistake. */
    val isSecurityViolation: Boolean get() = this == UNSAFE_PATH || this == TOO_LARGE
}

/**
 * Thrown when an archive cannot be restored (corrupt, foreign, too new, unsafe paths).
 * [message] is English and meant for logs; user-facing text must be chosen from [code].
 */
class BackupException(
    message: String,
    cause: Throwable? = null,
    val code: BackupError = BackupError.OTHER,
) : IOException(message, cause)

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
 * map-layers/<name>        custom map-layer GPX files (flat; added with DB v6, absent in older archives)
 * voice-notes/<name>       voice-note .m4a files (flat; added with DB v9, absent in older archives)
 * energy-calibration.json  the in-app energy calibrations per detector (absent when none or in older archives;
 *                          merged into the running device's file on restore, see [EnergyCalibrationBackup])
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

    /** One backup at a time (an automatic and a manual one may overlap); it guards the removal of stale work directories. */
    private val backupMutex = Mutex()

    /** Writes a backup zip (default: a timestamped file in [FileStore.backupsDir]). */
    suspend fun createBackup(target: File? = null): BackupArchive = backupMutex.withLock { withContext(io) { writeBackup(target) } }

    private suspend fun writeBackup(target: File?): BackupArchive {
        val now = nowWallMs()
        // A backup interrupted by a crash left its work directory behind: an unpurged copy of the database (friends' group data).
        files.backupsDir.listFiles().orEmpty().filter { it.isDirectory && it.name.startsWith(WORK_PREFIX) }.forEach { it.deleteRecursively() }
        val out = target ?: files.newBackupFile("fieldtick-backup-${stamp(now)}.zip")
        out.parentFile?.let(FileStore::ensureDir)
        val work = File(files.backupsDir, "$WORK_PREFIX${System.nanoTime()}").apply { FileStore.ensureDir(this) }
        try {
            val dbCopy = File(work, DB_ENTRY_NAME)
            snapshotDatabase(dbCopy)
            // Group mode data (events, friends' tracks, finds and covered cells, keys) and its link to sessions never leave the device;
            // the outing archives (leaderboards) go with friends' finds reduced to counts (no name, position or dose rate).
            app.fieldtick.data.group.GroupDataGuard.purgeDatabaseFile(dbCopy)
            // Checked, not trusted: a copy that still holds group or friend data is never zipped.
            try {
                app.fieldtick.data.group.GroupDataGuard.assertPurged(dbCopy)
            } catch (e: IllegalStateException) {
                throw IOException("The backup copy of the database still holds group data", e)
            }
            val counts = countRows(dbCopy)
            val settingsJson = settings.exportSnapshot()
            val photos = flatFiles(files.photosDir)
            val snapshots = flatFiles(files.deviceSnapshotsDir)
            val layers = flatFiles(files.mapLayersDir)
            // A recording in progress is a ".part" file: never part of a backup.
            val voice = flatFiles(files.voiceNotesDir).filterNot { it.name.endsWith(".part") }
            // Only a readable calibration file goes in (an unreadable one is kept aside by the app, never backed up as is).
            val calibration = EnergyCalibrationBackup.read(File(context.filesDir, EnergyCalibrationBackup.FILE_NAME))
                ?.takeIf { EnergyCalibrationBackup.deviceCount(it) != null }
            val manifest = BackupManifest(
                format = FORMAT, createdAt = now, dbVersion = FieldTickDatabase.VERSION,
                sessions = counts[0], finds = counts[1], rockMeasurements = counts[2], spectra = counts[3],
                photos = photos.size, deviceSnapshots = snapshots.size, mapLayers = layers.size, voiceNotes = voice.size,
                calibrationDevices = calibration?.let { EnergyCalibrationBackup.deviceCount(it) } ?: 0,
                calibrationFormat = if (calibration != null) CALIBRATION_FORMAT else 0,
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
                if (calibration != null) {
                    zip.putNextEntry(ZipEntry(CALIBRATION))
                    zip.write(calibration.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
                for ((prefix, list) in listOf(PHOTOS_PREFIX to photos, DEVICE_SNAPSHOTS_PREFIX to snapshots, MAP_LAYERS_PREFIX to layers, VOICE_NOTES_PREFIX to voice)) {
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
            return BackupArchive(out, manifest)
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
        val dirs = listOf(files.photosDir, files.deviceSnapshotsDir, files.mapLayersDir, files.voiceNotesDir)
        val dirFiles = dirs.flatMap { it.listFiles()?.toList().orEmpty() }
        val calibration = File(context.filesDir, EnergyCalibrationBackup.FILE_NAME)
        return (dbFiles + dirs + dirFiles + calibration).filter { it.exists() }.maxOfOrNull { it.lastModified() } ?: 0L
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
            if (!manifestFile.isFile) throw BackupException("Not a FieldTick backup (no manifest)", code = BackupError.NO_MANIFEST)
            val manifest = try {
                // The manifest is a few hundred bytes; a huge or deeply nested one is hostile (OOM / StackOverflowError in org.json).
                if (manifestFile.length() > MAX_MANIFEST_BYTES) throw IOException("Backup manifest is too large")
                parseManifest(manifestFile.readText())
            } catch (e: Exception) {
                throw BackupException("Corrupt backup manifest", e, BackupError.CORRUPT_MANIFEST)
            }
            if (manifest.format > FORMAT) throw BackupException("Backup format ${manifest.format} is newer than this app supports", code = BackupError.FORMAT_TOO_NEW)
            if (manifest.dbVersion > FieldTickDatabase.VERSION) {
                throw BackupException("Backup is from a newer app version (database v${manifest.dbVersion}); update the app first", code = BackupError.APP_TOO_OLD)
            }
            val dbFile = File(staging, DB_ENTRY)
            if (!dbFile.isFile) throw BackupException("Backup has no database", code = BackupError.NO_DATABASE)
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
            throw if (e is IOException) e else BackupException("Restore failed: ${e.message}", e, BackupError.RESTORE_FAILED)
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
                throw BackupException("Unsafe path in backup: $name", code = BackupError.UNSAFE_PATH)
            }
            val allowed = name == MANIFEST || name == DB_ENTRY || name == SETTINGS || name == CALIBRATION ||
                (name.startsWith(PHOTOS_PREFIX) && FileStore.isSafeName(name.removePrefix(PHOTOS_PREFIX))) ||
                (name.startsWith(DEVICE_SNAPSHOTS_PREFIX) && FileStore.isSafeName(name.removePrefix(DEVICE_SNAPSHOTS_PREFIX))) ||
                (name.startsWith(MAP_LAYERS_PREFIX) && FileStore.isSafeName(name.removePrefix(MAP_LAYERS_PREFIX))) ||
                (name.startsWith(VOICE_NOTES_PREFIX) && FileStore.isSafeName(name.removePrefix(VOICE_NOTES_PREFIX)))
            if (entry.isDirectory || !allowed) {
                zis.closeEntry()
                continue // ignore unknown entries (forward compatible)
            }
            val target = File(root, name).canonicalFile
            if (!target.path.startsWith(root.path + File.separator)) throw BackupException("Unsafe path in backup: $name", code = BackupError.UNSAFE_PATH)
            target.parentFile?.let(FileStore::ensureDir)
            FileOutputStream(target).use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = zis.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_UNCOMPRESSED) throw BackupException("Backup too large", code = BackupError.TOO_LARGE)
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
            throw BackupException("Backup database cannot be opened", e, BackupError.DB_UNREADABLE)
        }
        try {
            val version = d.rawQuery("PRAGMA user_version", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
            if (version < 1 || version > FieldTickDatabase.VERSION) throw BackupException("Unsupported database version $version", code = BackupError.DB_VERSION_UNSUPPORTED)
            val hasRoom = d.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='room_master_table'", null)
                .use { it.moveToFirst() }
            if (!hasRoom) throw BackupException("Not a FieldTick database", code = BackupError.NOT_FIELDTICK_DB)
            val integrity = d.rawQuery("PRAGMA integrity_check", null).use { c -> if (c.moveToFirst()) c.getString(0) else null }
            if (integrity != "ok") throw BackupException("Backup database is corrupt: $integrity", code = BackupError.DB_CORRUPT)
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
        // Migrating a v5 backup moves its layer BLOBs into files; keep those out of the live layers dir.
        val scratchLayers = File(context.cacheDir, "restore-validation-layers-${System.nanoTime()}")
        try {
            dbFile.copyTo(validation, overwrite = true)
            val roomContext = object : ContextWrapper(context) {
                override fun getApplicationContext(): Context = this
                override fun getDatabasePath(name: String): File = validation
            }
            val room = FieldTickDatabase.build(roomContext, layersDir = scratchLayers)
            try {
                room.openHelper.writableDatabase
            } finally {
                room.close()
            }
        } catch (e: Exception) {
            throw BackupException("Backup database is incompatible with this app: ${e.message}", e, BackupError.DB_INCOMPATIBLE)
        } finally {
            validation.delete()
            scratchLayers.deleteRecursively()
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
        const val CALIBRATION = EnergyCalibrationBackup.FILE_NAME
        /** Version of the calibration file in the archive ([app.fieldtick.detector.calibration.CalibrationJson.VERSION]). */
        const val CALIBRATION_FORMAT = app.fieldtick.detector.calibration.CalibrationJson.VERSION
        const val PHOTOS_PREFIX = "photos/"
        const val DEVICE_SNAPSHOTS_PREFIX = "${FileStore.DEVICE_SNAPSHOTS}/"
        const val MAP_LAYERS_PREFIX = "${FileStore.MAP_LAYERS}/"
        const val VOICE_NOTES_PREFIX = "${FileStore.VOICE_NOTES}/"
        const val READY = "READY"
        const val WORK_PREFIX = ".work-"
        const val MAX_UNCOMPRESSED = 8L * 1024 * 1024 * 1024

        fun stamp(ms: Long): String = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))

        fun BackupManifest.toJson(): String = JSONObject()
            .put("format", format).put("createdAt", createdAt).put("dbVersion", dbVersion)
            .put("sessions", sessions).put("finds", finds).put("rockMeasurements", rockMeasurements)
            .put("spectra", spectra).put("photos", photos).put("deviceSnapshots", deviceSnapshots).put("mapLayers", mapLayers).put("voiceNotes", voiceNotes).put("calibrationDevices", calibrationDevices).put("calibrationFormat", calibrationFormat).put("app", "FieldTick")
            .put("entries", JSONArray(listOf(MANIFEST, DB_ENTRY, SETTINGS) + if (calibrationFormat > 0) listOf(CALIBRATION) else emptyList()))
            .toString()

        /** A real manifest is under 1 KiB; 64 KiB leaves room for future fields. */
        private const val MAX_MANIFEST_BYTES = 64 * 1024
        private const val MAX_MANIFEST_DEPTH = 8

        fun parseManifest(json: String): BackupManifest {
            if (json.length > MAX_MANIFEST_BYTES) throw IllegalArgumentException("Backup manifest is too large")
            val o = JsonGuard.parseObject(json, MAX_MANIFEST_DEPTH)
            return BackupManifest(
                format = o.getInt("format"), createdAt = o.optLong("createdAt"), dbVersion = o.getInt("dbVersion"),
                sessions = o.optInt("sessions"), finds = o.optInt("finds"), rockMeasurements = o.optInt("rockMeasurements"),
                spectra = o.optInt("spectra"), photos = o.optInt("photos"), deviceSnapshots = o.optInt("deviceSnapshots"), mapLayers = o.optInt("mapLayers"), voiceNotes = o.optInt("voiceNotes"),
                calibrationDevices = o.optInt("calibrationDevices"), calibrationFormat = o.optInt("calibrationFormat"),
            )
        }
    }
}
