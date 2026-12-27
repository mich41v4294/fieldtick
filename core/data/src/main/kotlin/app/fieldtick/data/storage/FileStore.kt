package app.fieldtick.data.storage

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/** FileProvider subclass so the merged manifest has a uniquely named provider class. */
class FieldTickFileProvider : FileProvider()

/**
 * App-private file locations and FileProvider URIs.
 *
 * | dir | location | purpose |
 * |---|---|---|
 * | [photosDir] | `filesDir/photos` | find photos (persisted, backed up) |
 * | [voiceNotesDir] | `filesDir/voice-notes` | spoken notes on finds, AAC `.m4a` (persisted, backed up, never shared unless asked) |
 * | [deviceSnapshotsDir] | `filesDir/device-snapshots` | detector settings snapshots, plain text (persisted, backed up) |
 * | [mapLayersDir] | `filesDir/map-layers` | original GPX bytes of imported custom map layers (persisted; included in backups) |
 * | [exportsDir] | `cacheDir/exports` | transient export files for sharing (cleaned up) |
 * | [backupsDir] | `cacheDir/backups` | backup zips before upload/share |
 * | [capturesDir] | `getExternalFilesDir()/captures` | raw BLE captures (debug) |
 *
 * Photos are referenced from the DB by **file name** only; resolve with [photoFile].
 */
