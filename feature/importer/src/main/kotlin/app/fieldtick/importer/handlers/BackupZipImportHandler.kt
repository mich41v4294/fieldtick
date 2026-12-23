package app.fieldtick.importer.handlers

import app.fieldtick.data.backup.BackupException
import app.fieldtick.data.backup.BackupManifest
import app.fieldtick.importer.FileSniff
import app.fieldtick.importer.ImportBackend
import app.fieldtick.importer.ImportConfidence
import app.fieldtick.importer.ImportErrorCode
import app.fieldtick.importer.ImportException
import app.fieldtick.importer.ImportHandler
import app.fieldtick.importer.ImportKind
import app.fieldtick.importer.ImportOptions
import app.fieldtick.importer.ImportPreview
import app.fieldtick.importer.ImportResult
import app.fieldtick.importer.OpenTarget
import app.fieldtick.importer.StagedImportFile
import org.json.JSONObject

/**
 * Handles FieldTick backup ZIP archives (`manifest.json` + `database/fieldtick.db`).
 *
 * **Invariant:** Never auto-applies or restarts. Always calls [ImportBackend.stageBackupRestore]
 * and leaves confirmation + restart to the user via the existing Backup confirm/restart flow.
 */
class BackupZipImportHandler(
    private val backend: ImportBackend,
) : ImportHandler {
    override val id: String = "fieldtick.backup-zip"
    override val kind: ImportKind = ImportKind.BACKUP_ZIP

    override suspend fun detect(file: StagedImportFile, sniff: FileSniff): ImportConfidence {
        if (!sniff.isZip || !sniff.zipHasManifest || !sniff.zipHasDatabase) return ImportConfidence.NONE
        val manifest = sniff.zipManifestJson?.let(::tryParseManifest) ?: return ImportConfidence.NONE
        return if (manifest.dbVersion >= 1 && manifest.format >= 1) ImportConfidence.EXACT else ImportConfidence.HIGH
    }

    override suspend fun preview(file: StagedImportFile): ImportPreview {
        val sniff = app.fieldtick.importer.ContentSniffer.inspect(file.file)
        val raw = sniff.zipManifestJson ?: throw ImportException(ImportErrorCode.CORRUPT_FILE, "Backup manifest missing")
        val manifest = tryParseManifest(raw)
            ?: throw ImportException(ImportErrorCode.CORRUPT_FILE, "Backup manifest is corrupt")
        return ImportPreview.Backup(
            title = "FieldTick backup",
            fileName = file.displayName,
            sizeBytes = file.sizeBytes,
            manifest = manifest,
        )
    }

    override suspend fun import(file: StagedImportFile, options: ImportOptions): ImportResult = try {
        val manifest = backend.stageBackupRestore(file.file)
        ImportResult.Success(
            kind = kind,
            title = "Backup staged",
            message = "Validated backup (${manifest.sessions} sessions, ${manifest.finds} finds). Confirm and restart in Backup to apply.",
            openTarget = OpenTarget.BackupSettings,
            requiresRestartConfirm = true,
        )
    } catch (e: BackupException) {
        val msg = e.message ?: "Invalid backup archive"
        val security = msg.contains("Unsafe path", ignoreCase = true) || msg.contains("too large", ignoreCase = true)
        ImportResult.Failure(kind, msg, securityViolation = security)
    } catch (e: Exception) {
        ImportResult.Failure(kind, e.message ?: "Failed to stage backup")
    }

    internal fun tryParseManifest(json: String): BackupManifest? = runCatching {
        val o = JSONObject(json)
        val app = o.optString("app")
        if (app.isNotEmpty() && !app.equals("FieldTick", ignoreCase = true)) return null
        BackupManifest(
            format = o.getInt("format"),
            createdAt = o.optLong("createdAt"),
            dbVersion = o.getInt("dbVersion"),
            sessions = o.optInt("sessions"),
            finds = o.optInt("finds"),
            rockMeasurements = o.optInt("rockMeasurements"),
            spectra = o.optInt("spectra"),
            photos = o.optInt("photos"),
            deviceSnapshots = o.optInt("deviceSnapshots"),
        )
    }.getOrNull()
}
