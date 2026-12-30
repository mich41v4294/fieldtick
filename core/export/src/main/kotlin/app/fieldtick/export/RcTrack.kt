package app.fieldtick.export

import java.io.BufferedReader
import java.io.OutputStream
import java.io.Reader
import java.io.Writer
import java.time.ZoneId
import java.time.ZoneOffset
import app.fieldtick.geo.Coordinates

/**
 * Windows FILETIME helpers: 100-ns ticks since 1601-01-01T00:00:00Z.
 * The RadiaCode Android app writes millisecond-granular values (the last 4 digits are always 0).
 */
object FileTime {
    /** Milliseconds between 1601-01-01 and 1970-01-01. */
    const val EPOCH_DIFF_MS: Long = 11_644_473_600_000L

    /** Epoch millis → FILETIME (exact, ms granularity). */
    fun fromEpochMs(epochMs: Long): Long = (epochMs + EPOCH_DIFF_MS) * 10_000L

    /** FILETIME → epoch millis, flooring sub-millisecond ticks (also correct before 1970). */
    fun toEpochMs(fileTime: Long): Long = Math.floorDiv(fileTime, 10_000L) - EPOCH_DIFF_MS
}

/**
 * RadiaCode Android track (`.rctrk`) writer.
 *
 * Exact layout of real exports (tab-separated, LF, UTF-8 without BOM, trailing newline):
 * ```
 * Track: <name>\t<serial>\t<comment or single space>\tEC
 * Timestamp\tTime\tLatitude\tLongitude\tAccuracy\tDoseRate\tCountRate\tComment
 * <FILETIME>\t<UTC yyyy-MM-dd HH:mm:ss>\t<lat>\t<lon>\t<acc m>\t<µR/h>\t<cps>\t<comment or single space>
 * ```
 * Numbers mirror the official app: at most 7 decimals for coordinates and 2 for accuracy,
 * dose rate and count rate, **trailing zeros stripped** (`3`, `9.2`, `40.558063`), always with a
 * dot as decimal separator. Time is the FILETIME truncated to whole seconds. Importing a real
 * export and writing it again reproduces it byte for byte.
 *
 * Points with non-finite coordinates are skipped; non-finite dose/count rates are written as `0`.
 */
object RcTrackWriter {
    const val HEADER: String = "Timestamp\tTime\tLatitude\tLongitude\tAccuracy\tDoseRate\tCountRate\tComment"
    const val FLAGS: String = "EC"
    /** Placeholder serial accepted by the RadiaCode app when the device is unknown. */
    const val UNKNOWN_DEVICE: String = "Unknown Device"

    /** µR/h per µSv/h (1 R ≈ 0.01 Sv for gamma, as used by RadiaCode). */
    const val MICRO_R_PER_MICRO_SV: Double = 100.0

    /** The default track name the RadiaCode app uses: local time `yyyy-MM-dd HH-mm-ss`. */
    fun defaultTrackName(wallMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        ExportFormat.pattern(wallMs, "yyyy-MM-dd HH-mm-ss", zone)

    /** Writes [track] to [out]. Does not close [out]. */
    fun write(track: ExportTrack, out: Writer) {
        val name = track.name.singleLineCell().ifBlank { defaultTrackName(track.points.firstOrNull()?.wallMs ?: 0L) }
        val serial = track.deviceSerial?.singleLineCell()?.trim().orEmpty().ifEmpty { UNKNOWN_DEVICE }
        val comment = track.comment.singleLineCell().ifBlank { " " }
        out.write("Track: ")
        out.write(name)
        out.write("\t")
        out.write(serial)
        out.write("\t")
        out.write(comment)
        out.write("\t")
        out.write(FLAGS)
        out.write("\n")
        out.write(HEADER)
        out.write("\n")
        val sb = StringBuilder(96)
        for (p in track.points) {
            if (!p.lat.isFinite() || !p.lon.isFinite()) continue
            sb.setLength(0)
            sb.append(FileTime.fromEpochMs(p.wallMs)).append('\t')
            sb.append(ExportFormat.pattern(Math.floorDiv(p.wallMs, 1000L) * 1000L, "yyyy-MM-dd HH:mm:ss", ZoneOffset.UTC)).append('\t')
            sb.append(ExportFormat.decimal(p.lat, 7)).append('\t')
            sb.append(ExportFormat.decimal(p.lon, 7)).append('\t')
            sb.append(num(p.accuracyM ?: 0.0, 2)).append('\t')
            sb.append(num(p.doseRateMicroSvH * MICRO_R_PER_MICRO_SV, 2)).append('\t')
            sb.append(num(p.cps, 2)).append('\t')
            sb.append(p.comment?.singleLineCell()?.ifEmpty { null } ?: " ")
            sb.append('\n')
            out.write(sb.toString())
        }
        out.flush()
    }

    /** Writes [track] as UTF-8 (no BOM) to [out]. Does not close [out]. */
    fun write(track: ExportTrack, out: OutputStream) = writeUtf8(out) { write(track, it) }

    /** Convenience: the whole file as a string. */
    fun toString(track: ExportTrack): String = java.io.StringWriter().also { write(track, it) }.toString()

    private fun num(v: Double, decimals: Int) = if (v.isFinite()) ExportFormat.decimal(v, decimals) else "0"
}

/**
 * Imports RadiaCode track files in both variants:
 * - **Android TSV** (`Track: …` first line): columns are mapped **by header name**, so newer app
 *   builds that add `Altitude`/`Temperature` columns in any position still import. `Timestamp`
 *   (FILETIME) is preferred as the time source; `Time` (UTC) is the fallback. BOM, CRLF, blank
 *   lines and decimal commas are tolerated; rows that cannot be parsed are skipped and counted.
 * - **iOS JSON** (`{"start":…, "markers":[{lat,lon,date,acc,doseRate,countRate}], …}`): markers
 *   are sorted by `date` (unix seconds). Dose unit: `"sv": true` → µSv/h, `"sv": false` → µR/h;
 *   files **without** the `sv` key (older iOS builds) carry µSv/h — verified against a real
 *   export where `doseRate ≈ 0.2` with ~15 cps would be impossible as µR/h.
 *
 * Detection sniffs the content (first non-blank character `{`), never the file extension.
 */
object RcTrackReader {

