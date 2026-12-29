package app.fieldtick.model

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The timestamps in file names FieldTick writes (exports, backups, bug reports). One place, `java.time`
 * (thread-safe, unlike `SimpleDateFormat`). Each [Kind] keeps the exact pattern its files have always had:
 * existing backups and exports are matched by these shapes (see `BackupNaming`), so the patterns must not drift.
 */
object FileStamp {
    enum class Kind(val pattern: String) {
        /** `20261223_140512`: exports, diagnostics, voice notes, detector reports. */
        COMPACT("yyyyMMdd_HHmmss"),

        /** `20261223-140512`: the internal backup archives (UTC). */
        COMPACT_DASH("yyyyMMdd-HHmmss"),

        /** `2026-12-23_1405`: user-visible backups, minute resolution (sorts chronologically). */
        BACKUP_MINUTE("yyyy-MM-dd_HHmm"),

        /** `2026-12-23_140512`: automatic folder backups, second resolution. */
        BACKUP_SECOND("yyyy-MM-dd_HHmmss"),
        ;

        internal val formatter: DateTimeFormatter = DateTimeFormatter.ofPattern(pattern, Locale.ROOT)
    }

    fun of(ms: Long, kind: Kind = Kind.COMPACT, zone: ZoneId = ZoneOffset.UTC): String =
        kind.formatter.withZone(zone).format(Instant.ofEpochMilli(ms))
}
