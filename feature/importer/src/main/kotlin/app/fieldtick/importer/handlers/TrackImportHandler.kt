package app.fieldtick.importer.handlers

import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.detector.DEFAULT_DRIVER
import app.fieldtick.export.RcTrackReader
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
 * Handles RadiaCode track files (`.rctrk` Android TSV or iOS JSON with `markers`).
 * Imports as a new completed session marked with `EventKinds.IMPORTED`, preserving device/serial
 * metadata and deduplicating by SHA-256 content hash.
 */
class TrackImportHandler(
    private val backend: ImportBackend,
    private val strings: ImportStrings,
) : ImportHandler {
    override val id: String = "radiacode.track"
    override val kind: ImportKind = ImportKind.TRACK

    override suspend fun detect(file: StagedImportFile, sniff: FileSniff): ImportConfidence = when {
        sniff.looksLikeTsvTrack -> ImportConfidence.EXACT
        sniff.looksLikeJsonObject && sniff.jsonSchema == null && sniff.jsonHasMarkers -> ImportConfidence.HIGH
        else -> ImportConfidence.NONE
    }

    override suspend fun preview(file: StagedImportFile): ImportPreview {
        val parsed = parseTrack(file)
        val pts = parsed.track.points
        val start = pts.minOfOrNull { it.wallMs }
        val end = pts.maxOfOrNull { it.wallMs }
        val maxDose = pts.maxOfOrNull { it.doseRateMicroSvH } ?: 0.0
        val dupId = backend.findImportedSessionByHash(file.sha256)
        val formatLabel = when (parsed.format) {
            RcTrackReader.Format.ANDROID_TSV -> strings.get(R.string.imp_msg_track_format_tsv)
            RcTrackReader.Format.IOS_JSON -> strings.get(R.string.imp_msg_track_format_json)
        }
        return ImportPreview.Track(
            title = parsed.track.name.ifBlank { file.displayName },
            fileName = file.displayName,
            sizeBytes = file.sizeBytes,
            formatLabel = formatLabel,
            trackName = parsed.track.name,
            deviceModel = parsed.track.deviceModel,
            deviceSerial = parsed.track.deviceSerial,
            pointCount = pts.size,
            skippedRows = parsed.skippedRows,
            startWallMs = start,
            endWallMs = end,
            maxDoseRateMicroSvH = maxDose,
            duplicateSessionId = dupId,
        )
    }

    override suspend fun import(file: StagedImportFile, options: ImportOptions): ImportResult = try {
        val existingId = backend.findImportedSessionByHash(file.sha256)
        if (existingId != null && !options.allowDuplicateTrack) {
            ImportResult.Failure(kind, strings.get(R.string.imp_msg_track_duplicate, existingId))
        } else {
            val parsed = parseTrack(file)
            val pts = parsed.track.points.sortedBy { it.wallMs }
            if (pts.isEmpty()) {
                ImportResult.Failure(kind, strings.get(R.string.imp_msg_track_no_points))
            } else {
                val startMs = pts.first().wallMs
                val endMs = pts.last().wallMs
                val serial = parsed.track.deviceSerial.orEmpty()
                val model = parsed.track.deviceModel.orEmpty()
                val privacy = backend.currentSettings().sharing.privateByDefault
                val note = buildString {
                    if (parsed.track.comment.isNotBlank()) {
                        append(parsed.track.comment.trim())
                        append('\n')
                    }
                    append(strings.get(R.string.imp_msg_track_note, file.displayName))
                }
                val session = Session(
                    startWallMs = startMs,
                    endWallMs = endMs,
                    deviceSerial = serial,
                    deviceModel = model,
                    firmware = "",
                    name = parsed.track.name.ifBlank { file.displayName },
                    note = note,
                    isPrivate = privacy,
                    deviceDriver = DEFAULT_DRIVER,
                    deviceKey = serial,
                )
                val samples = pts.map { p ->
                    SamplePoint(
                        sessionId = 0,
                        wallMs = p.wallMs,
                        elapsedMs = (p.wallMs - startMs).coerceAtLeast(0L),
                        cps = p.cps.takeIf { it.isFinite() } ?: 0.0,
                        cpsErrPct = 0.0,
                        doseRateMicroSvH = p.doseRateMicroSvH.takeIf { it.isFinite() } ?: 0.0,
                        doseRateErrPct = 0.0,
                        lat = p.lat,
                        lon = p.lon,
                        accuracyM = p.accuracyM?.toFloat()?.takeIf { it.isFinite() },
                        altitudeM = p.altitudeM?.takeIf { it.isFinite() },
                    )
                }
                val formatTag = when (parsed.format) {
                    RcTrackReader.Format.ANDROID_TSV -> "android_tsv"
                    RcTrackReader.Format.IOS_JSON -> "ios_json"
                }
                val sessionId = backend.importSession(
                    session = session,
                    samples = samples,
                    contentHash = file.sha256,
                    sourceLabel = file.displayName,
                    format = formatTag,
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
        ImportResult.Failure(kind, (e as? ImportException)?.message ?: strings.get(R.string.imp_msg_track_failed))
    }

    private fun parseTrack(file: StagedImportFile): RcTrackReader.Result {
        // Enforce the size cap *before* the file is materialised: a staged file can be up to the
        // 512 MiB ingestion ceiling, and readText() on it would allocate a 2×-file-size char[] (the
        // OOM the cap was meant to prevent). Peek only a small head to choose the exact cap.
        val isJson = file.file.inputStream().buffered().use { input ->
            var first = -1
            while (first < 0) {
                val c = input.read()
                if (c < 0) break
                val ch = c.toChar()
                if (ch != '\uFEFF' && !ch.isWhitespace()) first = c
            }
            first == '{'.code
        }
        val cap = ImportSizeCaps.capFor(ImportKind.TRACK, isJsonTrack = isJson)
        if (file.sizeBytes > cap) {
            throw ImportException(ImportErrorCode.TOO_LARGE, strings.get(R.string.imp_msg_track_too_large))
        }
        return try {
            file.file.inputStream().buffered().use { input ->
                // TSV streams line by line; JSON needs the whole text (bounded by the cap above).
                if (isJson) RcTrackReader.read(input.bufferedReader(Charsets.UTF_8).readText())
                else RcTrackReader.read(input.reader(Charsets.UTF_8))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ImportException(
                ImportErrorCode.CORRUPT_FILE,
                strings.get(R.string.imp_msg_track_invalid, e.message.orEmpty()),
                e,
            )
        }
    }
}
