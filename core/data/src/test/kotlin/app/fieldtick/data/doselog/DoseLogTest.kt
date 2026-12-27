package app.fieldtick.data.doselog

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime

class DoseLogTest {
    private val prague = ZoneId.of("Europe/Prague")
    private fun at(y: Int, m: Int, d: Int, h: Int = 12, min: Int = 0) =
        ZonedDateTime.of(y, m, d, h, min, 0, 0, prague).toInstant().toEpochMilli()

    private var nextId = 1L
    private fun session(
        start: Long, hours: Double = 1.0, dose: Double, source: DoseSource = DoseSource.INTEGRATED, imported: Boolean = false,
        resets: Int = 0, name: String = "",
    ) = DoseSessionInput(
        id = nextId++, uuid = "u$nextId", name = name, startWallMs = start, endWallMs = start + (hours * 3_600_000).toLong(), microSv = dose,
        source = source, counterResets = resets, imported = imported,
    )

    private val today = LocalDate.of(2026, 12, 26)

    @Test fun totalsPerDayMonthYearAndSinceStart() {
        val list = listOf(
            session(at(2025, 12, 31), dose = 10.0),
            session(at(2026, 1, 1), dose = 1.0),
            session(at(2026, 12, 1), dose = 2.0),
            session(at(2026, 12, 26, 8), dose = 3.0),
            session(at(2026, 12, 26, 18), dose = 4.0),
        )
        val r = DoseLog.report(list, prague, today)
        assertThat(r.today).isWithin(1e-9).of(7.0)
        assertThat(r.thisMonth).isWithin(1e-9).of(9.0)
        assertThat(r.thisYear).isWithin(1e-9).of(10.0)
        assertThat(r.sinceStart).isWithin(1e-9).of(20.0)
        assertThat(r.byYear[2025]).isWithin(1e-9).of(10.0)
        assertThat(r.byMonth[YearMonth.of(2026, 1)]).isWithin(1e-9).of(1.0)
        assertThat(r.byMonth.keys).containsExactly(YearMonth.of(2025, 12), YearMonth.of(2026, 1), YearMonth.of(2026, 12)).inOrder()
    }

    @Test fun startDateClipsADayAndASessionAcrossMidnight() {
        val across = session(at(2026, 5, 31, 23), hours = 2.0, dose = 4.0) // 1 h May, 1 h June
        val r = DoseLog.report(listOf(across, session(at(2026, 5, 10), dose = 100.0)), prague, today, startDate = LocalDate.of(2026, 6, 1))
        assertThat(r.sinceStart).isWithin(1e-9).of(2.0)
        assertThat(r.sessionsCounted).isEqualTo(1)
        assertThat(r.sessions.single().microSv).isWithin(1e-9).of(2.0)
    }

    @Test fun monthBoundaryUsesLocalTimeNotUtc() {
        // 2026-04-30 23:30 UTC is 2026-05-01 01:30 in Prague: a May session
        val utcNight = ZonedDateTime.of(2026, 4, 30, 23, 30, 0, 0, ZoneId.of("UTC")).toInstant().toEpochMilli()
        val r = DoseLog.report(listOf(session(utcNight, hours = 0.25, dose = 1.0)), prague, today)
        assertThat(r.byMonth.keys).containsExactly(YearMonth.of(2026, 5))
        val utc = DoseLog.report(listOf(session(utcNight, hours = 0.25, dose = 1.0)), ZoneId.of("UTC"), today)
        assertThat(utc.byMonth.keys).containsExactly(YearMonth.of(2026, 4))
    }

    @Test fun importedSessionsAreExcludedByDefault() {
        val list = listOf(
            session(at(2026, 12, 26, 9), dose = 1.0),
            session(at(2026, 12, 26, 11), dose = 100.0, imported = true),
        )
        val def = DoseLog.report(list, prague, today)
        assertThat(def.today).isWithin(1e-9).of(1.0)
        assertThat(def.excludedImported).isEqualTo(1)
        assertThat(DoseLog.report(list, prague, today, DoseFilter(includeImported = true)).today).isWithin(1e-9).of(101.0)
        val all = DoseLog.report(list, prague, today, DoseFilter(true))
        assertThat(all.today).isWithin(1e-9).of(101.0)
        assertThat(all.excludedImported).isEqualTo(0)
    }

