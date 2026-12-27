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
