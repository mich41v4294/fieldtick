package app.fieldtick.importer.handlers

import app.fieldtick.data.backup.BackupError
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
import app.fieldtick.importer.ImportStrings
import app.fieldtick.importer.R
import app.fieldtick.importer.OpenTarget
import app.fieldtick.importer.StagedImportFile
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/**
 * Handles FieldTick backup ZIP archives (`manifest.json` + `database/fieldtick.db`).
 *
 * **Invariant:** Never auto-applies or restarts. Always calls [ImportBackend.stageBackupRestore]
 * and leaves confirmation + restart to the user via the existing Backup confirm/restart flow.
 */
class BackupZipImportHandler(
    private val backend: ImportBackend,
    private val strings: ImportStrings,
) : ImportHandler {
    override val id: String = "fieldtick.backup-zip"
    override val kind: ImportKind = ImportKind.BACKUP_ZIP

    override suspend fun detect(file: StagedImportFile, sniff: FileSniff): ImportConfidence {
        if (!sniff.isZip || !sniff.zipHasManifest || !sniff.zipHasDatabase) return ImportConfidence.NONE
        val manifest = sniff.zipManifestJson?.let(::tryParseManifest) ?: return ImportConfidence.NONE
        return if (manifest.dbVersion >= 1 && manifest.format >= 1) ImportConfidence.EXACT else ImportConfidence.HIGH
    }

    override suspend fun preview(file: StagedImportFile): ImportPreview {
        val sniff = app.fieldtick.importer.ContentSniffer.inspect(file.file, strings)
        val raw = sniff.zipManifestJson ?: throw ImportException(ImportErrorCode.CORRUPT_FILE, strings.get(R.string.imp_msg_backup_manifest_missing))
        val manifest = tryParseManifest(raw)
            ?: throw ImportException(ImportErrorCode.CORRUPT_FILE, strings.get(R.string.imp_msg_backup_manifest_corrupt))
        return ImportPreview.Backup(
            title = strings.get(R.string.imp_msg_backup_title),
            fileName = file.displayName,
            sizeBytes = file.sizeBytes,
            manifest = manifest,
        )
    }

    override suspend fun import(file: StagedImportFile, options: ImportOptions): ImportResult = try {
        val manifest = backend.stageBackupRestore(file.file)
        ImportResult.Success(
            kind = kind,
            title = strings.get(R.string.imp_msg_backup_staged_title),
            message = strings.get(R.string.imp_msg_backup_staged_message, manifest.sessions, manifest.finds),
            openTarget = OpenTarget.BackupSettings,
            requiresRestartConfirm = true,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: BackupException) {
        ImportResult.Failure(kind, strings.get(messageRes(e.code)), securityViolation = e.code.isSecurityViolation)
    } catch (e: Exception) {
        ImportResult.Failure(kind, strings.get(R.string.imp_msg_backup_failed))
    }

    private fun messageRes(code: BackupError): Int = when (code) {
        BackupError.NO_MANIFEST -> R.string.imp_msg_backup_err_no_manifest
        BackupError.CORRUPT_MANIFEST -> R.string.imp_msg_backup_err_manifest_corrupt
        BackupError.FORMAT_TOO_NEW, BackupError.APP_TOO_OLD -> R.string.imp_msg_backup_err_format_new
        BackupError.NO_DATABASE -> R.string.imp_msg_backup_err_no_db
        BackupError.UNSAFE_PATH -> R.string.imp_msg_backup_err_unsafe
        BackupError.TOO_LARGE -> R.string.imp_msg_backup_err_too_large
        BackupError.DB_UNREADABLE -> R.string.imp_msg_backup_err_db_unreadable
        BackupError.DB_VERSION_UNSUPPORTED -> R.string.imp_msg_backup_err_db_version
        BackupError.NOT_FIELDTICK_DB -> R.string.imp_msg_backup_err_not_fieldtick
        BackupError.DB_CORRUPT -> R.string.imp_msg_backup_err_db_corrupt
        BackupError.DB_INCOMPATIBLE -> R.string.imp_msg_backup_err_db_incompatible
        BackupError.RESTORE_FAILED -> R.string.imp_msg_backup_err_restore
        BackupError.OTHER -> R.string.imp_msg_backup_invalid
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
