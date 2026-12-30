package app.fieldtick.export

import java.io.BufferedReader
import java.io.Reader
import java.time.OffsetDateTime
import java.util.Locale

/**
 * Reader for Safecast bGeigie log files (`.LOG`, `.log`, `.txt` from the SD card of a bGeigie Mini /
 * Nano / Nano X, or the logs uploaded to api.safecast.org).
 *
 * Sources (public):
 * - Safecast bGeigie Nano firmware README (field list and example):
 *   https://github.com/Safecast/bGeigieNanoKit/blob/master/README.md
 * - Safecast API import sanity checks (header names, field indices, `A`/`V` flags):
 *   https://github.com/Safecast/safecastapi/blob/master/app/models/bgeigie_import.rb
 * - bGeigie Nano specifications (334 CPM per µSv/h, Cs-137, LND 7317 pancake tube):
 *   https://github.com/Safecast/bGeigieNanoKit/wiki/Specifications
 * - Safecast tile map methodology (`CPM/350.0` for the other bGeigie devices):
 *   https://map.safecast.org/methodology.html
 * - The checksum is the NMEA 0183 one: XOR of every character between `$` and `*`, as two
 *   upper-case hex digits.
 *
 * Record layout (comma separated, after the `$`):
 * ```
 * $BNRDD,300,2012-12-16T17:58:31Z,30,1,116,A,4618.9612,N,00658.4831,E,443.7,A,5,1.28*6D
 *   0     1          2            3  4  5   6     7     8      9     10  11  12 13  14
 * ```
 * 0 header (`BMRDD` Mini, `BGRDD`, `BNRDD` Nano, `BNXRDD` Nano X), 1 device id, 2 ISO-8601 time,
 * 3 counts in the last minute (CPM), 4 counts in the last 5 s, 5 total counts, 6 counter validity
 * (`A` valid / `V` void), 7 latitude `DDMM.MMMM`, 8 `N`/`S`, 9 longitude `DDDMM.MMMM`, 10 `E`/`W`,
 * 11 altitude (m), 12 GPS validity (`A`/`V`), 13 satellites, 14 HDOP. Lines starting with `#` are
 * comments / firmware banners (`# NEW LOG`, `# format=1.2.6nano`, ...).
 *
 * Only the fields above are read; unknown trailing fields (BNXRDD) are ignored. Rows whose checksum
 * does not match, or which are malformed, are skipped and counted. Rows with a void **counter** flag
 * are skipped (the CPM is not meaningful); rows with a void **GPS** flag are kept as readings without
 * a position.
 */
object BgeigieLogReader {
    /** Known device families: header name → (display model, CPM per µSv/h). */
    enum class Device(val header: String, val model: String, val cpmPerMicroSvH: Double) {
        MINI("BMRDD", "bGeigie Mini", 350.0),
        GENERIC("BGRDD", "bGeigie", 350.0),
        NANO("BNRDD", "bGeigie Nano", 334.0),
        NANO_X("BNXRDD", "bGeigie Nano X", 334.0),
        ;

        companion object {
            fun byHeader(header: String): Device? = entries.firstOrNull { it.header == header }
        }
    }

    /** One accepted reading. [lat]/[lon] are `null` when the GPS fix flag was void or the position invalid. */
    data class Point(
        val wallMs: Long,
        val lat: Double?,
        val lon: Double?,
        val altitudeM: Double?,
        val cpm: Double,
        val cps: Double,
        val doseRateMicroSvH: Double,
        val satellites: Int?,
        val hdop: Double?,
    )

    data class Result(
        val points: List<Point>,
        val device: Device,
        /** Device id from the log lines (first accepted row), e.g. `300`. */
        val deviceId: String,
        /** `# format=...` banner value if present. */
        val formatVersion: String?,
        val dataRows: Int,
        val badChecksumRows: Int,
        val malformedRows: Int,
        /** Rows skipped because the counter validity flag was `V`. */
        val voidCounterRows: Int,
        /** Accepted rows without a usable position (GPS flag `V` or out-of-range coordinates). */
        val noFixRows: Int,
    ) {
        val skippedRows: Int get() = badChecksumRows + malformedRows + voidCounterRows
    }