    /** Result of an import: the track plus diagnostics. */
    data class Result(
        val track: ExportTrack,
        val format: Format,
        /** Data rows that could not be parsed and were skipped. */
        val skippedRows: Int,
        /** The flags field of an Android header (usually `EC`), if present. */
        val flags: String? = null,
        /** Header column names in file order (Android) or marker keys seen (iOS). */
        val columns: List<String> = emptyList(),
    )

    enum class Format { ANDROID_TSV, IOS_JSON }

    fun read(reader: Reader): Result {
        // TSV is streamed line by line: a large export must not be materialised as one String plus a
        // split-line list (two to three times the file size in heap). JSON still needs the whole text.
        val buffered = if (reader is BufferedReader) reader else reader.buffered()
        buffered.mark(1 shl 16)
        var first = -1
        while (first < 0) {
            val c = buffered.read()
            if (c < 0) break
            val ch = c.toChar()
            if (ch != '\uFEFF' && !ch.isWhitespace()) first = c
        }
        buffered.reset()
        return when {
            first == '{'.code -> read(buffered.readText())
            else -> readTsv(buffered.lineSequence().iterator())
        }
    }

    fun read(text: String): Result {
        val t = text.removePrefix("\uFEFF")
        val firstNonBlank = t.firstOrNull { !it.isWhitespace() }
        return when {
            firstNonBlank == '{' -> readJson(t)
            t.trimStart().startsWith("Track:") -> readTsv(t.lineSequence().iterator())
            else -> throw ExportFormatException("Not a RadiaCode track: expected 'Track:' header or JSON object")
        }
    }

    private fun readTsv(lines: Iterator<String>): Result {
        var pending: String? = null
        var emitted = 0
        fun next(): String? {
            while (pending == null) {
                if (!lines.hasNext()) return null
                var line = lines.next().removeSuffix("\r")
                // The streamed reader sees a leading UTF-8 BOM on the first line; the String API strips it up front.
                if (emitted == 0) line = line.removePrefix("\uFEFF")
                emitted++
                pending = line
            }
            val value = pending
            pending = null
            return value
        }
        var head: String? = null
        var columnsLine: String? = null
        while (columnsLine == null) {
            val l = next() ?: break
            if (l.isBlank()) continue
            if (head == null) head = l else columnsLine = l
        }
        val headLine = head ?: throw ExportFormatException("Track header row missing")
        val columns = columnsLine ?: throw ExportFormatException("Track header row missing")
        if (!headLine.trimStart().startsWith("Track:")) {
            throw ExportFormatException("Not a RadiaCode track: expected 'Track:' header or JSON object")
        }
        val hf = headLine.trimStart().removePrefix("Track:").split('\t')
        val name = hf.getOrNull(0)?.trim().orEmpty()
        val serial = hf.getOrNull(1)?.trim()?.ifEmpty { null }?.takeUnless { it == RcTrackWriter.UNKNOWN_DEVICE }
        val comment = hf.getOrNull(2)?.trim().orEmpty()
        val flags = hf.getOrNull(3)?.trim()
        val colNames = columns.split('\t').map { it.trim() }
        val col = colNames.withIndex().associate { (i, n) -> n.lowercase() to i }
        fun ix(vararg names: String) = names.firstNotNullOfOrNull { col[it.lowercase()] }
        val cTs = ix("Timestamp")
        val cTime = ix("Time")
        val cLat = ix("Latitude", "Lat") ?: throw ExportFormatException("No Latitude column")
        val cLon = ix("Longitude", "Lon", "Lng") ?: throw ExportFormatException("No Longitude column")
        val cAcc = ix("Accuracy")
        val cDose = ix("DoseRate") ?: throw ExportFormatException("No DoseRate column")
        val cCps = ix("CountRate")
        val cAlt = ix("Altitude", "Elevation")
        val cTemp = ix("Temperature", "Temp")
        val cComment = ix("Comment")
        if (cTs == null && cTime == null) throw ExportFormatException("No Timestamp/Time column")

        val points = ArrayList<ExportTrackPoint>()
        var skipped = 0
        while (true) {
            val l = next() ?: break
            if (l.isBlank()) continue
            val f = l.split('\t')
            fun cell(c: Int?) = c?.let { f.getOrNull(it) }?.trim()
            fun dbl(c: Int?) = cell(c)?.takeIf { it.isNotEmpty() }?.replace(',', '.')?.toDoubleOrNull()
            val wall = cell(cTs)?.toLongOrNull()?.let { FileTime.toEpochMs(it) }
                ?: cell(cTime)?.let { parseUtc(it) }
            val lat = dbl(cLat)
            val lon = dbl(cLon)
            val dose = dbl(cDose)
            if (wall == null || lat == null || lon == null || dose == null ||
                !Coordinates.isUsable(lat, lon)
            ) {
                skipped++
                continue
            }
            points += ExportTrackPoint(
                wallMs = wall,
                lat = lat,
                lon = lon,
                accuracyM = dbl(cAcc),
                altitudeM = dbl(cAlt),
                doseRateMicroSvH = dose / RcTrackWriter.MICRO_R_PER_MICRO_SV,
                cps = dbl(cCps) ?: 0.0,
                comment = cell(cComment)?.ifEmpty { null },
                temperatureC = dbl(cTemp),
            )
        }
        return Result(
            track = ExportTrack(
                name = name,
                deviceSerial = serial,
                deviceModel = RadiaCodeNames.modelName(null, serial),
                points = points,
                comment = comment,
            ),
            format = Format.ANDROID_TSV,
            skippedRows = skipped,
            flags = flags,
            columns = colNames,
        )
    }