    @Test fun sourcesAndResetsAreCountedAndTopSessionsAreSorted() {
        val list = listOf(
            session(at(2026, 12, 1), dose = 1.0, source = DoseSource.DEVICE, resets = 1, name = "small"),
            session(at(2026, 12, 2), dose = 9.0, source = DoseSource.INTEGRATED, name = "big"),
            session(at(2026, 12, 3), dose = 0.0, name = "empty"),
        )
        val r = DoseLog.report(list, prague, today)
        assertThat(r.sessions.map { it.session.name }).containsExactly("big", "small").inOrder()
        assertThat(r.deviceCounterSessions).isEqualTo(1)
        assertThat(r.integratedSessions).isEqualTo(1)
        assertThat(r.sessionsWithCounterReset).isEqualTo(1)
    }

    @Test fun futureDaysAreNotInSinceStartTotal() {
        val r = DoseLog.report(listOf(session(at(2027, 1, 5), dose = 5.0)), prague, today)
        assertThat(r.sinceStart).isEqualTo(0.0)
    }

    @Test fun emptyLog() {
        val r = DoseLog.report(emptyList(), prague, today)
        assertThat(r.isEmpty).isTrue()
        assertThat(r.thisYear).isEqualTo(0.0)
    }

    // ---- reference levels ----------------------------------------------------------------------------------------

    @Test fun levelsNotifyOncePerPeriod() {
        val r = DoseLog.report(listOf(session(at(2026, 12, 26), dose = 50.0)), prague, today)
        val first = ReferenceLevels.crossings(r, today, day = 40.0, month = 0.0, year = 100.0, alreadyNotified = emptySet())
        assertThat(first.map { it.period }).containsExactly(LevelPeriod.DAY)
        assertThat(ReferenceLevels.key(first.single())).isEqualTo("DAY:2026-12-26")
        assertThat(ReferenceLevels.crossings(r, today, 40.0, 0.0, 100.0, setOf("DAY:2026-12-26"))).isEmpty()
        // a new day with a new total notifies again
        val tomorrow = today.plusDays(1)
        val r2 = DoseLog.report(listOf(session(at(2026, 12, 27), dose = 50.0)), prague, tomorrow)
        assertThat(ReferenceLevels.crossings(r2, tomorrow, 40.0, 0.0, 0.0, setOf("DAY:2026-12-26"))).hasSize(1)
        // all three at once, a level of 0 is off
        val all = ReferenceLevels.crossings(r, today, 10.0, 10.0, 10.0, emptySet())
        assertThat(all.map { ReferenceLevels.key(it) }).containsExactly("DAY:2026-12-26", "MONTH:2026-12", "YEAR:2026").inOrder()
        assertThat(ReferenceLevels.crossings(r, today, 0.0, -1.0, 0.0, emptySet())).isEmpty()
        // reaching the level exactly counts
        assertThat(ReferenceLevels.crossings(r, today, 50.0, 0.0, 0.0, emptySet())).hasSize(1)
    }
}

class DoseLogCsvTest {
    private val prague = java.time.ZoneId.of("Europe/Prague")

    @Test fun csvHasSummaryMonthsAndSessionsAndGuardsNames() {
        val start = java.time.ZonedDateTime.of(2026, 12, 26, 9, 0, 0, 0, prague).toInstant().toEpochMilli()
        val s = DoseSessionInput(1, "uuid-1", "=cmd, \"x\"", start, start + 3_600_000, 1.5, DoseSource.DEVICE, counterResets = 1)
        val today = LocalDate.of(2026, 12, 26)
        val report = DoseLog.report(listOf(s), prague, today)
        val csv = DoseLogCsv.toString(report, app.fieldtick.model.DoseLogConfig(startDate = "2026-01-01"), generatedAtMs = 0L)
        val lines = csv.trimEnd().split("\r\n")
        assertThat(lines.first()).isEqualTo("scope,key,value,unit,start_utc,end_utc,source,counter_resets,name")
        assertThat(lines).contains("total,today,1.5000,uSv,,,,,")
        assertThat(lines).contains("month,2026-12,1.5000,uSv,,,,,")
        assertThat(lines).contains("year,2026,1.5000,uSv,,,,,")
        assertThat(lines).contains("info,start_date,2026-01-01,,,,,,")
        assertThat(lines.last()).isEqualTo("session,uuid-1,1.5000,uSv,2026-12-26T08:00:00Z,2026-12-26T09:00:00Z,detector_counter,1,\"'=cmd, \"\"x\"\"\"")
        assertThat(csv).contains("Not a certified dosimeter")
    }
}
