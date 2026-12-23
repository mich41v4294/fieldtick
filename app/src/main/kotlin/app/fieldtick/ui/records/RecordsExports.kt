package app.fieldtick.ui.records

import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.data.db.SpectrumSnapshot
import app.fieldtick.data.storage.FileStore
import app.fieldtick.export.CoordinateBlur
import app.fieldtick.export.CsvWriter
import app.fieldtick.export.ExportFind
import app.fieldtick.export.ExportFormat
import app.fieldtick.export.ExportSample
import app.fieldtick.export.ExportSpectrum
import app.fieldtick.export.ExportTrack
import app.fieldtick.export.ExportTrackPoint
import app.fieldtick.export.GeoJsonWriter
import app.fieldtick.export.GpxWriter
import app.fieldtick.export.KmlWriter
import app.fieldtick.export.N42Writer
import app.fieldtick.export.RcTrackWriter
import app.fieldtick.export.SpectrumXmlWriter
import app.fieldtick.model.SharingConfig
import app.fieldtick.sessions.format.SharePrivacy
import app.fieldtick.sessions.model.FindExportFormat
import app.fieldtick.sessions.model.FindItem
import app.fieldtick.sessions.model.SessionExportFormat
import app.fieldtick.sessions.model.SessionsMapper
import app.fieldtick.spectrum.SpectrumExportFormat
import java.io.File
import kotlin.math.max
import java.io.Writer
import java.time.ZoneId

/**
 * Writes session / find / spectrum exports into `FileStore.exportsDir` with the `:core:export` writers.
 * Pure file I/O: call on an IO dispatcher. Every function that takes `blurMeters > 0` writes **only**
 * blurred coordinates (track, finds and CSV rows), with altitude removed.
 *
 * `publish = true` marks a file meant for others (Žhavá místa, a shared find): the blur is clamped by
 * [SharingConfig.publishBlur] (≥ 100 m unless the user confirmed the exact location for this share), and
 * notes, private finds, photo names and the detector serial are left out. `publish` is always passed
 * explicitly — an exact (confirmed) publish is still a publish.
 */
object RecordsExports {
    const val CREATOR = "FieldTick"

    // ---------------------------------------------------------------------------------------------
    // Sessions
    // ---------------------------------------------------------------------------------------------

    /** Geotagged samples as export track points (samples without a valid fix are skipped). */
    fun trackPoints(samples: List<SamplePoint>): List<ExportTrackPoint> = samples.mapNotNull { s ->
        val lat = s.lat
        val lon = s.lon
        if (lat == null || lon == null || !validPosition(lat, lon)) return@mapNotNull null
        ExportTrackPoint(
            wallMs = s.wallMs, lat = lat, lon = lon,
            accuracyM = s.accuracyM?.toDouble(), altitudeM = s.altitudeM,
            doseRateMicroSvH = s.doseRateMicroSvH, cps = s.cps,
        )
    }

    fun track(session: Session, title: String, samples: List<SamplePoint>, blurMeters: Int, publish: Boolean): ExportTrack = ExportTrack(
        name = title,
        // The serial identifies the owner's detector: never in published files (the model is enough to compare).
        deviceSerial = if (publish) null else session.deviceSerial.ifBlank { null },
        deviceModel = session.deviceModel.ifBlank { null },
        points = SharePrivacy.blurTrack(trackPoints(samples), blurMeters),
        // The note is the user's own text; keep it out of published files (blurred or not).
        comment = if (publish) "" else session.note,
    )

    fun csvSamples(session: Session, samples: List<SamplePoint>, blurMeters: Int): List<ExportSample> {
        val bg = session.backgroundMicroSvH?.takeIf { it > 0 && it.isFinite() }
        return samples.map { s ->
            var lat = s.lat
            var lon = s.lon
            var acc = s.accuracyM?.toDouble()
            var alt = s.altitudeM
            if (blurMeters > 0) {
                if (lat != null && lon != null && validPosition(lat, lon)) {
                    val b = CoordinateBlur.blur(lat, lon, blurMeters)
                    lat = b.lat; lon = b.lon; acc = blurMeters.toDouble()
                } else {
                    lat = null; lon = null; acc = null
                }
                alt = null
            }
            ExportSample(
                wallMs = s.wallMs,
                doseRateMicroSvH = s.doseRateMicroSvH,
                cps = s.cps,
                doseRateErrPct = s.doseRateErrPct.takeIf { it > 0 },
                cpsErrPct = s.cpsErrPct.takeIf { it > 0 },
                lat = lat, lon = lon, accuracyM = acc, altitudeM = alt,
                ratio = bg?.let { s.doseRateMicroSvH / it },
            )
        }
    }