    private fun parseUtc(s: String): Long? = try {
        java.time.LocalDateTime.parse(s.trim().replace(' ', 'T')).toInstant(ZoneOffset.UTC).toEpochMilli()
    } catch (_: java.time.format.DateTimeParseException) {
        null
    }

    private fun readJson(text: String): Result {
        val root = JsonReader.parse(text) as? Map<*, *> ?: throw ExportFormatException("JSON track: root is not an object")
        val markers = root["markers"] as? List<*> ?: throw ExportFormatException("JSON track: no 'markers' array")
        val sv = root["sv"] as? Boolean
        // sv == false → µR/h; sv == true or absent (older iOS builds) → µSv/h.
        val toMicroSv = if (sv == false) 1.0 / RcTrackWriter.MICRO_R_PER_MICRO_SV else 1.0
        val keys = LinkedHashSet<String>()
        var skipped = 0
        val pts = ArrayList<ExportTrackPoint>(markers.size)
        for (m in markers) {
            val o = m as? Map<*, *>
            if (o == null) { skipped++; continue }
            o.keys.forEach { keys += it.toString() }
            val lat = (o["lat"] as? Double)
            val lon = (o["lon"] as? Double) ?: (o["lng"] as? Double)
            val date = (o["date"] as? Double)
            val dose = (o["doseRate"] as? Double)
            if (lat == null || lon == null || date == null || dose == null ||
                !Coordinates.isUsable(lat, lon)
            ) {
                skipped++
                continue
            }
            pts += ExportTrackPoint(
                wallMs = Math.round(date * 1000.0),
                lat = lat,
                lon = lon,
                accuracyM = o["acc"] as? Double,
                altitudeM = (o["alt"] as? Double) ?: (o["altitude"] as? Double),
                doseRateMicroSvH = dose * toMicroSv,
                cps = (o["countRate"] as? Double) ?: 0.0,
                comment = (o["comment"] as? String)?.ifEmpty { null },
            )
        }
        pts.sortBy { it.wallMs } // stable: equal timestamps keep file order
        val devices = (root["devices"] as? List<*>)?.mapNotNull { it as? String }.orEmpty()
        val dev = devices.firstOrNull()
        val serial = dev?.takeIf { RadiaCodeNames.isSerial(it) }
        val start = (root["start"] as? Double)?.let { Math.round(it * 1000.0) } ?: pts.firstOrNull()?.wallMs
        val title = (root["title"] as? String)?.takeIf { it.isNotBlank() }
            ?: start?.let { RcTrackWriter.defaultTrackName(it, ZoneOffset.UTC) }.orEmpty()
        return Result(
            track = ExportTrack(
                name = title,
                deviceSerial = serial,
                deviceModel = RadiaCodeNames.modelName(dev?.takeUnless { serial != null }, serial),
                points = pts,
                comment = (root["comment"] as? String).orEmpty(),
            ),
            format = Format.IOS_JSON,
            skippedRows = skipped,
            columns = keys.toList(),
        )
    }
}
