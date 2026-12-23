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
import app.fieldtick.importer.ImportSizeCaps
import app.fieldtick.importer.OpenTarget
import app.fieldtick.importer.StagedImportFile

/**
 * Handles `fieldtick.app-settings` v1 JSON exports with a field-level diff preview,
 * excluding secrets and supporting selective section imports.
 */
class AppSettingsImportHandler(
    private val backend: ImportBackend,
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
        } catch (e: Exception) {
            throw ImportException(ImportErrorCode.CORRUPT_FILE, "Invalid app settings file: ${e.message}", e)
        }
        val diffs = AppSettingsJson.diff(current, snap.settings)
        val sections = snap.includedKeys.map { it.substringBefore('.') }.toSet()
        return ImportPreview.AppSettings(
            title = "FieldTick app settings",
            fileName = file.displayName,
            sizeBytes = file.sizeBytes,
            schemaVersion = snap.version,
            createdAtWallMs = snap.createdAtWallMs,
            appVersion = snap.appVersion,
            diffs = diffs,
            sectionsPresent = sections,
            ignoredKeys = snap.ignoredKeys,
            warning = if (snap.ignoredKeys.isNotEmpty()) {
                "Ignored ${snap.ignoredKeys.size} unknown or secret-like field(s)."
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
            title = "App settings updated",
            message = if (changedCount == 0) "Settings already matched this file." else "Applied $changedCount setting change(s).",
            openTarget = OpenTarget.Settings,
        )
    } catch (e: ImportException) {
        ImportResult.Failure(kind, e.message)
    } catch (e: Exception) {
        ImportResult.Failure(kind, e.message ?: "Failed to import app settings")
    }

    private fun readBounded(file: StagedImportFile): String {
        if (file.sizeBytes > ImportSizeCaps.JSON_CONFIG_BYTES) {
            throw ImportException(ImportErrorCode.TOO_LARGE, "App settings file is too large")
        }
        return file.file.readText(Charsets.UTF_8)
    }
}
