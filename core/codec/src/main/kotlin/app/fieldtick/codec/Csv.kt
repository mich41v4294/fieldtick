package app.fieldtick.codec

/**
 * CSV field encoding, the one place that decides the quoting rule and the formula-injection guard.
 *
 * A field is quoted (RFC 4180) when it contains the delimiter, a double quote, CR or LF. With the guard on, a field whose first
 * character is one of [GUARD_CHARS] is prefixed with an apostrophe so a spreadsheet shows it as text instead of running it as a
 * formula (`=HYPERLINK(...)`). The guard is applied before the quoting decision.
 */
object Csv {
    /** First characters a spreadsheet treats as the start of a formula (or, for tab and CR, as a way to smuggle one in). */
    const val GUARD_CHARS: String = "=+-@\t\r"

    /** [raw] with the formula guard applied, without any quoting. */
    fun guard(raw: String): String = if (raw.isNotEmpty() && raw[0] in GUARD_CHARS) "'$raw" else raw

    /** RFC 4180 quoting of [raw] as it is, no guard. */
    fun quote(raw: String, delimiter: Char = ','): String =
        if (raw.any { it == delimiter || it == '"' || it == '\r' || it == '\n' }) {
            "\"" + raw.replace("\"", "\"\"") + "\""
        } else {
            raw
        }

    /** One CSV field: guard (when [guard] is true) then quote. */
    fun field(raw: String, delimiter: Char = ',', guard: Boolean = true): String =
        quote(if (guard) guard(raw) else raw, delimiter)
}