    private val HEADERS: Set<String> = Device.entries.map { it.header }.toSet()

    /** True if [line] (already trimmed) looks like a bGeigie data record of a supported family. */
    fun isRecordLine(line: String): Boolean {
        if (!line.startsWith("$")) return false
        val comma = line.indexOf(',')
        return comma > 1 && line.substring(1, comma) in HEADERS
    }

    /** NMEA checksum of [body] (text between `$` and `*`). */
    fun checksum(body: String): Int {
        var x = 0
        for (c in body) x = x xor (c.code and 0xFF)
        return x
    }

    /** Appends `*HH` to [body] (without `$`), producing a complete record line. For tests and tools. */
    fun withChecksum(body: String): String = "$" + body + "*" + "%02X".format(Locale.ROOT, checksum(body))

    /** @throws IllegalArgumentException if the file has no bGeigie record at all. */
    fun read(reader: Reader): Result {
        var device: Device? = null
        var deviceId = ""
        var format: String? = null
        var rows = 0
        var badSum = 0
        var malformed = 0
        var voidCounter = 0
        var noFix = 0
        val points = ArrayList<Point>()
        val br = if (reader is BufferedReader) reader else BufferedReader(reader)
        while (true) {
            val raw = br.readLine() ?: break
            val line = raw.trim().removePrefix("\uFEFF")
            if (line.isEmpty()) continue
            if (line.startsWith("#")) {
                val m = FORMAT_COMMENT.find(line)
                if (m != null && format == null) format = m.groupValues[1].trim()
                continue
            }
            if (!isRecordLine(line)) {
                // Not a bGeigie row (garbage, truncated write). Count it only once records began or
                // it is clearly a record-like fragment.
                if (device != null || line.startsWith("$")) malformed++
                continue
            }
            rows++
            val star = line.lastIndexOf('*')
            if (star < 0 || line.length - star - 1 != 2) {
                malformed++
                continue
            }
            val body = line.substring(1, star)
            val expected = line.substring(star + 1).toIntOrNull(16)
            if (expected == null) {
                malformed++
                continue
            }
            if (expected != checksum(body)) {
                badSum++
                continue
            }
            val f = body.split(',')
            if (f.size < 13) {
                malformed++
                continue
            }
            val dev = Device.byHeader(f[0]) ?: continue
            val ms = parseTime(f[2])
            val cpm = f[3].toDoubleOrNull()
            if (ms == null || cpm == null || !cpm.isFinite() || cpm < 0.0) {
                malformed++
                continue
            }
            if (f[6] != "A" && f[6] != "V") {
                malformed++
                continue
            }
            if (device == null) {
                device = dev
                deviceId = f[1]
            }
            if (f[6] == "V") {
                voidCounter++
                continue
            }
            val gpsOk = f[12] == "A"
            val lat = if (gpsOk) parseNmea(f[7], f[8], 'N', 'S', 90.0) else null
            val lon = if (gpsOk) parseNmea(f[9], f[10], 'E', 'W', 180.0) else null
            val located = lat != null && lon != null && !(lat == 0.0 && lon == 0.0)
            if (!located) noFix++
            points += Point(
                wallMs = ms,
                lat = lat.takeIf { located },
                lon = lon.takeIf { located },
                altitudeM = f[11].toDoubleOrNull()?.takeIf { it.isFinite() && located },
                cpm = cpm,
                cps = cpm / 60.0,
                doseRateMicroSvH = cpm / dev.cpmPerMicroSvH,
                satellites = f.getOrNull(13)?.toIntOrNull(),
                hdop = f.getOrNull(14)?.toDoubleOrNull()?.takeIf { it.isFinite() },
            )
        }
        require(rows > 0) { "No bGeigie records found" }
        return Result(
            points = points,
            device = device ?: Device.NANO,
            deviceId = deviceId,
            formatVersion = format,
            dataRows = rows,
            badChecksumRows = badSum,
            malformedRows = malformed,
            voidCounterRows = voidCounter,
            noFixRows = noFix,
        )
    }

