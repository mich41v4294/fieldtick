package app.fieldtick.ui.records

import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.data.db.SpectrumSnapshot
import app.fieldtick.data.db.calibrationProvenance
import app.fieldtick.data.storage.FileStore
import app.fieldtick.export.BgeigieLogWriter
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
import app.fieldtick.export.KeptRange
import app.fieldtick.export.ShareTrim
import app.fieldtick.importer.trip.TripTrim
import app.fieldtick.model.SharingConfig
import app.fieldtick.signal.spectrum.SpectrumEnergy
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
        /** The other members of the session's group outing; their tracks and finds go into GPX/KML/GeoJSON (consent applied here). */
        group: GroupShareSnapshot? = null,
        /**
         * "Trim start and end": samples (with or without a position) and finds outside the kept window stay out of the file, the
         * other members' tracks are trimmed at their own ends. The caller refuses a share that would be trimmed away entirely.
         */
        trim: ShareTrim = ShareTrim.OFF,
    ): File {
        val window = TripTrim.window(samples, trim, session.id)
        require(!window.blocked) { "Trimming would leave nothing" }
        @Suppress("NAME_SHADOWING") val samples = TripTrim.keep(samples, window)
        @Suppress("NAME_SHADOWING") val finds = finds.filter { window.keeps(it.wallMs) }
        val blur = if (publish) SharingConfig.publishBlur(blurMeters, exactConfirmed) else blurMeters.coerceAtLeast(0)
        // Friends' tracks: their own ends by the Settings rule, and only the time the user kept of their walk.
        val others = GroupShare.export(group, publish, blur, trim.spec, clip = if (window.trimmed) KeptRange(window.fromMs, window.toMs) else null)
        val exportTrack = track(session, title, samples, blur, publish)
        val name = if (format == SessionExportFormat.LOG) {
            // bGeigie-style name (device id + month/day, UTC); the id is made up from the serial, which is never written.
            BgeigieLogWriter.fileName(BgeigieLogWriter.deviceIdFor(session.deviceSerial), exportTrack.points.firstOrNull()?.wallMs ?: session.startWallMs)
        } else fileName(title, session.startWallMs, format.extension, if (publish) max(blur, 1) else 0, zone)
        val file = files.newExportFile(name)
        // Published (blurred) files carry only the user's public finds, without private details.
        val exportFinds = finds.filter { !publish || !it.isPrivate }
            .map { exportFind(it, blur, publish) }
            .filter { validPosition(it.lat, it.lon) } + others.finds.filter { validPosition(it.lat, it.lon) }
        val extraTracks = others.tracks.filter { t -> t.points.any { validPosition(it.lat, it.lon) } }
        file.outputStream().buffered().use { out ->
            when (format) {
                SessionExportFormat.RCTRK -> RcTrackWriter.write(track(session, title, samples, blur, publish), out)
                SessionExportFormat.CSV -> CsvWriter.write(csvSamples(session, samples, blur), out)
                SessionExportFormat.GPX -> GpxWriter.write(track(session, title, samples, blur, publish), exportFinds, out, CREATOR, extraTracks = extraTracks)
                SessionExportFormat.KML -> KmlWriter.write(track(session, title, samples, blur, publish), exportFinds, out, zone = zone, extraTracks = extraTracks)
                SessionExportFormat.GEOJSON -> GeoJsonWriter.write(track(session, title, samples, blur, publish), exportFinds, out, extraTracks = extraTracks)
                SessionExportFormat.LOG -> BgeigieLogWriter.write(exportTrack.copy(deviceSerial = session.deviceSerial.ifBlank { null }), out, CREATOR)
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
        a3 = s.a3,
        calibration = s.calibrationProvenance,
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

    /**
     * `channel,energy_center_kev,counts[,background_counts]` — one row per channel, dot decimals. The energy is the
     * channel's centre, `E(channel + 0.5)`; the header's `calibration=` coefficients are in the N42 convention (channel
     * lower edge, first channel at 0.0), the same values the N42 and RadiaCode XML exports carry, followed by where
     * they came from (`calibration_source=`, see [app.fieldtick.model.CalibrationProvenance.summary]). An uncalibrated
     * spectrum (stored `[0, 1]`) has no energy column and `calibration=none`: its numbers are channels, never keV.
     * A calibrated one gets an informational `# total_energy_kev=…,energy_rate_kev_s=…` line ([totalEnergyLine]).
     */
    fun writeSpectrumCsv(s: ExportSpectrum, w: Writer) {
        val bg = s.background
        w.write("# ${CsvWriter.quote(s.name.ifBlank { "spectrum" })}\r\n")
        w.write("# real_time_s=${ExportFormat.decimal(s.realTimeS, 3)}")
        s.liveTimeS?.let { w.write(",live_time_s=${ExportFormat.decimal(it, 3)}") }
        val uncal = s.isUncalibrated
        if (uncal) {
            // No energy scale: no keV column and no coefficients that could be read as one.
            w.write(",calibration=none")
        } else {
            w.write(",calibration=${s.coefficients.joinToString(";") { ExportFormat.shortest(it) }}")
            w.write(",calibration_convention=n42_lower_edge")
        }
        s.calibration?.takeIf { !uncal }?.let { w.write(",calibration_source=${CsvWriter.quote(it.summary(ExportFormat::isoUtcSeconds))}") }
        w.write("\r\n")
        // The note (the user's own, plus the indicative isotope analysis when there is one) rides along like in N42/XML.
        if (uncal) w.write("# uncalibrated: the x axis is the channel number, not keV; run an energy calibration to get energies\r\n")
        else totalEnergyLine(s)?.let { w.write(it) }
        for (line in s.note.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }) w.write("# note: $line\r\n")
        val energyColumn = if (uncal) "" else "energy_center_kev,"
        w.write(if (bg != null) "channel,${energyColumn}counts,background_counts\r\n" else "channel,${energyColumn}counts\r\n")
        for (ch in s.counts.indices) {
            w.write(ch.toString()); w.write(",")
            if (!uncal) { w.write(ExportFormat.fixed(s.channelCentreKeV(ch), 2)); w.write(",") }
            w.write(s.counts[ch].toString())
            if (bg != null) { w.write(","); w.write(bg.counts.getOrElse(ch) { 0 }.toString()) }
            w.write("\r\n")
        }
    }

    /**
     * `# total_energy_kev=…,energy_rate_kev_s=…`: Σ counts × channel-centre energy of the whole (gross) spectrum and its
     * rate per live second (real time when live time is unknown), as the Spectrum screen shows them ([SpectrumEnergy]).
     * Informational only; the rate is left out when no time is known, the line when the sum is not finite.
     */
    internal fun totalEnergyLine(s: ExportSpectrum): String? {
        val counts = DoubleArray(s.counts.size) { s.counts[it].toDouble() }
        val e = SpectrumEnergy.ofStored(counts, s.coefficients, s.liveTimeS, s.realTimeS)
        if (!e.totalKeV.isFinite()) return null
        val rate = e.rateKeVPerS?.takeIf { it.isFinite() }?.let { ",energy_rate_kev_s=${ExportFormat.decimal(it, 3)}" } ?: ""
        return "# total_energy_kev=${ExportFormat.decimal(e.totalKeV, 1)}$rate\r\n"
    }

    // ---------------------------------------------------------------------------------------------

    /**
     * e.g. `Jachymov dump-20261223-1405.rctrk`, `…-shared.rctrk` when blurred. A title that already carries the date
     * ("Walk Wed 23 Dec", "Spectrum_2026-12-23 14-05-00": the app's default names) gets no second date: only the time,
     * or nothing when the title has the time too. See [stampFor].
     */
    fun fileName(title: String, wallMs: Long, extension: String, blurMeters: Int, zone: ZoneId): String {
        val base = FileStore.sanitizeFileName(title.trim().ifEmpty { "fieldtick" }).take(60).trimEnd('.', ' ', '_')
        val stamp = stampFor(title, wallMs, zone)
        val suffix = if (blurMeters > 0) "-shared" else ""
        return "$base${if (stamp.isEmpty()) "" else "-$stamp"}$suffix.$extension"
    }

    /**
     * A trip file: `FieldTick-trip-2026-12-27-0954.fieldtick` (`-shared` when rounded), like the backup's name, so the default
     * locale-formatted title ("Trip Sun 27 Dec") never ends up in a file name. A title the user typed is kept ([fileName]).
     */
    fun tripFileName(title: String, customTitle: Boolean, wallMs: Long, extension: String, blurMeters: Int, zone: ZoneId): String {
        if (customTitle) return fileName(title, wallMs, extension, blurMeters, zone)
        val stamp = ExportFormat.pattern(wallMs, "yyyy-MM-dd-HHmm", zone)
        return "FieldTick-trip-$stamp${if (blurMeters > 0) "-shared" else ""}.$extension"
    }

    private val ISO_DATE = Regex("""(?<!\d)(19|20)\d{2}[-_./ ]?\d{1,2}[-_./ ]?\d{1,2}(?!\d)""")
    private val ISO_DATE_TIME = Regex("""(?<!\d)(19|20)\d{2}[-_./ ]?\d{1,2}[-_./ ]?\d{1,2}[ T_-]?\d{2}[-:._]?\d{2}(?!\d)""")
    private val DAY_MONTH_NUMERIC = Regex("""(?<!\d)\d{1,2}\.\s?\d{1,2}\.""")
    private val MONTH_PATTERNS = listOf("d MMM", "d MMMM", "d. MMM", "d. MMMM", "MMM d", "MMMM d")
    private val NAME_LOCALES = listOf(java.util.Locale.ENGLISH, java.util.Locale.forLanguageTag("cs"), java.util.Locale.forLanguageTag("sk"))

    /** The part of the file name that says when: `yyyyMMdd-HHmm`, just `HHmm` when [title] has the date, "" when it has both. */
    fun stampFor(title: String, wallMs: Long, zone: ZoneId): String {
        val time = ExportFormat.pattern(wallMs, "HHmm", zone)
        if (ISO_DATE_TIME.containsMatchIn(title)) return ""
        val hasDate = ISO_DATE.containsMatchIn(title) || DAY_MONTH_NUMERIC.containsMatchIn(title) || mentionsMonthName(title, wallMs, zone)
        // "Spektrum 27. 12. 09_14": the time is in the title too.
        if (hasDate && Regex("(?<!\\d)" + time.take(2) + "[-:._h ]?" + time.drop(2) + "(?!\\d)").containsMatchIn(title)) return ""
        return if (hasDate) time else ExportFormat.pattern(wallMs, "yyyyMMdd", zone) + "-" + time
    }

    private fun mentionsMonthName(title: String, wallMs: Long, zone: ZoneId): Boolean {
        val lower = title.lowercase()
        val at = java.time.Instant.ofEpochMilli(wallMs)
        val locales = (listOf(java.util.Locale.getDefault()) + NAME_LOCALES).distinct()
        return locales.any { loc ->
            MONTH_PATTERNS.any { p ->
                runCatching { java.time.format.DateTimeFormatter.ofPattern(p, loc).withZone(zone).format(at).lowercase() }.getOrNull()
                    ?.let { it in lower } == true
            }
        }
    }

    fun validPosition(lat: Double, lon: Double): Boolean =
        lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0 && !(lat == 0.0 && lon == 0.0)

    /** MIME for `ACTION_SEND` / SAF. `.rctrk` is declared as octet-stream for SAF so providers keep the extension. */
    fun sessionMime(format: SessionExportFormat, forSaf: Boolean): String =
        if (forSaf && (format == SessionExportFormat.RCTRK || format == SessionExportFormat.LOG)) "application/octet-stream" else format.mime
}
