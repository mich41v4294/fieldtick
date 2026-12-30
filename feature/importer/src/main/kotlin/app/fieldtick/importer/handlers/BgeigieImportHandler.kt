package app.fieldtick.importer.handlers

import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.detector.DEFAULT_DRIVER
import app.fieldtick.export.BgeigieLogReader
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
import app.fieldtick.importer.ImportStrings
import app.fieldtick.importer.OpenTarget
import app.fieldtick.importer.R
import app.fieldtick.importer.StagedImportFile
import kotlinx.coroutines.CancellationException
import java.util.Locale

/**
 * Safecast bGeigie logs (`$BNRDD,...*hh`). Checksums are validated per line, CPM is converted to
 * µSv/h with the per-device factor from [BgeigieLogReader.Device], and the readings become a new
 * completed session (rows with a void GPS flag are kept without a position). Shares the track
 * kind/preview with RadiaCode tracks and the same content-hash de-duplication.
 */
class BgeigieImportHandler(
    private val backend: ImportBackend,
    private val strings: ImportStrings,
) : ImportHandler {
    override val id: String = "safecast.bgeigie"
    override val kind: ImportKind = ImportKind.TRACK

    override suspend fun detect(file: StagedImportFile, sniff: FileSniff): ImportConfidence =
        if (sniff.looksLikeBgeigieLog) ImportConfidence.EXACT else ImportConfidence.NONE

    override suspend fun preview(file: StagedImportFile): ImportPreview {
        val r = parse(file)
        val pts = r.points
        val dupId = backend.findImportedSessionByHash(file.sha256)
        return ImportPreview.Track(
            title = defaultName(r, file),
            fileName = file.displayName,
            sizeBytes = file.sizeBytes,
            formatLabel = strings.get(R.string.imp_msg_track_format_bgeigie),
            trackName = defaultName(r, file),
            deviceModel = r.device.model,
            deviceSerial = r.deviceId.ifBlank { null },
            pointCount = pts.size,
            skippedRows = r.skippedRows,
            startWallMs = pts.minOfOrNull { it.wallMs },
            endWallMs = pts.maxOfOrNull { it.wallMs },
            maxDoseRateMicroSvH = pts.maxOfOrNull { it.doseRateMicroSvH } ?: 0.0,
            duplicateSessionId = dupId,
            warning = summary(r),
        )
    }

    override suspend fun import(file: StagedImportFile, options: ImportOptions): ImportResult = try {
        val existingId = backend.findImportedSessionByHash(file.sha256)
        if (existingId != null && !options.allowDuplicateTrack) {
            ImportResult.Failure(kind, strings.get(R.string.imp_msg_track_duplicate, existingId))
        } else {
            val r = parse(file)
            val pts = r.points.sortedBy { it.wallMs }
            if (pts.isEmpty()) {
                ImportResult.Failure(kind, strings.get(R.string.imp_msg_bgeigie_no_points))
            } else {
                val startMs = pts.first().wallMs
                val serial = r.deviceId
                val factor = "%.0f".format(Locale.ROOT, r.device.cpmPerMicroSvH)
                val note = buildString {
                    append(strings.get(R.string.imp_msg_track_note, file.displayName)).append('\n')
                    append(strings.get(R.string.imp_msg_bgeigie_factor, factor, r.device.model))
                    r.formatVersion?.let { append('\n').append("format=").append(it) }
                }
                val name = defaultName(r, file)
                val session = Session(
                    startWallMs = startMs,
                    endWallMs = pts.last().wallMs,
                    deviceSerial = serial,
                    deviceModel = r.device.model,
                    firmware = r.formatVersion.orEmpty(),
                    name = name,
                    note = note,
                    isPrivate = backend.currentSettings().sharing.privateByDefault,
                    deviceDriver = DEFAULT_DRIVER,
                    deviceKey = serial,
                )
                val samples = pts.map { p ->
                    SamplePoint(
                        sessionId = 0,
                        wallMs = p.wallMs,
                        elapsedMs = (p.wallMs - startMs).coerceAtLeast(0L),
                        cps = p.cps,
                        cpsErrPct = 0.0,
                        doseRateMicroSvH = p.doseRateMicroSvH,
                        doseRateErrPct = 0.0,
                        lat = p.lat,
                        lon = p.lon,
                        accuracyM = null,
                        altitudeM = p.altitudeM,
                    )
                }
                val sessionId = backend.importSession(
                    session = session,
                    samples = samples,
                    contentHash = file.sha256,
                    sourceLabel = file.displayName,
                    format = "bgeigie_log",
                )
                ImportResult.Success(
                    kind = kind,
                    title = strings.get(R.string.imp_msg_track_imported_title),
                    message = strings.get(R.string.imp_msg_track_imported_message, samples.size, session.name),
                    openTarget = OpenTarget.Session(sessionId),
                )
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: ImportException) {
        ImportResult.Failure(kind, e.message)
    } catch (e: Exception) {
        ImportResult.Failure(kind, strings.get(R.string.imp_msg_track_failed))
    }

    private fun defaultName(r: BgeigieLogReader.Result, file: StagedImportFile): String =
        file.displayName.substringBeforeLast('.').ifBlank { r.device.model }

    private fun summary(r: BgeigieLogReader.Result): String? =
        if (r.skippedRows == 0 && r.noFixRows == 0) null
        else strings.get(
            R.string.imp_msg_bgeigie_summary,
            r.skippedRows, r.badChecksumRows, r.voidCounterRows, r.noFixRows,
        )

    private fun parse(file: StagedImportFile): BgeigieLogReader.Result {
        val cap = ImportSizeCaps.capFor(ImportKind.TRACK)
        if (file.sizeBytes > cap) {
            throw ImportException(ImportErrorCode.TOO_LARGE, strings.get(R.string.imp_msg_track_too_large))
        }
        return try {
            file.file.inputStream().buffered().use { BgeigieLogReader.read(it.reader(Charsets.UTF_8)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ImportException(
                ImportErrorCode.CORRUPT_FILE,
                strings.get(R.string.imp_msg_bgeigie_invalid, e.message.orEmpty()),
                e,
            )
        }
    }
}