class FileStore(
    context: Context,
    filesDir: File = context.filesDir,
    cacheDir: File = context.cacheDir,
    externalFilesDir: File? = context.getExternalFilesDir(null),
) {
    private val appContext = context.applicationContext

    /** FileProvider authority: `<applicationId>.fileprovider` (declared in this library's manifest). */
    val authority: String = "${appContext.packageName}.fileprovider"

    val photosDir: File = File(filesDir, PHOTOS)

    /**
     * Device-settings snapshot text files written by the app (one flat directory of plain file names). Backed up
     * and restored together with the database and photos (see [app.fieldtick.data.backup.BackupSource]).
     */
    val deviceSnapshotsDir: File = File(filesDir, DEVICE_SNAPSHOTS)
    val voiceNotesDir: File = File(filesDir, VOICE_NOTES)
    val mapLayersDir: File = File(filesDir, MAP_LAYERS)
    val exportsDir: File = File(cacheDir, EXPORTS)
    val backupsDir: File = File(cacheDir, BACKUPS)
    val capturesDir: File? = externalFilesDir?.let { File(it, CAPTURES) }

    /**
     * Allocates a new, not-yet-existing photo file (e.g. for `ActivityResultContracts.TakePicture`
     * via [uriFor]). Store [File.getName] in [app.fieldtick.data.db.Find.photoPaths].
     */
    fun newPhotoFile(prefix: String = "find", extension: String = "jpg", nowMs: Long = System.currentTimeMillis()): File {
        ensureDir(photosDir)
        val safePrefix = prefix.filter { it.isLetterOrDigit() || it == '_' || it == '-' }.ifEmpty { "photo" }.take(32)
        val stamp = stampFormat().format(Date(nowMs))
        val ext = extension.filter { it.isLetterOrDigit() }.ifEmpty { "jpg" }.take(8)
        return File(photosDir, "${safePrefix}_${stamp}_${UUID.randomUUID().toString().take(8)}.$ext")
    }

    /** Resolves a stored photo name. Rejects names that would escape [photosDir]. */
    fun photoFile(name: String): File {
        require(isSafeName(name)) { "Illegal photo name: $name" }
        return File(photosDir, name)
    }

    /**
     * Allocates a new, not-yet-existing voice note file (`.m4a`) in [voiceNotesDir]. A recording is written to
     * `<name>.part` next to it and renamed when it is complete, so a crash never leaves a half file under a real name.
     */
    fun newVoiceNoteFile(nowMs: Long = System.currentTimeMillis()): File {
        ensureDir(voiceNotesDir)
        return File(voiceNotesDir, "note_${stampFormat().format(Date(nowMs))}_${UUID.randomUUID().toString().take(8)}.m4a")
    }

    /** Resolves a stored voice note name. Rejects names that would escape [voiceNotesDir]. */
    fun voiceNoteFile(name: String): File {
        require(isSafeName(name)) { "Illegal voice note name: $name" }
        return File(voiceNotesDir, name)
    }

    /** Deletes the given voice note files; returns how many were removed. Missing files are ignored. */
    fun deleteVoiceNotes(names: Collection<String>): Int =
        names.count { name -> isSafeName(name) && File(voiceNotesDir, name).let { it.exists() && it.delete() } }

    /** Deletes voice files not in [referenced] and older than [minAgeMs] (protects a recording in progress). */
    fun deleteOrphanVoiceNotes(referenced: Set<String>, minAgeMs: Long = 60 * 60_000L, nowMs: Long = System.currentTimeMillis()): Int {
        val files = voiceNotesDir.listFiles() ?: return 0
        return files.count { f ->
            f.isFile && f.name !in referenced && nowMs - f.lastModified() >= minAgeMs && f.delete()
        }
    }

    /** Writes a device-settings snapshot text file into [deviceSnapshotsDir] with a sanitized unique name. */
    fun saveDeviceSnapshot(fileName: String, content: String): File {
        ensureDir(deviceSnapshotsDir)
        val safe = sanitizeFileName(fileName)
        var target = File(deviceSnapshotsDir, safe)
        if (target.exists()) {
            val dot = safe.lastIndexOf('.')
            val stem = if (dot > 0) safe.substring(0, dot) else safe
            val ext = if (dot > 0) safe.substring(dot) else ""
            target = File(deviceSnapshotsDir, "${stem}-${UUID.randomUUID().toString().take(8)}$ext")
        }
        target.writeText(content, Charsets.UTF_8)
        return target
    }

    /** Deletes the given photo names; returns how many files were removed. Missing files are ignored. */
    fun deletePhotos(names: Collection<String>): Int =
        names.count { name -> isSafeName(name) && File(photosDir, name).let { it.exists() && it.delete() } }

    /** Deletes photo files not in [referenced] and older than [minAgeMs] (protects in-flight captures). */
    fun deleteOrphanPhotos(referenced: Set<String>, minAgeMs: Long = 60 * 60_000L, nowMs: Long = System.currentTimeMillis()): Int {
        val files = photosDir.listFiles() ?: return 0
        return files.count { f ->
            f.isFile && f.name !in referenced && nowMs - f.lastModified() >= minAgeMs && f.delete()
        }
    }

    /**
     * A fresh file named [fileName] (sanitised) in its **own** new sub-directory of [exportsDir]. Two exports
     * with the same name (e.g. the exact and the blurred file of one session, made within a minute) never
     * replace each other, so a share Uri that is read lazily always gets the file it was created for.
     */
    fun newExportFile(fileName: String): File = uniqueFile(exportsDir, fileName)

    /** A fresh file in its own new sub-directory of [backupsDir] (see [newExportFile]). */
    fun newBackupFile(fileName: String): File = uniqueFile(backupsDir, fileName)

    private fun uniqueFile(root: File, fileName: String): File {
        ensureDir(root)
        repeat(16) {
            val dir = File(root, "${System.currentTimeMillis().toString(36)}-${UUID.randomUUID().toString().take(8)}")
            if (dir.mkdir()) return File(dir, sanitizeFileName(fileName))
            if (!root.isDirectory) throw IOException("Cannot create $root")
        }
        throw IOException("Cannot create a directory in $root (storage full?)")
    }

    /**
     * Removes export/backup files older than [maxAgeMs] (a per-file sub-directory counts by the newest file in
     * it). Call on app start. Returns top-level entries deleted.
     */
    fun cleanupTransient(maxAgeMs: Long = 24 * 60 * 60_000L, nowMs: Long = System.currentTimeMillis()): Int =
        listOf(exportsDir, backupsDir).sumOf { dir ->
            (dir.listFiles() ?: emptyArray()).count { f -> nowMs - newest(f) > maxAgeMs && f.deleteRecursively() }
        }

    private fun newest(f: File): Long {
        if (!f.isDirectory) return f.lastModified()
        val children = f.listFiles().orEmpty()
        return if (children.isEmpty()) f.lastModified() else children.maxOf(::newest)
    }

    /** content:// URI for sharing [file] (must live under one of this store's directories). */
    fun uriFor(file: File): Uri = FileProvider.getUriForFile(appContext, authority, file)

    companion object {
        const val PHOTOS = "photos"
        const val DEVICE_SNAPSHOTS = "device-snapshots"
        const val VOICE_NOTES = "voice-notes"
        const val MAP_LAYERS = "map-layers"
        const val EXPORTS = "exports"
        const val BACKUPS = "backups"
        const val CAPTURES = "captures"

        /** True for a plain file name (no separators, no `..`, no control chars). */
        fun isSafeName(name: String): Boolean =
            name.isNotEmpty() && name.length <= 255 && name != "." && name != ".." &&
                name.none { it == '/' || it == '\\' || it == '\u0000' || it.isISOControl() }

        /** Makes a user/derived string safe as a single file name (keeps unicode letters, e.g. Czech). */
        fun sanitizeFileName(name: String): String {
            val cleaned = name.map { c -> if (c.isLetterOrDigit() || c in "._-() ") c else '_' }
                .joinToString("").trim().trimStart('.')
            val result = cleaned.ifEmpty { "file" }
            if (result.length <= MAX_NAME_LENGTH) return result
            // Truncate the stem, not the extension (a cut-off ".gpx" would no longer open in other apps).
            val dot = result.lastIndexOf('.')
            val ext = if (dot > 0 && result.length - dot <= 12) result.substring(dot) else ""
            var stem = result.substring(0, MAX_NAME_LENGTH - ext.length)
            if (stem.isNotEmpty() && Character.isHighSurrogate(stem.last())) stem = stem.dropLast(1)
            return stem + ext
        }

        private const val MAX_NAME_LENGTH = 120

        private fun stampFormat() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }

        internal fun ensureDir(dir: File) {
            if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("Cannot create $dir")
        }
    }
}