    /** Writes a session export and returns the file. */
    fun writeSession(
        files: FileStore,
        format: SessionExportFormat,
        session: Session,
        title: String,
        samples: List<SamplePoint>,
        finds: List<FindItem>,
        blurMeters: Int,
        zone: ZoneId = ZoneId.systemDefault(),
        /** For others (Žhavá místa): no notes, no serial, no private finds, blur ≥ 100 m unless [exactConfirmed]. */
        publish: Boolean,
        /** The user confirmed "Exact location" for this one share (only meaningful with [publish] and blur 0). */
        exactConfirmed: Boolean = false,
    ): File {
        val blur = if (publish) SharingConfig.publishBlur(blurMeters, exactConfirmed) else blurMeters.coerceAtLeast(0)
        val file = files.newExportFile(fileName(title, session.startWallMs, format.extension, if (publish) max(blur, 1) else 0, zone))
        // Published (blurred) files carry only the user's public finds, without private details.
        val exportFinds = finds.filter { !publish || !it.isPrivate }
            .map { exportFind(it, blur, publish) }
            .filter { validPosition(it.lat, it.lon) }
        file.outputStream().buffered().use { out ->
            when (format) {
                SessionExportFormat.RCTRK -> RcTrackWriter.write(track(session, title, samples, blur, publish), out)
                SessionExportFormat.CSV -> CsvWriter.write(csvSamples(session, samples, blur), out)
                SessionExportFormat.GPX -> GpxWriter.write(track(session, title, samples, blur, publish), exportFinds, out, CREATOR)
                SessionExportFormat.KML -> KmlWriter.write(track(session, title, samples, blur, publish), exportFinds, out, zone = zone)
                SessionExportFormat.GEOJSON -> GeoJsonWriter.write(track(session, title, samples, blur, publish), exportFinds, out)
            }
        }
        return file
    }

    // ---------------------------------------------------------------------------------------------
    // Finds
    // ---------------------------------------------------------------------------------------------

    /**
     * The find as exported. The position is snapped by [blurMeters] (as given: callers that publish pass the
     * clamped blur); with [publish] (a share for others) the free-text note, photo file name and detector
     * serial are dropped too: a note may well describe the spot.
     */
    fun exportFind(find: FindItem, blurMeters: Int, publish: Boolean): ExportFind {
        val b = blurMeters.coerceAtLeast(0)
        val f = SharePrivacy.blurFind(SessionsMapper.exportFind(find), b)
        return if (publish) f.copy(note = "", photoFileName = null, device = find.deviceModel.ifBlank { null }) else f
    }

    /**
     * GPX/KML of one find. With [publish] the blur is clamped by [SharingConfig.publishBlur] and private
     * details are dropped ([exportFind]); otherwise [blurMeters] is applied as given (0 = exact, own copy).
     */
    fun writeFind(
        files: FileStore,
        format: FindExportFormat,
        find: FindItem,
        blurMeters: Int,
        zone: ZoneId = ZoneId.systemDefault(),
        publish: Boolean,
        exactConfirmed: Boolean = false,
    ): File {
        val blur = if (publish) SharingConfig.publishBlur(blurMeters, exactConfirmed) else blurMeters.coerceAtLeast(0)
        val f = exportFind(find, blur, publish)
        val title = find.name.ifBlank { "find" }
        val file = files.newExportFile(fileName(title, find.wallMs, format.extension, if (publish) max(blur, 1) else blur, zone))
        file.outputStream().buffered().use { out ->
            when (format) {
                FindExportFormat.GPX -> GpxWriter.write(null, listOf(f), out, CREATOR)
                FindExportFormat.KML -> KmlWriter.write(null, listOf(f), out, zone = zone)
            }
        }
        return file
    }

    // ---------------------------------------------------------------------------------------------
    // Spectra
    // ---------------------------------------------------------------------------------------------