    private val FORMAT_COMMENT = Regex("""^#\s*format\s*=\s*(\S+)""", RegexOption.IGNORE_CASE)

    private fun parseTime(s: String): Long? = try {
        OffsetDateTime.parse(s.trim()).toInstant().toEpochMilli()
    } catch (_: Exception) {
        null
    }

    /** `DDMM.MMMM` (or `DDDMM.MMMM`) plus hemisphere letter → signed decimal degrees, or null. */
    private fun parseNmea(value: String, hemi: String, pos: Char, neg: Char, limit: Double): Double? {
        val v = value.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: return null
        val h = hemi.singleOrNull() ?: return null
        if (h != pos && h != neg) return null
        val deg = Math.floor(v / 100.0)
        val min = v - deg * 100.0
        if (min >= 60.0) return null
        val d = deg + min / 60.0
        if (d > limit) return null
        return if (h == neg) -d else d
    }
}

/**
 * Writer for Safecast-ready bGeigie Nano logs (`.LOG`), the counterpart of [BgeigieLogReader] (same record layout, same
 * NMEA checksum via [BgeigieLogReader.withChecksum]). The user uploads the file at safecast.org themselves; the app makes no
 * network request.
 *
 * What is written (sources: see [BgeigieLogReader]):
 * - one `$BNRDD` row per 5 s of the walk (the bGeigie's own cadence), only from samples with a usable position (finite, in
 *   range, not 0/0); samples without a fix are skipped, a row is never written with a made-up position;
 * - **CPM is derived**, not counted: mean dose rate of the preceding 60 s of fixed samples times [CPM_PER_MICRO_SV_H]
 *   (334, the bGeigie Nano / LND 7317 factor, as the reader uses for the opposite direction). The 5 s count is that rate
 *   per 5 s and the total a running sum. Other detectors' CPM is therefore an estimate comparable to a Nano only for
 *   Cs-137-like spectra; the `#` header says so, and the counter flag `A` is written for every row with a nonzero CPM;
 * - header comments `# NEW LOG`, `# format=1.2.9nano`, `# deadtime=off` (the importer takes the version from `format`) plus
 *   `# generator=` and `# note=` lines (comments are ignored by the importer);
 * - device id: a made-up 6-digit number from the detector serial's hash (900000..999999), never the serial itself;
 * - satellites are unknown (`0`); HDOP is the fix accuracy / 5 m (0.00 if unknown); altitude 0.0 if unknown.
 */
object BgeigieLogWriter {
    /** CPM per µSv/h used to turn a measured dose rate into counts (bGeigie Nano, LND 7317). */
    const val CPM_PER_MICRO_SV_H = 334.0

    /** The bGeigie's logging cadence, seconds. */
    const val INTERVAL_S = 5

    data class Result(val rows: Int, val skippedNoFix: Int, val deviceId: String)

    /** Made-up numeric device id for [serial]: stable for the same detector, not reversible to the serial. */
    fun deviceIdFor(serial: String?): String {
        val s = serial?.trim().orEmpty()
        if (s.isEmpty()) return "900000"
        var h = 17L
        for (c in s) h = (h * 31 + c.code) and 0x7fffffffL
        return (900000 + h % 100000).toString()
    }

    /** `.LOG` file name like the device's: device id + month + day (UTC) of the first row, e.g. `9123450716.LOG`. */
    fun fileName(deviceId: String, firstWallMs: Long): String =
        deviceId + ExportFormat.pattern(firstWallMs, "MMdd", java.time.ZoneOffset.UTC) + ".LOG"

