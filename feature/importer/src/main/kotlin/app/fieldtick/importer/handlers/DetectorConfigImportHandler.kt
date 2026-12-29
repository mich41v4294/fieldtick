package app.fieldtick.importer.handlers

import app.fieldtick.detector.CustomDetectorConfig
import app.fieldtick.detector.DetectorConfigException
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
import app.fieldtick.importer.ImportStrings
import app.fieldtick.importer.R
import app.fieldtick.importer.ImportSizeCaps
import app.fieldtick.importer.OpenTarget
import app.fieldtick.importer.StagedImportFile
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * Handles extensible `fieldtick.detector-config` v1 envelopes by delegating validation and
 * application to a plugin registered in [DetectorConfigRegistry] (e.g., upcoming audio-input or
 * configurable serial text-line drivers).
 */
class DetectorConfigImportHandler(
    private val configRegistry: DetectorConfigRegistry,
    private val strings: ImportStrings,
) : ImportHandler {
    override val id: String = "fieldtick.detector-config"
    override val kind: ImportKind = ImportKind.DETECTOR_CONFIG

    override suspend fun detect(file: StagedImportFile, sniff: FileSniff): ImportConfidence {
        if (!sniff.looksLikeJsonObject) return ImportConfidence.NONE
        return if (sniff.jsonSchema == CustomDetectorConfig.SCHEMA) ImportConfidence.EXACT else ImportConfidence.NONE
    }

    override suspend fun preview(file: StagedImportFile): ImportPreview {
        val text = readBounded(file)
        val env = try {
            decodeConfig(text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ImportException(
                ImportErrorCode.CORRUPT_FILE,
                strings.get(R.string.imp_msg_cfg_invalid_file, e.message.orEmpty()),
                e,
            )
        }
        val plugin = configRegistry.byDriverId(env.driverId)
        val validation = plugin?.validate(env) ?: DetectorConfigValidation(
            valid = false,
            warnings = listOf(strings.get(R.string.imp_msg_cfg_no_plugin, env.driverId)),
        )
        return ImportPreview.DetectorConfig(
            title = env.displayName,
            fileName = file.displayName,
            sizeBytes = file.sizeBytes,
            config = env,
            pluginRegistered = plugin != null,
            validation = validation,
            configKeyCount = Json.parseToJsonElement(env.configJson).jsonObject.size,
            warning = validation.warnings.firstOrNull(),
        )
    }

    override suspend fun import(file: StagedImportFile, options: ImportOptions): ImportResult = try {
        val env = decodeConfig(readBounded(file))
        val plugin = configRegistry.byDriverId(env.driverId)
            ?: return ImportResult.Failure(kind, strings.get(R.string.imp_msg_cfg_no_plugin, env.driverId))
        val validation = plugin.validate(env)
        if (!validation.valid) {
            return ImportResult.Failure(kind, validation.errors.joinToString("; ").ifBlank { strings.get(R.string.imp_msg_cfg_invalid) })
        }
        plugin.apply(env).fold(
            onSuccess = { msg ->
                ImportResult.Success(
                    kind = kind,
                    title = strings.get(R.string.imp_msg_cfg_imported_title),
                    message = msg.ifBlank { strings.get(R.string.imp_msg_cfg_applied, env.displayName) },
                    openTarget = OpenTarget.DetectorScreen,
                )
            },
            onFailure = { e -> ImportResult.Failure(kind, (e as? ImportException)?.message ?: strings.get(R.string.imp_msg_cfg_apply_failed)) },
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: ImportException) {
        ImportResult.Failure(kind, e.message)
    } catch (e: Exception) {
        ImportResult.Failure(kind, (e as? ImportException)?.message ?: strings.get(R.string.imp_msg_cfg_failed))
    }

    /**
     * Decodes through the one shared codec ([CustomDetectorConfig.decode]); the placeholder id is replaced by
     * whatever storage id the plugin assigns. Rejections are re-worded in the user's language.
     */
    private fun decodeConfig(text: String): CustomDetectorConfig = try {
        CustomDetectorConfig.decode(text, id = IMPORTED_ID)
    } catch (e: DetectorConfigException) {
        throw IllegalArgumentException(localized(e.reason), e)
    }

    private fun localized(reason: DetectorConfigException.Reason): String = when (reason) {
        DetectorConfigException.Reason.TOO_LARGE ->
            strings.get(R.string.imp_msg_cfgdec_too_large, CustomDetectorConfig.MAX_ENVELOPE_BYTES)
        DetectorConfigException.Reason.NOT_JSON -> strings.get(R.string.imp_msg_cfgdec_not_json)
        DetectorConfigException.Reason.SCHEMA -> strings.get(R.string.imp_msg_cfgdec_not_config)
        DetectorConfigException.Reason.VERSION -> strings.get(R.string.imp_msg_cfgdec_version)
        DetectorConfigException.Reason.DRIVER_ID -> strings.get(R.string.imp_msg_cfgdec_driver)
        DetectorConfigException.Reason.DISPLAY_NAME -> strings.get(R.string.imp_msg_cfgdec_name)
        DetectorConfigException.Reason.NO_CONFIG -> strings.get(R.string.imp_msg_cfgdec_no_config)
        DetectorConfigException.Reason.CONFIG_TOO_DEEP -> strings.get(R.string.imp_msg_cfgdec_deep)
        DetectorConfigException.Reason.CONFIG_STRING_TOO_LONG ->
            strings.get(R.string.imp_msg_cfgdec_string, CustomDetectorConfig.MAX_CONFIG_STRING_CHARS)
    }

    private fun readBounded(file: StagedImportFile): String {
        if (file.sizeBytes > ImportSizeCaps.JSON_CONFIG_BYTES) {
            throw ImportException(ImportErrorCode.TOO_LARGE, strings.get(R.string.imp_msg_cfg_too_large))
        }
        return file.file.readText(Charsets.UTF_8)
    }

    private companion object {
        const val IMPORTED_ID = "imported"
    }
}
