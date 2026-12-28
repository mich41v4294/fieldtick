package app.fieldtick.importer.handlers

import app.fieldtick.data.db.CustomMapLayerRecord
import app.fieldtick.export.ExportFormatException
import app.fieldtick.export.GpxAreas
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
import app.fieldtick.importer.ImportStrings
import app.fieldtick.importer.R
import app.fieldtick.importer.ImportSizeCaps
import app.fieldtick.importer.OpenTarget
import app.fieldtick.importer.StagedImportFile
import kotlinx.coroutines.CancellationException
import app.fieldtick.model.CustomMapLayer

/**
 * Imports GPX 1.1 and OSMAND extensions as one reusable custom map layer.
 *
 * Memory contract for large exports (the reported OOM/crash cases):
 * - [preview] parses at most once and retains only a geometry-free summary layer plus counts, so
 *   hub UI state never holds hundreds of thousands of parsed points.
 * - [import] reuses the small summary captured by [preview] instead of re-streaming the whole
 *   file, then allocates the file-sized BLOB exactly once — and only after checking it can fit in
 *   the JVM heap, failing as a clean item instead of crashing the process when it cannot.
 */
class GpxImportHandler(
    private val backend: ImportBackend,
    private val strings: ImportStrings,
) : ImportHandler {
    override val id: String = "gpx.map-layer"
    override val kind: ImportKind = ImportKind.GPX

    /**
     * Small immutable facts recovered during [preview], keyed by staged-file id. Bounded so a long
     * session cannot accumulate entries; import re-parses when a summary is absent (direct use).
     */
    private class Summary(val name: String, val pointCount: Int, val areaPoints: Int, val skippedItems: String)

    private val summaries = object : LinkedHashMap<String, Summary>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Summary>?): Boolean =
            size > MAX_CACHED_SUMMARIES
    }

    private fun rememberSummary(file: StagedImportFile, summary: Summary) = synchronized(summaries) {
        summaries[file.id] = summary
    }

    private fun cachedSummary(file: StagedImportFile): Summary? = synchronized(summaries) {
        summaries[file.id]
    }

    override suspend fun detect(file: StagedImportFile, sniff: FileSniff): ImportConfidence = when {
        sniff.looksLikeXml && sniff.xmlRootName == "gpx" -> ImportConfidence.EXACT
        else -> ImportConfidence.NONE
    }

    override suspend fun preview(file: StagedImportFile): ImportPreview {
        val analysis = analyze(file)
        val parsed = analysis.result
        val lineSegments = analysis.lineSegments
        val polygons = analysis.areaSegments + parsed.stats.areaCount
        requireGeometry(parsed.stats.pointCount)
        val summary = buildSummary(file, parsed, analysis.areaPoints)
        rememberSummary(file, summary)
        val duplicate = backend.findImportedMapLayerByHash(file.sha256)
        val warning = buildString {
            if (parsed.errorCount > 0) {
                append(strings.get(R.string.imp_msg_gpx_skipped, parsed.errorCount)).append(' ')
                append(parsed.errors.take(3).joinToString(" "))
            }
            if (parsed.layer.unsupportedFeatures.isNotEmpty()) {
                if (isNotEmpty()) append(' ')
                append(strings.get(R.string.imp_msg_gpx_unsupported, parsed.layer.unsupportedFeatures.joinToString(", ")))
            }
        }.ifBlank { null }
        return ImportPreview.Gpx(
            title = summary.name,
            fileName = file.displayName,
            sizeBytes = file.sizeBytes,
            // Geometry-free copy: the card only shows names/counts; keeping the full point model
            // in UI state is what pushed constrained-heap devices into GC thrash and OOM.
            layer = parsed.layer.summaryCopy(),
            pointCount = parsed.stats.pointCount,
            waypointCount = parsed.stats.waypointCount,
            segmentCount = parsed.stats.segmentCount,
            routeCount = parsed.stats.routeCount,
            trackCount = parsed.stats.trackCount,
            areaCount = parsed.stats.areaCount,
            lineSegmentCount = lineSegments,
            polygonCount = polygons,
            duplicateLayerId = duplicate,
            errors = parsed.errors,
            errorCount = parsed.errorCount,
            warning = warning,
            hasOsmAndExtensions = parsed.layer.usesOsmAnd() || declaresOsmAnd(file),
        )
    }

    override suspend fun import(file: StagedImportFile, options: ImportOptions): ImportResult = try {
        if (file.sizeBytes > ImportSizeCaps.GPX_BYTES) {
            throw ImportException(ImportErrorCode.TOO_LARGE, tooLargeMessage(file.sizeBytes))
        }
        val existing = backend.findImportedMapLayerByHash(file.sha256)
        if (existing != null && !options.allowDuplicateMapLayer) {
            ImportResult.Failure(kind, strings.get(R.string.imp_msg_gpx_duplicate, existing))
        } else if (!options.importMapAreas && cachedSummary(file)?.let { it.pointCount > 0 && it.pointCount - it.areaPoints <= 0 } == true) {
            // Only closed outlines and the areas switched off: nothing would be imported (not "1 imported, 0 points").
            ImportResult.Failure(kind, strings.get(R.string.imp_gpx_only_areas))
        } else {
            // Prefer the summary captured by preview(): the file is then only streamed into app storage,
            // never parsed a second time.
            val summary = cachedSummary(file) ?: analyze(file).let { analysis ->
                requireGeometry(analysis.result.stats.pointCount)
                buildSummary(file, analysis.result, analysis.areaPoints)
            }
            // The payload is copied file-to-file by the backend (no file-sized heap allocation, and no
            // Room BLOB: a row above ~2 MiB cannot be read back through an Android cursor).
            val id = backend.importMapLayer(
                CustomMapLayerRecord(
                    contentHash = file.sha256,
                    name = summary.name,
                    sourceLabel = file.displayName,
                    sizeBytes = file.sizeBytes,
                    createdAtWallMs = System.currentTimeMillis(),
                ),
                source = file.file,
                allowDuplicate = options.allowDuplicateMapLayer,
                importAreas = options.importMapAreas,
            )
            ImportResult.Success(
                kind = kind,
                title = strings.get(R.string.imp_msg_gpx_imported_title),
                message = strings.get(R.string.imp_msg_gpx_imported_message, if (options.importMapAreas) summary.pointCount else summary.pointCount - summary.areaPoints, summary.name) + summary.skippedItems,
                openTarget = OpenTarget.Map,
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: ImportException) {
        ImportResult.Failure(kind, e.message, securityViolation = e.code == ImportErrorCode.XML_ENTITY_FORBIDDEN)
    } catch (e: OutOfMemoryError) {
        ImportResult.Failure(kind, strings.get(R.string.imp_msg_gpx_oom))
    } catch (e: Exception) {
        ImportResult.Failure(kind, (e as? ImportException)?.message ?: strings.get(R.string.imp_msg_gpx_failed))
    }

    private fun buildSummary(file: StagedImportFile, parsed: GpxReader.Result, areaPoints: Int): Summary {
        val layerName = parsed.layer.name.ifBlank { file.displayName.substringBeforeLast('.') }
        val skippedItems =
            if (parsed.errorCount == 0) "" else " " + strings.get(R.string.imp_msg_gpx_skipped, parsed.errorCount)
        return Summary(layerName, parsed.stats.pointCount, areaPoints, skippedItems)
    }

    /**
     * Point-level extensions are scanned, not retained, in the light parse, so the layer alone misses them; a file that
     * uses OsmAnd elements declares the namespace (`xmlns:osmand`) on the root element, within the first bytes.
     */
    private fun declaresOsmAnd(file: StagedImportFile): Boolean = runCatching {
        file.file.inputStream().use { input ->
            val head = ByteArray(8192)
            val n = input.read(head).coerceAtLeast(0)
            String(head, 0, n, Charsets.ISO_8859_1).contains("osmand", ignoreCase = true)
        }
    }.getOrDefault(false)

    private fun parse(file: StagedImportFile): GpxReader.Result = analyze(file).result

    private fun analyze(file: StagedImportFile): GpxAreas.Analysis {
        if (file.sizeBytes > ImportSizeCaps.GPX_BYTES) {
            throw ImportException(ImportErrorCode.TOO_LARGE, tooLargeMessage(file.sizeBytes))
        }
        return try {
            file.file.inputStream().use { GpxAreas.analyze(it, ImportSizeCaps.GPX_BYTES.toInt()) }
        } catch (e: ExportFormatException) {
            val code = if (e.message?.contains("DOCTYPE", ignoreCase = true) == true ||
                e.message?.contains("ENTITY", ignoreCase = true) == true
            ) ImportErrorCode.XML_ENTITY_FORBIDDEN else ImportErrorCode.CORRUPT_FILE
            throw ImportException(code, strings.get(R.string.imp_msg_gpx_invalid), e)
        }
    }

    /** User-facing cap message; the limit is always derived from [ImportSizeCaps.GPX_BYTES]. */
    private fun tooLargeMessage(sizeBytes: Long): String =
        strings.get(
            R.string.imp_msg_gpx_too_large,
            ImportSizeCaps.GPX_BYTES / (1024 * 1024),
            ImportSizeCaps.GPX_BYTES,
            sizeBytes / (1024 * 1024),
        )

    private fun requireGeometry(pointCount: Int) {
        if (pointCount == 0) {
            throw ImportException(ImportErrorCode.CORRUPT_FILE, strings.get(R.string.imp_msg_gpx_empty))
        }
    }

    companion object {
        /** Summaries retained across preview→import; each is a few strings, so the bound is ample. */
        private const val MAX_CACHED_SUMMARIES = 8
    }
}

/** True when the file carries OsmAnd extension elements (the reader keys them `osmand:…`) at layer level or on any item. */
private fun CustomMapLayer.usesOsmAnd(): Boolean {
    fun Map<String, String>.osm() = keys.any { it.startsWith("osmand:") }
    return extensions.osm() || metadata.extensions.osm() || style.extensions.osm() ||
        pointGroups.values.any { it.extensions.osm() } ||
        waypoints.any { it.extensions.osm() } ||
        (routes + tracks).any { p -> p.extensions.osm() || p.segments.any { it.extensions.osm() } } ||
        areas.any { it.extensions.osm() }
}

/** Drops point geometry while keeping the metadata the preview card renders. */
private fun CustomMapLayer.summaryCopy(): CustomMapLayer = copy(
    waypoints = emptyList(),
    routes = emptyList(),
    tracks = emptyList(),
    areas = emptyList(),
)