    fun write(track: ExportTrack, out: java.io.OutputStream, creator: String = "FieldTick"): Result {
        val deviceId = deviceIdFor(track.deviceSerial)
        val all = track.points.sortedBy { it.wallMs }
        val fixed = all.filter { usable(it) }
        var rows = 0
        writeUtf8(out) { w ->
            w.write("# NEW LOG\n# format=1.2.9nano\n# deadtime=off\n")
            w.write("# generator=$creator (not a bGeigie: CPM = measured dose rate x ${CPM_PER_MICRO_SV_H.toInt()} CPM per uSv/h)\n")
            track.deviceModel?.takeIf { it.isNotBlank() }?.let { w.write("# detector=${it.replace(Regex("[\\r\\n]"), " ")}\n") }
            var total = 0L
            var lastBucket = Long.MIN_VALUE
            var windowStart = 0
            for (i in fixed.indices) {
                val p = fixed[i]
                val bucket = Math.floorDiv(p.wallMs, INTERVAL_S * 1000L)
                // Emit on the last sample of each 5 s bucket.
                val nextBucket = if (i + 1 < fixed.size) Math.floorDiv(fixed[i + 1].wallMs, INTERVAL_S * 1000L) else Long.MIN_VALUE
                if (bucket == nextBucket) continue
                if (bucket == lastBucket) continue
                lastBucket = bucket
                while (fixed[windowStart].wallMs <= p.wallMs - 60_000L) windowStart++
                var sum = 0.0
                for (j in windowStart..i) sum += fixed[j].doseRateMicroSvH.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
                val cpm = Math.round(sum / (i - windowStart + 1) * CPM_PER_MICRO_SV_H)
                val c5 = Math.round(p.doseRateMicroSvH.takeIf { it.isFinite() && it >= 0.0 }?.let { it * CPM_PER_MICRO_SV_H / 60.0 * INTERVAL_S } ?: 0.0)
                total += c5
                val alt = ExportFormat.knownAltitude(p.altitudeM)
                val hdop = p.accuracyM?.takeIf { it.isFinite() && it >= 0.0 }?.let { (it / 5.0).coerceAtMost(99.0) } ?: 0.0
                val body = listOf(
                    "BNRDD", deviceId, ExportFormat.isoUtcSeconds(p.wallMs), cpm.toString(), c5.toString(), total.toString(),
                    if (cpm > 0) "A" else "V",
                    nmea(p.lat, 2), if (p.lat >= 0) "N" else "S",
                    nmea(p.lon, 3), if (p.lon >= 0) "E" else "W",
                    String.format(Locale.ROOT, "%.1f", alt ?: 0.0), "A", "0", String.format(Locale.ROOT, "%.2f", hdop),
                ).joinToString(",")
                w.write(BgeigieLogReader.withChecksum(body))
                w.write("\n")
                rows++
            }
        }
        return Result(rows, all.size - fixed.size, deviceId)
    }

    private fun usable(p: ExportTrackPoint) =
        p.lat.isFinite() && p.lon.isFinite() && p.lat in -90.0..90.0 && p.lon in -180.0..180.0 && !(p.lat == 0.0 && p.lon == 0.0)

    /** Signed degrees → `DDMM.MMMM` / `DDDMM.MMMM` magnitude ([degDigits] 2 or 3), carrying a minute value that rounds to 60. */
    internal fun nmea(value: Double, degDigits: Int): String {
        val a = Math.abs(value)
        var deg = Math.floor(a).toInt()
        var min = Math.round((a - deg) * 60.0 * 10_000.0) / 10_000.0
        if (min >= 60.0) { min = 0.0; deg += 1 }
        return String.format(Locale.ROOT, "%0${degDigits}d%07.4f", deg, min)
    }
}