    /** [firmware]: the detector firmware (the session's, or the live device's); null/blank = unknown. */
    fun exportSpectrum(s: SpectrumSnapshot, background: SpectrumSnapshot? = null, firmware: String? = null): ExportSpectrum = ExportSpectrum(
        counts = s.counts,
        a0 = s.a0, a1 = s.a1, a2 = s.a2,
        realTimeS = s.realTimeS,
        liveTimeS = s.liveTimeS,
        startWallMs = s.startWallMs,
        endWallMs = s.endWallMs,
        serial = s.deviceSerial.ifBlank { null },
        model = s.deviceModel.ifBlank { null },
        name = s.name,
        note = s.note,
        firmware = firmware?.trim()?.ifEmpty { null },
        background = background?.takeIf { it.counts.size == s.counts.size && it.id != s.id }?.let { exportSpectrum(it) },
    )

    /**
     * MIME for `ACTION_SEND` / SAF. N42 is XML, but SAF providers given `application/xml` append `.xml`
     * (`x.n42.xml`): for "Save to…" it is declared as octet-stream so the `.n42` extension is kept.
     */
    fun spectrumMime(format: SpectrumExportFormat, forSaf: Boolean = false): String = when (format) {
        SpectrumExportFormat.RADIACODE_XML -> "text/xml"
        SpectrumExportFormat.N42 -> if (forSaf) "application/octet-stream" else "application/xml"
        SpectrumExportFormat.CSV -> "text/csv"
    }

    fun writeSpectrum(files: FileStore, format: SpectrumExportFormat, spectrum: ExportSpectrum, zone: ZoneId = ZoneId.systemDefault()): File {
        val title = spectrum.name.ifBlank { "spectrum" }
        val file = files.newExportFile(fileName(title, spectrum.endWallMs, format.extension, 0, zone))
        file.outputStream().buffered().use { out ->
            when (format) {
                SpectrumExportFormat.RADIACODE_XML -> SpectrumXmlWriter.write(spectrum, out)
                SpectrumExportFormat.N42 -> N42Writer.write(spectrum, out, CREATOR)
                SpectrumExportFormat.CSV -> out.writer(Charsets.UTF_8).let { w -> writeSpectrumCsv(spectrum, w); w.flush() }
            }
        }
        return file
    }

    /** `channel,energy_kev,counts[,background_counts]` — one row per channel, dot decimals. */
    fun writeSpectrumCsv(s: ExportSpectrum, w: Writer) {
        val bg = s.background
        w.write("# ${CsvWriter.quote(s.name.ifBlank { "spectrum" })}\r\n")
        w.write("# real_time_s=${ExportFormat.decimal(s.realTimeS, 3)}")
        s.liveTimeS?.let { w.write(",live_time_s=${ExportFormat.decimal(it, 3)}") }
        w.write(",calibration=${ExportFormat.shortest(s.a0)};${ExportFormat.shortest(s.a1)};${ExportFormat.shortest(s.a2)}\r\n")
        w.write(if (bg != null) "channel,energy_kev,counts,background_counts\r\n" else "channel,energy_kev,counts\r\n")
        for (ch in s.counts.indices) {
            w.write(ch.toString()); w.write(",")
            w.write(ExportFormat.fixed(s.energyKeV(ch.toDouble()), 2)); w.write(",")
            w.write(s.counts[ch].toString())
            if (bg != null) { w.write(","); w.write(bg.counts.getOrElse(ch) { 0 }.toString()) }
            w.write("\r\n")
        }
    }

    // ---------------------------------------------------------------------------------------------

    /** e.g. `Jachymov dump-20261223-1405.rctrk`, `…-shared.rctrk` when blurred. */
    fun fileName(title: String, wallMs: Long, extension: String, blurMeters: Int, zone: ZoneId): String {
        val stamp = ExportFormat.pattern(wallMs, "yyyyMMdd-HHmm", zone)
        val base = FileStore.sanitizeFileName(title.trim().ifEmpty { "fieldtick" }).take(60).trimEnd('.', ' ', '_')
        val suffix = if (blurMeters > 0) "-shared" else ""
        return "$base-$stamp$suffix.$extension"
    }

    fun validPosition(lat: Double, lon: Double): Boolean =
        lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0 && !(lat == 0.0 && lon == 0.0)

    /** MIME for `ACTION_SEND` / SAF. `.rctrk` is declared as octet-stream for SAF so providers keep the extension. */
    fun sessionMime(format: SessionExportFormat, forSaf: Boolean): String =
        if (forSaf && format == SessionExportFormat.RCTRK) "application/octet-stream" else format.mime
}
