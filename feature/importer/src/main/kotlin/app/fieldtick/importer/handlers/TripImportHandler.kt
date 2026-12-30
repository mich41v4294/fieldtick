package app.fieldtick.importer.handlers

import app.fieldtick.data.SharedTrips
import app.fieldtick.data.TripFindData
import app.fieldtick.data.TripSessionData
import app.fieldtick.data.TripSpectrumData
import app.fieldtick.data.db.CustomMapLayerRecord
import app.fieldtick.data.db.Find
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.data.db.SpectrumSnapshot
import app.fieldtick.data.db.VoiceNote
import app.fieldtick.detector.DEFAULT_DRIVER
import app.fieldtick.export.ExportFind
import app.fieldtick.export.ExportTrack
import app.fieldtick.export.ExportTrackPoint
import app.fieldtick.export.GpxWriter
import app.fieldtick.export.TripArchive
import app.fieldtick.export.TripError
import app.fieldtick.export.TripException
import app.fieldtick.export.TripFormat
import app.fieldtick.export.TripJpeg
import app.fieldtick.export.TripManifest
import app.fieldtick.export.TripVoiceRef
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
import app.fieldtick.importer.OpenTarget
import app.fieldtick.importer.R
import app.fieldtick.importer.StagedImportFile
import app.fieldtick.importer.TripImportMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.ceil

/**
 * Imports a FieldTick trip file (`*.fieldtick`, see `docs/IMPORT_FORMATS.md`).
 *
 * - **Merge** copies the sessions, finds, spectra and (optionally) photos into the records in one transaction.
 *   Rows whose UUID already exists are skipped, so importing the same trip twice - or your own export - adds
 *   nothing and never overwrites local edits. Everything is stored private, with a "From <trip>" origin label.
 * - **Layer only** keeps nothing in the records: the trip becomes one GPX map layer that can be switched on and
 *   off in the map's layer list.
 *
 * Safety: the archive is read through [TripArchive] (entry-name whitelist, entry/total byte counting, no
 * extraction to paths), photos must be real JPEGs of bounded size and are metadata-stripped again here, and no
 * device identifier from the file is ever stored (the file contains none by design).
 */
