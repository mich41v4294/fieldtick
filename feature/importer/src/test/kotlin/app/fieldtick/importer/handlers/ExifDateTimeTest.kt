package app.fieldtick.importer.handlers

import com.google.common.truth.Truth.assertThat
import java.text.SimpleDateFormat
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone
import org.junit.Test

class ExifDateTimeTest {
    /** The old SimpleDateFormat reading, kept here as the reference the java.time parser must match. */
    private fun legacy(raw: String, zone: ZoneId): Long? = runCatching {
        SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone(zone) }.parse(raw.trim())?.time
    }.getOrNull()

    @Test fun matchesTheLegacyParserForValidValuesInSeveralZones() {
        val zones = listOf("UTC", "Europe/Prague", "America/New_York", "Asia/Kolkata", "Pacific/Auckland").map(ZoneId::of)
        val values = listOf("2024:05:17 14:03:22", "  2024:05:17 14:03:22 ", "1999:12:31 23:59:59", "2024:02:29 00:00:00", "2024:05:17 14:03:22 +02:00")
        for (zone in zones) for (v in values) assertThat(parseExifDateTime(v, zone)).isEqualTo(legacy(v, zone))
    }

    @Test fun knownValue() {
        assertThat(parseExifDateTime("2024:05:17 14:03:22", ZoneId.of("UTC"))).isEqualTo(1_715_954_602_000L)
    }

    @Test fun garbageIsNull() {
        for (v in listOf("", "not a date", "0000:00:00 00:00:00", "2024-05-17 14:03:22", "2024:13:40 25:61:61")) {
            assertThat(parseExifDateTime(v, ZoneId.of("UTC"))).isNull()
        }
    }
}
