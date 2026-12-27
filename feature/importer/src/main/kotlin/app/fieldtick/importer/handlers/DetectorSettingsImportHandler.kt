package app.fieldtick.importer.handlers

import app.fieldtick.detector.DeviceSettingsSnapshot
import app.fieldtick.detector.SettingGroup
import app.fieldtick.detector.SettingKeys
import app.fieldtick.detector.SettingsJson
import app.fieldtick.importer.DetectorSettingsAction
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
import java.time.Instant
import java.time.ZoneId

/**
 * Handles `fieldtick.detector-settings` v1 JSON snapshots.
 * Never writes straight to a detector — routes either to the Detector screen restore-preview flow
 * or saves the snapshot file into app storage for later review.
 */
class DetectorSettingsImportHandler(
    private val backend: ImportBackend,
    private val strings: ImportStrings,
) : ImportHandler {
    override val id: String = "fieldtick.detector-settings"
    override val kind: ImportKind = ImportKind.DETECTOR_SETTINGS

    override suspend fun detect(file: StagedImportFile, sniff: FileSniff): ImportConfidence {
        if (!sniff.looksLikeJsonObject) return ImportConfidence.NONE
        if (sniff.jsonSchema == SettingsJson.FORMAT) return ImportConfidence.EXACT
        return ImportConfidence.NONE
    }

    override suspend fun preview(file: StagedImportFile): ImportPreview {
        val text = readBounded(file)
        val snap = DeviceSettingsSnapshot.parse(text)
            ?: throw ImportException(ImportErrorCode.CORRUPT_FILE, strings.get(R.string.imp_msg_det_settings_invalid))
        val groupCounts = LinkedHashMap<String, Int>()
        var hasCalibration = false
        for (k in snap.values.keys) {
            val g = SettingKeys.groupOf(k) ?: continue
            if (g == SettingGroup.CALIBRATION) hasCalibration = true
            val label = g.name.lowercase()
            groupCounts[label] = (groupCounts[label] ?: 0) + 1
        }
        val idLabel = listOf(snap.identity.model, snap.identity.serial)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
            .ifBlank { snap.identity.driverId.ifBlank { strings.get(R.string.imp_msg_det_settings_default_title) } }
        return ImportPreview.DetectorSettings(
            title = idLabel,
            fileName = file.displayName,
            sizeBytes = file.sizeBytes,
            snapshot = snap,
            groupCounts = groupCounts,
            hasCalibration = hasCalibration,
            isAnonymous = snap.identity.serial.isBlank(),
            detectorConnected = backend.isDetectorConnectedForRestore(),
        )
    }

    override suspend fun import(file: StagedImportFile, options: ImportOptions): ImportResult = try {
        val text = readBounded(file)
        val snap = DeviceSettingsSnapshot.parse(text)
            ?: return ImportResult.Failure(kind, strings.get(R.string.imp_msg_det_settings_invalid))
        val canonicalJson = snap.toJson(includeSerial = snap.identity.serial.isNotBlank())
        when (options.detectorSettingsAction) {
            DetectorSettingsAction.OPEN_PREVIEW -> {
                backend.openDetectorRestorePreview(canonicalJson, file.displayName)
                ImportResult.Success(
                    kind = kind,
                    title = strings.get(R.string.imp_msg_det_settings_ready_title),
                    message = if (backend.isDetectorConnectedForRestore()) {
                        strings.get(R.string.imp_msg_det_settings_opened)
                    } else {
                        strings.get(R.string.imp_msg_det_settings_saved_for_preview)
                    },
                    openTarget = OpenTarget.DetectorPreview(canonicalJson, file.displayName),
                )
            }
            DetectorSettingsAction.SAVE_SNAPSHOT -> {
                val id = snap.identity
                val day = Instant.ofEpochMilli(snap.takenAtWallMs.takeIf { it > 0 } ?: System.currentTimeMillis())
                    .atZone(ZoneId.systemDefault()).toLocalDate()
                val rawName = "fieldtick-${id.model.ifBlank { id.driverId }}-${id.serial.takeLast(6).ifBlank { "anon" }}-$day.fieldtick-settings.json"
                val saved = backend.saveDeviceSnapshotFile(rawName, canonicalJson)
                ImportResult.Success(
                    kind = kind,
                    title = strings.get(R.string.imp_msg_det_settings_saved_title),
                    message = strings.get(R.string.imp_msg_det_settings_saved_as, saved.name),
                    openTarget = OpenTarget.DetectorScreen,
                )
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: ImportException) {
        ImportResult.Failure(kind, e.message)
    } catch (e: Exception) {
        ImportResult.Failure(kind, (e as? ImportException)?.message ?: strings.get(R.string.imp_msg_det_settings_failed))
    }

    private fun readBounded(file: StagedImportFile): String {
        if (file.sizeBytes > ImportSizeCaps.JSON_CONFIG_BYTES) {
            throw ImportException(ImportErrorCode.TOO_LARGE, strings.get(R.string.imp_msg_det_settings_too_large))
        }
        return file.file.readText(Charsets.UTF_8)
    }
}
