package app.fieldtick.importer.handlers

import app.fieldtick.data.db.CustomMapLayerRecord
import app.fieldtick.export.ExportFormatException
import app.fieldtick.export.GpxReader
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

/** Imports GPX 1.1 and OSMAND extensions as one reusable custom map layer. */
class GpxImportHandler(
    private val backend: ImportBackend,
) : ImportHandler {
    override val id: String = "gpx.map-layer"
    override val kind: ImportKind = ImportKind.GPX

    override suspend fun detect(file: StagedImportFile, sniff: FileSniff): ImportConfidence = when {
        sniff.looksLikeXml && sniff.xmlRootName == "gpx" -> ImportConfidence.EXACT
        else -> ImportConfidence.NONE
    }

    override suspend fun preview(file: StagedImportFile): ImportPreview {
        val parsed = parse(file)
        requireGeometry(parsed.layer.totalPointCount, parsed.layer)
        val duplicate = backend.findImportedMapLayerByHash(file.sha256)
        val warning = buildString {
            if (parsed.errors.isNotEmpty()) {
                append("${parsed.errors.size} invalid item(s) skipped. ")
                append(parsed.errors.take(3).joinToString(" "))
            }
            if (parsed.layer.unsupportedFeatures.isNotEmpty()) {
                if (isNotEmpty()) append(' ')
                append("Preserved but not rendered: ${parsed.layer.unsupportedFeatures.joinToString(", ")}")
            }
        }.ifBlank { null }
        return ImportPreview.Gpx(
            title = parsed.layer.name.ifBlank { file.displayName.substringBeforeLast('.') },
            fileName = file.displayName,
            sizeBytes = file.sizeBytes,
            layer = parsed.layer,
            duplicateLayerId = duplicate,
            errors = parsed.errors,
            warning = warning,
        )
    }

    override suspend fun import(file: StagedImportFile, options: ImportOptions): ImportResult = try {
        val existing = backend.findImportedMapLayerByHash(file.sha256)
        if (existing != null && !options.allowDuplicateMapLayer) {
            ImportResult.Failure(kind, "This GPX file was already imported as map layer #$existing.")
        } else {
            // Keep only the small summary after parsing. The parsed layer can then be collected before
            // the original bytes are allocated for Room, avoiding a second large heap peak.
            val (name, pointCount, skipped) = parse(file).let { parsed ->
                requireGeometry(parsed.layer.totalPointCount, parsed.layer)
                val layerName = parsed.layer.name.ifBlank { file.displayName.substringBeforeLast('.') }
                val skippedItems = if (parsed.errors.isEmpty()) "" else " ${parsed.errors.size} invalid item(s) skipped."
                Triple(layerName, parsed.layer.totalPointCount, skippedItems)
            }
            val id = backend.importMapLayer(
                CustomMapLayerRecord(
                    contentHash = file.sha256,
                    name = name,
                    sourceLabel = file.displayName,
                    xml = file.file.readBytes(),
                    createdAtWallMs = System.currentTimeMillis(),
                ),
                allowDuplicate = options.allowDuplicateMapLayer,
            )
            ImportResult.Success(
                kind = kind,
                title = "Map layer imported",
                message = "Imported $pointCount points into “$name”.$skipped",
                openTarget = OpenTarget.Map,
            )
        }
    } catch (e: ImportException) {
        ImportResult.Failure(kind, e.message, securityViolation = e.code == ImportErrorCode.XML_ENTITY_FORBIDDEN)
    } catch (e: OutOfMemoryError) {
        ImportResult.Failure(kind, "Not enough memory to import GPX. Try a smaller file.")
    } catch (e: Exception) {
        ImportResult.Failure(kind, e.message ?: "Failed to import GPX")
    }

    private fun parse(file: StagedImportFile): GpxReader.Result {
        if (file.sizeBytes > ImportSizeCaps.GPX_BYTES) {
            throw ImportException(ImportErrorCode.TOO_LARGE, "GPX file exceeds the 64 MiB limit")
        }
        return try {
            file.file.inputStream().use { GpxReader.read(it, ImportSizeCaps.GPX_BYTES.toInt()) }
        } catch (e: ExportFormatException) {
            val code = if (e.message?.contains("DOCTYPE", ignoreCase = true) == true ||
                e.message?.contains("ENTITY", ignoreCase = true) == true
            ) ImportErrorCode.XML_ENTITY_FORBIDDEN else ImportErrorCode.CORRUPT_FILE
            throw ImportException(code, "Invalid GPX: ${e.message}", e)
        }
    }

    private fun requireGeometry(pointCount: Int, layer: app.fieldtick.model.CustomMapLayer) {
        if (pointCount == 0) {
            throw ImportException(ImportErrorCode.CORRUPT_FILE, "GPX contains no importable geographic items")
        }
    }
}
