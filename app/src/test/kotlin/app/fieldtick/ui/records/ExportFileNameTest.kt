package app.fieldtick.ui.records

import com.google.common.truth.Truth.assertThat
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Test

/** Export file names carry the date once: a title that already holds it (the app's default names) gets no second one. */
class ExportFileNameTest {
    private val zone = ZoneId.of("Europe/Prague")
    private val at = ZonedDateTime.of(2026, 12, 23, 14, 5, 0, 0, zone).toInstant().toEpochMilli()

    private fun name(title: String, blur: Int = 0) = RecordsExports.fileName(title, at, "gpx", blur, zone)

    @Test fun aPlainTitleGetsDateAndTime() {
        assertThat(name("Jachymov dump")).isEqualTo("Jachymov dump-20261223-1405.gpx")
        assertThat(name("Jachymov dump", blur = 100)).isEqualTo("Jachymov dump-20261223-1405-shared.gpx")
    }

    @Test fun aDefaultSessionTitleWithTheDayGetsOnlyTheTime() {
        assertThat(name("Walk Wed 23 Dec")).isEqualTo("Walk Wed 23 Dec-1405.gpx")
        assertThat(name("Walk st 23. 12.")).isEqualTo("Walk st 23. 12-1405.gpx")
        assertThat(name("Procházka 23. prosince")).doesNotContain("20261223")
    }

    @Test fun aDefaultSpectrumNameWithDateAndTimeGetsNothingMore() {
        assertThat(name("Spectrum_2026-12-23 14-05-00")).isEqualTo("Spectrum_2026-12-23 14-05-00.gpx")
    }

    @Test fun anIsoDateOnlyTitleGetsTheTime() {
        assertThat(name("Halda 2026-12-23")).isEqualTo("Halda 2026-12-23-1405.gpx")
    }

    @Test fun theDateAppearsOnceInEveryCase() {
        listOf("Walk Wed 23 Dec", "Spectrum_2026-12-23 14-05-00", "Halda 2026-12-23", "Dump", "").forEach {
            val n = name(it)
            assertThat(Regex("(2026-?12-?23|23 Dec|23\\. 12\\.)").findAll(n).count()).isAtMost(1)
        }
    }

    @Test fun aTripFileWithTheDefaultTitleIsLocaleNeutral() {
        assertThat(RecordsExports.tripFileName("Trip Sun 27 Dec", false, at, "fieldtick", 0, zone)).isEqualTo("FieldTick-trip-2026-12-23-1405.fieldtick")
        assertThat(RecordsExports.tripFileName("Trip Sun 27 Dec", false, at, "fieldtick", 500, zone)).isEqualTo("FieldTick-trip-2026-12-23-1405-shared.fieldtick")
        assertThat(RecordsExports.tripFileName("Jachymov", true, at, "fieldtick", 0, zone)).isEqualTo("Jachymov-20261223-1405.fieldtick")
    }
}