class TripImportHandler(
    private val backend: ImportBackend,
    private val strings: ImportStrings,
) : ImportHandler {
    override val id: String = "fieldtick.trip"
    override val kind: ImportKind = ImportKind.TRIP

    override suspend fun detect(file: StagedImportFile, sniff: FileSniff): ImportConfidence {
        if (!sniff.isZip || sniff.zipHasDatabase) return ImportConfidence.NONE
        val manifest = sniff.zipManifestJson ?: return ImportConfidence.NONE
        return try {
            TripArchive.parseManifest(manifest)
            ImportConfidence.EXACT
        } catch (e: TripException) {
            // A newer format is still ours: say so in the preview instead of "unsupported file".
            if (e.code == TripError.UNSUPPORTED_VERSION) ImportConfidence.EXACT else ImportConfidence.NONE
        }
    }

    override suspend fun preview(file: StagedImportFile): ImportPreview = open(file).use { a ->
        val m = a.manifest
        val finds = guard { a.readFinds() }
        val sessionUuids = a.sessionEntries.mapNotNull(::uuidOfSessionEntry)
        val spectrumUuids = a.spectrumEntries.mapNotNull(::uuidOfSpectrumEntry)
        val existing = backend.existingTripUuids(sessionUuids, finds.map { it.uuid }, spectrumUuids)
        val newSessions = sessionUuids.count { it !in existing.sessions }
        val newFinds = finds.count { it.uuid !in existing.finds }
        ImportPreview.Trip(
            title = displayTitle(m, file),
            fileName = file.displayName,
            sizeBytes = file.sizeBytes,
            tripTitle = m.title,
            author = m.author,
            createdAtMs = m.createdAtMs,
            appVersion = m.appVersion,
            sessionCount = a.sessionEntries.size,
            findCount = finds.size,
            photoCount = a.photoEntries.size,
            voiceNoteCount = a.voiceEntries.size,
            areaCount = if (a.hasAreas) guard { a.readAreas() }.size else 0,
            spectrumCount = a.spectrumEntries.size,
            newSessionCount = newSessions,
            newFindCount = newFinds,
            startMs = m.startMs,
            endMs = m.endMs,
            roundedToM = m.roundedToM,
            warning = if (a.sessionEntries.isEmpty() && finds.isEmpty()) {
                strings.get(R.string.imp_msg_trip_empty)
            } else if (newSessions == 0 && newFinds == 0) {
                strings.get(R.string.imp_msg_trip_all_known)
            } else {
                null
            },
        )
    }

    override suspend fun import(file: StagedImportFile, options: ImportOptions): ImportResult = try {
        open(file).use { archive ->
            when (options.tripMode) {
                TripImportMode.MERGE -> merge(file, archive, options)
                TripImportMode.LAYER_ONLY -> asLayer(file, archive)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: ImportException) {
        ImportResult.Failure(
            kind, e.message,
            securityViolation = e.code == ImportErrorCode.UNSAFE_ZIP_PATH || e.code == ImportErrorCode.ZIP_BOMB,
        )
    } catch (e: OutOfMemoryError) {
        ImportResult.Failure(kind, strings.get(R.string.imp_msg_import_oom))
    } catch (e: Exception) {
        ImportResult.Failure(kind, strings.get(R.string.imp_msg_trip_failed))
    }

    // ---------------------------------------------------------------------------------------------------------

    private suspend fun merge(file: StagedImportFile, archive: TripArchive, options: ImportOptions): ImportResult {
        val m = archive.manifest
        val label = originLabel(m, file)
        val finds = guard { archive.readFinds() }
        val tracks = archive.sessionEntries.map { entry -> guard { archive.readTrack(entry) } }
        val spectra = archive.spectrumEntries.map { entry -> guard { archive.readSpectrum(entry) } }
        if (tracks.isEmpty() && finds.isEmpty()) return ImportResult.Failure(kind, strings.get(R.string.imp_msg_trip_empty))

        val existing = backend.existingTripUuids(tracks.map { it.uuid }, finds.map { it.uuid }, spectra.map { it.uuid })
        val deviceKey = "shared:${m.tripUuid}"

        // Known sessions go along without samples: the repository skips them (never overwrites) but still reports
        // the existing session as the "Open" target of a repeated import.
        val sessions = tracks.map { t ->
            val n = if (t.uuid in existing.sessions) 0 else t.sampleCount
            val samples = ArrayList<SamplePoint>(n)
            for (i in 0 until n) {
                val lat = t.lat[i].takeIf { it.isFinite() }
                val lon = t.lon[i].takeIf { it.isFinite() }
                samples += SamplePoint(
                    sessionId = 0,
                    wallMs = t.wallMs[i],
                    elapsedMs = (t.wallMs[i] - t.startMs).coerceAtLeast(0L),
                    cps = t.cps[i],
                    cpsErrPct = t.cpsErrPct[i],
                    doseRateMicroSvH = t.doseRateMicroSvH[i],
                    doseRateErrPct = t.doseRateErrPct[i],
                    lat = if (lat != null && lon != null) lat else null,
                    lon = if (lat != null && lon != null) lon else null,
                    accuracyM = t.accuracyM[i].takeIf { it.isFinite() }?.toFloat(),
                    altitudeM = t.altitudeM[i].takeIf { it.isFinite() },
                )
            }
            TripSessionData(
                Session(
                    uuid = t.uuid,
                    startWallMs = t.startMs,
                    endWallMs = t.endMs,
                    deviceSerial = "",
                    deviceModel = t.deviceModel,
                    name = t.name,
                    note = t.note,
                    backgroundCps = t.backgroundCps,
                    backgroundMicroSvH = t.backgroundMicroSvH,
                    backgroundCapturedAt = t.backgroundCapturedAtMs,
                    maxDoseRate = t.maxDoseRate,
                    maxCps = t.maxCps,
                    sessionDoseMicroSv = t.sessionDoseMicroSv,
                    distanceM = t.distanceM,
                    sampleCount = n,
                    // A friend's spots are never published by accident from the user's own flows.
                    isPrivate = true,
                    deviceDriver = t.deviceDriver,
                    deviceKey = deviceKey,
                    originTripUuid = m.tripUuid,
                    originLabel = label,
                ),
                samples,
            )
        }

        // Photos are only copied for finds that will actually be added.
        // The sender's saved areas (optional section), read and validated before any file is copied or record stored:
        // a broken areas.json fails the import cleanly, and the small section is read before the photos use up the
        // archive's read budget (a photo over budget is skipped, the areas would fail the import).
        val areas = if (options.tripIncludeAreas && archive.hasAreas) {
            guard { archive.readAreas() }.map { a ->
                val ring = { r: List<app.fieldtick.export.TripPoint> -> r.map { app.fieldtick.model.coverage.GeoPoint(it.lat, it.lon) } }
                a.name to app.fieldtick.model.coverage.GeoPolygon(ring(a.outer), a.holes.map(ring))
            }
        } else {
            null
        }
        val written = ArrayList<File>()
        // Files the committed records point to: never deleted, whatever fails afterwards (a re-import skips the finds
        // that already exist, so their photos and voice notes would be gone for good).
        var committed: Set<String> = emptySet()
        val findData = ArrayList<TripFindData>()
        try {
            for (f in finds) {
                if (f.uuid in existing.finds) continue
                val names = if (options.tripIncludePhotos) copyPhotos(archive, f.photos, written) else emptyList()
                val voice = if (options.tripIncludeVoiceNotes) copyVoiceNotes(archive, f.voiceNotes, written) else emptyList()
                findData += TripFindData(
                    Find(
                        uuid = f.uuid,
                        wallMs = f.wallMs,
                        lat = f.lat.takeIf { f.hasPosition },
                        lon = f.lon.takeIf { f.hasPosition },
                        accuracyM = f.accuracyM?.toFloat(),
                        name = f.name,
                        note = f.note,
                        photoPaths = names,
                        peakDoseRate = f.doseRateMicroSvH,
                        peakCps = f.cps,
                        ratio = f.ratio,
                        isPrivate = true,
                        originTripUuid = m.tripUuid,
                        originLabel = label,
                    ),
                    sessionUuid = f.sessionUuid,
                    spectrumUuid = f.spectrumUuid,
                    voiceNotes = voice,
                )
            }
            val spectrumData = spectra.filter { it.uuid !in existing.spectra }.map { s ->
                TripSpectrumData(
                    SpectrumSnapshot(
                        uuid = s.uuid,
                        startWallMs = s.startMs,
                        endWallMs = s.endMs,
                        realTimeS = s.realTimeS,
                        liveTimeS = s.liveTimeS,
                        a0 = s.a0, a1 = s.a1, a2 = s.a2,
                        counts = s.counts,
                        deviceSerial = "",
                        deviceModel = s.deviceModel,
                        name = s.name,
                        note = s.note,
                        // A friend's background does not describe this user's detector.
                        isBackground = false,
                        deviceDriver = DEFAULT_DRIVER,
                        deviceKey = deviceKey,
                    ).copy(a3 = s.a3, calibration = s.calibration),
                    findUuid = s.findUuid,
                    sessionUuid = s.sessionUuid,
                )
            }
            // Stored as one unit: a cancel landing as the commit returns must not leave the committed finds without their
            // files (the catch below only spares files it knows were committed).
            val outcome = withContext(NonCancellable) { backend.importTrip(m.tripUuid, sessions, findData, spectrumData) }
            committed = outcome.usedPhotoNames + outcome.usedVoiceNames
            // Added next to the records, identical ones are skipped.
            val areasAdded = if (areas != null) backend.importSharedAreas(areas, label) else 0
            // Photos of finds that turned out to exist already (race) are not referenced: remove them.
            written.filter { it.name !in outcome.usedPhotoNames && it.name !in outcome.usedVoiceNames }.forEach { it.delete() }
            val added = outcome.sessionsAdded + outcome.findsAdded + outcome.spectraAdded
            val target = outcome.firstSessionId?.let { OpenTarget.Session(it) }
                ?: outcome.firstFindId?.let { OpenTarget.Find(it) }
            return if (added == 0 && areasAdded == 0) {
                ImportResult.Success(
                    kind = kind,
                    title = strings.get(R.string.imp_msg_trip_known_title),
                    message = strings.get(R.string.imp_msg_trip_known_message),
                    openTarget = target,
                )
            } else {
                ImportResult.Success(
                    kind = kind,
                    title = strings.get(R.string.imp_msg_trip_imported_title),
                    message = strings.get(
                        R.string.imp_msg_trip_imported_message,
                        outcome.sessionsAdded, outcome.findsAdded, outcome.sessionsSkipped + outcome.findsSkipped, label,
                    ) + if (areasAdded > 0) " " + strings.get(R.string.imp_msg_trip_areas_added, areasAdded) else "",
                    openTarget = target,
                )
            }
        } catch (e: Throwable) {
            written.filter { it.name !in committed }.forEach { it.delete() }
            throw e
        }
    }

    /** Copies the listed photo entries into the photo store (validated, re-stripped); returns the stored names. */
    private fun copyPhotos(archive: TripArchive, entries: List<String>, written: MutableList<File>): List<String> {
        val names = ArrayList<String>()
        for (entry in entries.take(MAX_PHOTOS_PER_FIND)) {
            val bytes = try {
                archive.readPhoto(entry)
            } catch (e: TripException) {
                if (e.code == TripError.ZIP_BOMB && e.message.orEmpty().startsWith("Archive")) throw e.toImport()
                continue
            }
            if (!TripJpeg.isJpeg(bytes)) continue
            val info = TripJpeg.inspect(bytes) ?: continue
            if (info.width.toLong() * info.height > TripFormat.MAX_PHOTO_PIXELS) continue
            // Whatever the sender's app did, no EXIF/XMP/comment from the file ends up on this device.
            val clean = TripJpeg.stripMetadata(bytes) ?: continue
            val target = backend.newPhotoFile("trip", "jpg")
            target.parentFile?.mkdirs()
            target.writeBytes(clean)
            written += target
            names += target.name
        }
        return names
    }

    /** Copies the listed voice entries into the voice store (must be real MP4 audio of bounded size); returns the rows to attach. */
    private fun copyVoiceNotes(archive: TripArchive, refs: List<TripVoiceRef>, written: MutableList<File>): List<VoiceNote> {
        val notes = ArrayList<VoiceNote>()
        for (ref in refs.take(TripFormat.MAX_VOICE_NOTES_PER_FIND)) {
            val bytes = try {
                archive.readVoice(ref.entry)
            } catch (e: TripException) {
                if (e.code == TripError.ZIP_BOMB && e.message.orEmpty().startsWith("Archive")) throw e.toImport()
                continue
            }
            if (!TripFormat.isMp4Audio(bytes)) continue
            val target = backend.newVoiceNoteFile()
            target.parentFile?.mkdirs()
            target.writeBytes(bytes)
            written += target
            notes += VoiceNote(
                findId = 0, fileName = target.name, durationMs = ref.durationMs,
                createdAtWallMs = ref.createdMs.takeIf { it > 0 } ?: 0L, label = ref.label,
            )
        }
        return notes
    }

    private suspend fun asLayer(file: StagedImportFile, archive: TripArchive): ImportResult {
        val m = archive.manifest
        val hash = SharedTrips.layerHash(m.tripUuid)
        if (backend.findImportedMapLayerByHash(hash) != null) {
            return ImportResult.Success(
                kind = kind,
                title = strings.get(R.string.imp_msg_trip_known_title),
                message = strings.get(R.string.imp_msg_trip_layer_known),
                openTarget = OpenTarget.Map,
            )
        }
        val label = originLabel(m, file)
        val points = ArrayList<ExportTrackPoint>()
        val sessionEntries = archive.sessionEntries
        val perTrackBudget = (MAX_LAYER_POINTS / maxOf(1, sessionEntries.size)).coerceAtLeast(500)
        for (entry in sessionEntries) {
            val t = guard { archive.readTrack(entry) }
            val withFix = (0 until t.sampleCount).filter { t.lat[it].isFinite() && t.lon[it].isFinite() }
            val stride = maxOf(1, ceil(withFix.size.toDouble() / perTrackBudget).toInt())
            for ((k, i) in withFix.withIndex()) {
                if (k % stride != 0) continue
                points += ExportTrackPoint(
                    wallMs = t.wallMs[i], lat = t.lat[i], lon = t.lon[i],
                    accuracyM = t.accuracyM[i].takeIf { it.isFinite() },
                    altitudeM = t.altitudeM[i].takeIf { it.isFinite() },
                    doseRateMicroSvH = t.doseRateMicroSvH[i], cps = t.cps[i],
                )
            }
        }
        val finds = guard { archive.readFinds() }.filter { it.hasPosition }.map { f ->
            ExportFind(
                name = f.name, wallMs = f.wallMs, lat = f.lat, lon = f.lon,
                doseRateMicroSvH = f.doseRateMicroSvH, cps = f.cps, ratio = f.ratio, note = f.note, accuracyM = f.accuracyM,
            )
        }
        if (points.isEmpty() && finds.isEmpty()) return ImportResult.Failure(kind, strings.get(R.string.imp_msg_trip_layer_empty))
        points.sortBy { it.wallMs }
        val gpx = File(file.file.parentFile ?: file.file.absoluteFile.parentFile, "shared-trip-layer.gpx")
        gpx.outputStream().buffered().use { out ->
            out.writer(Charsets.UTF_8).let { w ->
                GpxWriter.write(ExportTrack(name = label, points = points), finds, w, creator = "FieldTick")
                w.flush()
            }
        }
        try {
            backend.importMapLayer(
                CustomMapLayerRecord(
                    contentHash = hash,
                    name = label,
                    sourceLabel = SharedTrips.LAYER_SOURCE_PREFIX + m.tripUuid,
                    createdAtWallMs = System.currentTimeMillis(),
                ),
                gpx,
            )
        } finally {
            gpx.delete()
        }
        return ImportResult.Success(
            kind = kind,
            title = strings.get(R.string.imp_msg_trip_layer_title),
            message = strings.get(R.string.imp_msg_trip_layer_message, label),
            openTarget = OpenTarget.Map,
        )
    }

    // ---------------------------------------------------------------------------------------------------------

    private fun open(file: StagedImportFile): TripArchive = guard { TripArchive.open(file.file) }

    private inline fun <T> guard(block: () -> T): T = try {
        block()
    } catch (e: TripException) {
        throw e.toImport()
    }

    private fun TripException.toImport(): ImportException {
        val (importCode, res) = when (code) {
            TripError.NOT_A_TRIP -> ImportErrorCode.UNSUPPORTED_FORMAT to R.string.imp_msg_trip_err_not_trip
            TripError.UNSUPPORTED_VERSION -> ImportErrorCode.UNSUPPORTED_FORMAT to R.string.imp_msg_trip_err_version
            TripError.UNSAFE_PATH -> ImportErrorCode.UNSAFE_ZIP_PATH to R.string.imp_msg_trip_err_unsafe
            TripError.ZIP_BOMB -> ImportErrorCode.ZIP_BOMB to R.string.imp_msg_trip_err_bomb
            TripError.TOO_LARGE -> ImportErrorCode.TOO_LARGE to R.string.imp_msg_trip_err_large
            TripError.CORRUPT -> ImportErrorCode.CORRUPT_FILE to R.string.imp_msg_trip_err_corrupt
        }
        return ImportException(importCode, strings.get(res), this)
    }

    private fun uuidOfSessionEntry(entry: String): String? =
        TripFormat.normalizeUuid(entry.removePrefix(TripFormat.SESSIONS_DIR).removeSuffix(".json"))

    private fun uuidOfSpectrumEntry(entry: String): String? =
        TripFormat.normalizeUuid(entry.removePrefix(TripFormat.SPECTRA_DIR).removeSuffix(".json"))

    private fun displayTitle(m: TripManifest, file: StagedImportFile): String =
        m.title.ifBlank { file.displayName.substringBeforeLast('.') }

    /** "Title · Author" (either may be missing); falls back to the file name. */
    private fun originLabel(m: TripManifest, file: StagedImportFile): String =
        listOf(m.title, m.author).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { file.displayName.substringBeforeLast('.') }

    private companion object {
        const val MAX_PHOTOS_PER_FIND = 12
        /** The map draws at most 100 000 points per layer; stay well below. */
        const val MAX_LAYER_POINTS = 40_000
    }
}
