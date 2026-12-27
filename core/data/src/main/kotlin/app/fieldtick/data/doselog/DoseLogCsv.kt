package app.fieldtick.data.doselog

import app.fieldtick.model.DoseLogConfig
import java.time.Instant
import java.util.Locale

/**
 * The dose log as a CSV summary (RFC 4180, CRLF): one table with a `scope` column (`info`, `total`, `year`, `month`,
 * `day`, `session`). Numbers use a dot. Doses are in µSv. Session names are guarded against spreadsheet formulas.
 */
object DoseLogCsv {
    val COLUMNS = listOf("scope", "key", "value", "unit", "start_utc", "end_utc", "source", "counter_resets", "name")

    fun write(report: DoseReport, config: DoseLogConfig, generatedAtMs: Long, out: Appendable) {
        out.append(COLUMNS.joinToString(",")).append("\r\n")
        fun row(scope: String, key: String, value: String = "", unit: String = "", start: String = "", end: String = "", source: String = "", resets: String = "", name: String = "") {
            out.append(listOf(scope, key, value, unit, start, end, source, resets, name).joinToString(",") { quote(it) }).append("\r\n")
        }
        row("info", "generated_utc", Instant.ofEpochMilli(generatedAtMs).toString())
        row("info", "note", "Not a certified dosimeter. Doses are from the detector's dose counter or integrated from its dose-rate readings.")
        row("info", "time_zone", report.zone.id)
        row("info", "start_date", config.startDate)
        row("info", "includes_imported_sessions", config.includeImported.toString())
        row("info", "reference_background", num(config.backgroundMicroSvH), "uSv/h")
        row("info", "sessions_counted", report.sessionsCounted.toString())
        row("total", "today", num(report.today), "uSv")
        row("total", "this_month", num(report.thisMonth), "uSv")
        row("total", "this_year", num(report.thisYear), "uSv")
        row("total", "since_start", num(report.sinceStart), "uSv")
        for ((y, v) in report.byYear) row("year", y.toString(), num(v), "uSv")
        for ((m, v) in report.byMonth) row("month", m.toString(), num(v), "uSv")
        for ((d, v) in report.byDay) row("day", d.toString(), num(v), "uSv")
        for (s in report.sessions.sortedBy { it.session.startWallMs }) {
            val x = s.session
            row(
                "session", x.uuid, num(s.microSv), "uSv", Instant.ofEpochMilli(x.startWallMs).toString(), Instant.ofEpochMilli(x.endWallMs).toString(),
                if (x.source == DoseSource.DEVICE) "detector_counter" else "integrated_readings", x.counterResets.toString(), guard(x.name),
            )
        }
    }

    fun toString(report: DoseReport, config: DoseLogConfig, generatedAtMs: Long): String =
        StringBuilder().also { write(report, config, generatedAtMs, it) }.toString()

    private fun num(v: Double) = String.format(Locale.ROOT, "%.4f", v)

    private fun guard(s: String) = if (s.isNotEmpty() && s[0] in "=+-@\t\r") "'$s" else s

    private fun quote(s: String) =
        if (s.any { it == ',' || it == '"' || it == '\r' || it == '\n' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
}
