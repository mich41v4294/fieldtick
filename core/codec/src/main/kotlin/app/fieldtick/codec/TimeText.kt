package app.fieldtick.codec

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The one ISO-8601 UTC timestamp text of the app, for machine-readable output (file exports, the integration wire
 * format, the diagnostics log). Locale-independent, always ASCII digits; display dates go through the localized
 * formatters instead.
 */
object TimeText {
    private val UTC: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT).withZone(ZoneOffset.UTC)
    private val UTC_SECONDS: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).withZone(ZoneOffset.UTC)

    /** `2026-12-23T09:15:02.123Z` — ISO-8601 UTC with fixed millisecond precision. */
    fun isoUtcMillis(wallMs: Long): String = UTC.format(Instant.ofEpochMilli(wallMs))

    /** `2026-12-23T09:15:02Z` — ISO-8601 UTC truncated to whole seconds. */
    fun isoUtcSeconds(wallMs: Long): String = UTC_SECONDS.format(Instant.ofEpochMilli(wallMs))

    /**
     * [java.time.format.DateTimeFormatter.ISO_INSTANT] in UTC: the shortest instant form, so whole seconds carry no
     * fraction (`2026-12-23T09:15:02Z`) and milliseconds do (`2026-12-23T09:15:02.123Z`). The published integration
     * contract (docs/integrations/SCHEMA.md) uses this variable form; the fixed-precision helpers above do not match it.
     */
    fun isoInstant(wallMs: Long): String =
        DateTimeFormatter.ISO_INSTANT.withZone(ZoneOffset.UTC).format(Instant.ofEpochMilli(wallMs))
}