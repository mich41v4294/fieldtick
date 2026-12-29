package app.fieldtick.model

import com.google.common.truth.Truth.assertThat
import java.time.ZoneId
import java.time.ZoneOffset
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import org.junit.Test

class FileStampTest {
    // 2026-12-23T14:05:12Z
    private val ms = 1_798_034_712_000L

    @Test fun allKindsInUtc() {
        assertThat(FileStamp.of(ms)).isEqualTo("20261223_140512")
        assertThat(FileStamp.of(ms, FileStamp.Kind.COMPACT_DASH)).isEqualTo("20261223-140512")
        assertThat(FileStamp.of(ms, FileStamp.Kind.BACKUP_MINUTE)).isEqualTo("2026-12-23_1405")
        assertThat(FileStamp.of(ms, FileStamp.Kind.BACKUP_SECOND)).isEqualTo("2026-12-23_140512")
    }

    @Test fun zoneIsRespectedIncludingDst() {
        val prague = ZoneId.of("Europe/Prague")
        assertThat(FileStamp.of(ms, zone = prague)).isEqualTo("20261223_150512") // CET +1
        val summer = 1_782_223_512_000L // 2026-06-23T14:05:12Z, CEST +2
        assertThat(FileStamp.of(summer, zone = prague)).isEqualTo("20260623_160512")
    }

    @Test fun epochAndPadding() {
        assertThat(FileStamp.of(0L, zone = ZoneOffset.UTC)).isEqualTo("19700101_000000")
    }

    @Test fun identicalToTheLegacySimpleDateFormat() {
        for (kind in FileStamp.Kind.values()) for (zoneId in listOf("UTC", "Europe/Prague", "America/New_York")) {
            for (t in listOf(0L, ms, 1_782_223_512_000L, 1_805_000_000_123L)) {
                val legacy = SimpleDateFormat(kind.pattern, Locale.ROOT).apply { timeZone = TimeZone.getTimeZone(zoneId) }.format(Date(t))
                assertThat(FileStamp.of(t, kind, ZoneId.of(zoneId))).isEqualTo(legacy)
            }
        }
    }
}
