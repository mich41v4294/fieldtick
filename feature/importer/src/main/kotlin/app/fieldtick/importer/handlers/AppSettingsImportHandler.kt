package app.fieldtick.importer.handlers

import app.fieldtick.data.settings.AppSettingsJson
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
import app.fieldtick.importer.ImportSizeCaps
import app.fieldtick.importer.OpenTarget
import app.fieldtick.importer.StagedImportFile
import kotlinx.coroutines.CancellationException

/**
 * Handles `fieldtick.app-settings` v1 JSON exports with a field-level diff preview,
 * excluding secrets and supporting selective section imports.
 */
class AppSettingsImportHandler(
    private val backend: ImportBackend,
    private val strings: ImportStrings,
) : ImportHandler {
    override val id: String = "fieldtick.app-settings"
    override val kind: ImportKind = ImportKind.APP_SETTINGS

    override suspend fun detect(file: StagedImportFile, sniff: FileSniff): ImportConfidence {
        if (!sniff.looksLikeJsonObject) return ImportConfidence.NONE
        return if (sniff.jsonSchema == AppSettingsJson.SCHEMA) ImportConfidence.EXACT else ImportConfidence.NONE
    }

    override suspend fun preview(file: StagedImportFile): ImportPreview {
        val current = backend.currentSettings()
        val text = readBounded(file)
        val snap = try {
            AppSettingsJson.decode(text, base = current)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ImportException(
                ImportErrorCode.CORRUPT_FILE,
                strings.get(R.string.imp_msg_app_settings_invalid, e.message.orEmpty()),
                e,
            )
        }
        val diffs = AppSettingsJson.diff(current, snap.settings)
        val sections = snap.includedKeys.map { it.substringBefore('.') }.toSet()
        return ImportPreview.AppSettings(
            title = strings.get(R.string.imp_msg_app_settings_title),
            fileName = file.displayName,
            sizeBytes = file.sizeBytes,
            schemaVersion = snap.version,
            createdAtWallMs = snap.createdAtWallMs,
            appVersion = snap.appVersion,
            diffs = diffs,
            sectionsPresent = sections,
            ignoredKeys = snap.ignoredKeys,
            warning = if (snap.ignoredKeys.isNotEmpty()) {
                strings.get(R.string.imp_msg_app_settings_ignored, snap.ignoredKeys.size)
            } else null,
        )
    }

    override suspend fun import(file: StagedImportFile, options: ImportOptions): ImportResult = try {
        val text = readBounded(file)
        var changedCount = 0
        backend.updateSettings { current ->
            val snap = AppSettingsJson.decode(text, base = current)
            val chosen = options.selectedAppSettingsSections
            val merged = current.copy(
                alarm = if ("alarm" in chosen) snap.settings.alarm else current.alarm,
                audio = if ("audio" in chosen) snap.settings.audio else current.audio,
                display = if ("display" in chosen) snap.settings.display else current.display,
                watch = if ("watch" in chosen) snap.settings.watch else current.watch,
                map = if ("map" in chosen) snap.settings.map else current.map,
                sharing = if ("sharing" in chosen) snap.settings.sharing else current.sharing,
            )
            changedCount = AppSettingsJson.diff(current, merged).size
            merged
        }
        ImportResult.Success(
            kind = kind,
            title = strings.get(R.string.imp_msg_app_settings_updated_title),
            message = if (changedCount == 0) {
                strings.get(R.string.imp_msg_app_settings_unchanged)
            } else {
                strings.get(R.string.imp_msg_app_settings_applied, changedCount)
            },
            openTarget = OpenTarget.Settings,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: ImportException) {
        ImportResult.Failure(kind, e.message)
    } catch (e: Exception) {
        ImportResult.Failure(kind, (e as? ImportException)?.message ?: strings.get(R.string.imp_msg_app_settings_failed))
    }

    private fun readBounded(file: StagedImportFile): String {
        if (file.sizeBytes > ImportSizeCaps.JSON_CONFIG_BYTES) {
            throw ImportException(ImportErrorCode.TOO_LARGE, strings.get(R.string.imp_msg_app_settings_too_large))
        }
        return file.file.readText(Charsets.UTF_8)
    }
}
