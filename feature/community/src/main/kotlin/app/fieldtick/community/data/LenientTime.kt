package app.fieldtick.community.data

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Timestamp parsing for the community sources, whose APIs mix ISO-8601 with local and zone-less forms. All return epoch ms or null. */
object LenientTime {
    /** ISO-8601 with an offset ("2026-05-01T12:00:00+02:00") or `Z`. */
    fun iso(s: String): Long? = attempt { OffsetDateTime.parse(s).toInstant().toEpochMilli() } ?: attempt { Instant.parse(s).toEpochMilli() }

    /** [s] with an explicit offset in a non-ISO [format] (for example "2026/05/01 12:00:00 +0200"). */
    fun withOffset(s: String, format: DateTimeFormatter): Long? = attempt { OffsetDateTime.parse(s, format).toInstant().toEpochMilli() }

    /** The first of [formats] that reads [s] as a local date-time, taken to be in [zone]. */
    fun local(s: String, zone: ZoneId, formats: List<DateTimeFormatter>): Long? {
        for (f in formats) attempt { LocalDateTime.parse(s, f).atZone(zone).toInstant().toEpochMilli() }?.let { return it }
        return null
    }

    // A malformed text, or a year too large for epoch milliseconds, is "not this format", never a crash.
    private inline fun attempt(block: () -> Long): Long? =
        try {
            block()
        } catch (_: DateTimeException) {
            null
        } catch (_: ArithmeticException) {
            null
        }
}
