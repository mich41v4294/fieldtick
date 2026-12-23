package app.fieldtick.importer.handlers

import app.fieldtick.importer.DetectorConfigEnvelope
import app.fieldtick.importer.DetectorConfigRegistry
import app.fieldtick.importer.DetectorConfigValidation
import app.fieldtick.importer.FileSniff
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
 * Handles extensible `fieldtick.detector-config` v1 envelopes by delegating validation and
 * application to a plugin registered in [DetectorConfigRegistry] (e.g., upcoming audio-input or
 * configurable serial text-line drivers).
 */
class DetectorConfigImportHandler(
    private val configRegistry: DetectorConfigRegistry,
) : ImportHandler {
    override val id: String = "fieldtick.detector-config"
    override val kind: ImportKind = ImportKind.DETECTOR_CONFIG

    override suspend fun detect(file: StagedImportFile, sniff: FileSniff): ImportConfidence {
        if (!sniff.looksLikeJsonObject) return ImportConfidence.NONE
        return if (sniff.jsonSchema == DetectorConfigEnvelope.SCHEMA) ImportConfidence.EXACT else ImportConfidence.NONE
    }

    override suspend fun preview(file: StagedImportFile): ImportPreview {
        val text = readBounded(file)
        val env = try {
            DetectorConfigEnvelope.decode(text)
        } catch (e: Exception) {
            throw ImportException(ImportErrorCode.CORRUPT_FILE, "Invalid detector config: ${e.message}", e)
        }
        val plugin = configRegistry.byDriverId(env.driverId)
        val validation = plugin?.validate(env) ?: DetectorConfigValidation(
            valid = false,
            warnings = listOf("No driver plugin registered for '${env.driverId}'."),
        )
        return ImportPreview.DetectorConfig(
            title = env.displayName,
            fileName = file.displayName,
            sizeBytes = file.sizeBytes,
            envelope = env,
            pluginRegistered = plugin != null,
            validation = validation,
            configKeyCount = env.config.size,
            warning = validation.warnings.firstOrNull(),
        )
    }

    override suspend fun import(file: StagedImportFile, options: ImportOptions): ImportResult = try {
        val env = DetectorConfigEnvelope.decode(readBounded(file))
        val plugin = configRegistry.byDriverId(env.driverId)
            ?: return ImportResult.Failure(kind, "No driver plugin registered for '${env.driverId}'.")
        val validation = plugin.validate(env)
        if (!validation.valid) {
            return ImportResult.Failure(kind, validation.errors.joinToString("; ").ifBlank { "Invalid detector configuration." })
        }
        plugin.apply(env).fold(
            onSuccess = { msg ->
                ImportResult.Success(
                    kind = kind,
                    title = "Detector config imported",
                    message = msg.ifBlank { "Applied configuration for ${env.displayName}." },
                    openTarget = OpenTarget.DetectorScreen,
                )
            },
            onFailure = { e -> ImportResult.Failure(kind, e.message ?: "Failed to apply detector config") },
        )
    } catch (e: ImportException) {
        ImportResult.Failure(kind, e.message)
    } catch (e: Exception) {
        ImportResult.Failure(kind, e.message ?: "Failed to import detector config")
    }

    private fun readBounded(file: StagedImportFile): String {
        if (file.sizeBytes > ImportSizeCaps.JSON_CONFIG_BYTES) {
            throw ImportException(ImportErrorCode.TOO_LARGE, "Detector config file is too large")
        }
        return file.file.readText(Charsets.UTF_8)
    }
}
