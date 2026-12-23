package app.fieldtick.export

import java.io.OutputStream
import java.io.Writer

/**
 * Session samples as CSV (RFC 4180: header row, CRLF record separators, fields quoted when they
 * contain the delimiter, a quote, CR or LF; quotes doubled). Times are ISO-8601 UTC with
 * milliseconds; numbers always use a dot (Locale.ROOT).
 *
 * Columns: `time_utc, unix_ms, latitude, longitude, accuracy_m, altitude_m, dose_rate_usv_h,
 * dose_rate_err_pct, cps, cps_err_pct, ratio_bg, comment`. Missing values are empty fields.
 */
object CsvWriter {
    val COLUMNS: List<String> = listOf(
        "time_utc", "unix_ms", "latitude", "longitude", "accuracy_m", "altitude_m",
        "dose_rate_usv_h", "dose_rate_err_pct", "cps", "cps_err_pct", "ratio_bg", "comment",
    )

    /**
     * @param delimiter field separator; `,` by default. Use `;` for spreadsheet apps in locales
     *   whose decimal separator is a comma (numbers still use a dot).
     * @param guardFormulas prefix free-text cells starting with `=`, `+`, `-`, `@` with `'` so
     *   spreadsheet apps don't execute them (CSV injection).
     */
    fun write(
        samples: Iterable<ExportSample>,
        out: Writer,
        delimiter: Char = ',',
        guardFormulas: Boolean = true,
    ) {
        require(delimiter != '"' && delimiter != '\r' && delimiter != '\n') { "Invalid delimiter" }
        val d = delimiter.toString()
        out.write(COLUMNS.joinToString(d))
        out.write("\r\n")
        val sb = StringBuilder(128)
        for (s in samples) {
            sb.setLength(0)
            val cells = arrayOf(
                ExportFormat.isoUtcMillis(s.wallMs),
                s.wallMs.toString(),
                num(s.lat, 7),
                num(s.lon, 7),
                num(s.accuracyM, 1),
                num(s.altitudeM, 1),
                num(s.doseRateMicroSvH, 4),
                num(s.doseRateErrPct, 1),
                num(s.cps, 2),
                num(s.cpsErrPct, 1),
                num(s.ratio, 2),
                text(s.comment, guardFormulas),
            )
            cells.forEachIndexed { i, c ->
                if (i > 0) sb.append(delimiter)
                sb.append(quote(c, delimiter))
            }
            sb.append("\r\n")
            out.write(sb.toString())
        }
        out.flush()
    }

    /** Writes as UTF-8 (no BOM). Does not close [out]. */
    fun write(samples: Iterable<ExportSample>, out: OutputStream, delimiter: Char = ',', guardFormulas: Boolean = true) =
        writeUtf8(out) { write(samples, it, delimiter, guardFormulas) }

    fun toString(samples: Iterable<ExportSample>, delimiter: Char = ','): String =
        java.io.StringWriter().also { write(samples, it, delimiter) }.toString()

    /** RFC 4180 quoting of one field. */
    fun quote(field: String, delimiter: Char = ','): String =
        if (field.any { it == delimiter || it == '"' || it == '\r' || it == '\n' }) {
            "\"" + field.replace("\"", "\"\"") + "\""
        } else {
            field
        }

    private fun num(v: Double?, decimals: Int) = if (v == null || !v.isFinite()) "" else ExportFormat.decimal(v, decimals)

    private fun text(v: String?, guard: Boolean): String {
        if (v.isNullOrEmpty()) return ""
        return if (guard && v[0] in "=+-@\t\r") "'$v" else v
    }
}
