package app.fieldtick.data.doselog

import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** A session reduced to what the dose log needs. [microSv] is the session's dose from [source]. */
data class DoseSessionInput(
    val id: Long,
    val uuid: String,
    val name: String,
    val startWallMs: Long,
    val endWallMs: Long,
    val microSv: Double,
    val source: DoseSource,
    /** Counter resets/wraparounds seen while the detector counter was read (0 for [DoseSource.INTEGRATED]). */
    val counterResets: Int = 0,
    /** Merged from a shared trip or imported from a file: somebody else's (or an old) recording. */
    val imported: Boolean = false,
    /** Dose curve of the session, used only to share the dose over days when it crosses midnight. */
    val shape: DoseCurve? = null,
)

/** Which sessions count. Imported ones are off by default: the log is the user's own personal dose. */
data class DoseFilter(val includeImported: Boolean = false) {
    fun accepts(s: DoseSessionInput): Boolean = includeImported || !s.imported
}

data class SessionDoseShare(val session: DoseSessionInput, /** Dose inside the reporting range, µSv. */ val microSv: Double)

data class DoseReport(
    val zone: ZoneId,
    val startDate: LocalDate?,
    val today: Double,
    val thisMonth: Double,
    val thisYear: Double,
    /** Total from [startDate] (or all time when null) until today. */
    val sinceStart: Double,
    val byDay: Map<LocalDate, Double>,
    val byMonth: Map<YearMonth, Double>,
    val byYear: Map<Int, Double>,
    /** Counted sessions with a dose, biggest first. */
    val sessions: List<SessionDoseShare>,
    val sessionsCounted: Int,
    val excludedImported: Int,
    val deviceCounterSessions: Int,
    val integratedSessions: Int,
    val sessionsWithCounterReset: Int,
) {
    val isEmpty: Boolean get() = sessionsCounted == 0
}

/** Aggregation of the personal dose log. */
object DoseLog {
    fun report(
        inputs: List<DoseSessionInput>,
        zone: ZoneId,
        today: LocalDate,
        filter: DoseFilter = DoseFilter(),
        startDate: LocalDate? = null,
    ): DoseReport {
        val counted = inputs.filter { filter.accepts(it) }
        val byDay = sortedMapOf<LocalDate, Double>()
        val shares = ArrayList<SessionDoseShare>()
        for (s in counted) {
            val days = DoseMath.splitByDay(s.microSv, s.startWallMs, s.endWallMs, zone, s.shape)
            var inRange = 0.0
            for ((d, v) in days) {
                if (startDate != null && d.isBefore(startDate)) continue
                inRange += v
                byDay.merge(d, v, Double::plus)
            }
            if (inRange > 0.0) shares += SessionDoseShare(s, inRange)
        }
        val byMonth = sortedMapOf<YearMonth, Double>()
        val byYear = sortedMapOf<Int, Double>()
        for ((d, v) in byDay) {
            byMonth.merge(YearMonth.from(d), v, Double::plus)
            byYear.merge(d.year, v, Double::plus)
        }
        val ym = YearMonth.from(today)
        val inReport = shares.map { it.session }
        return DoseReport(
            zone = zone,
            startDate = startDate,
            today = byDay[today] ?: 0.0,
            thisMonth = byMonth[ym] ?: 0.0,
            thisYear = byYear[today.year] ?: 0.0,
            sinceStart = byDay.filterKeys { !it.isAfter(today) }.values.sum(),
            byDay = byDay,
            byMonth = byMonth,
            byYear = byYear,
            sessions = shares.sortedByDescending { it.microSv },
            sessionsCounted = inReport.size,
            excludedImported = inputs.count { it.imported && !filter.includeImported },
            deviceCounterSessions = inReport.count { it.source == DoseSource.DEVICE },
            integratedSessions = inReport.count { it.source == DoseSource.INTEGRATED },
            sessionsWithCounterReset = inReport.count { it.counterResets > 0 },
        )
    }
}

/** The "how does this compare to natural background" sentence's numbers. */
object DoseComparison {
    /**
     * Reference outdoor natural-background gamma dose rate in the Czech Republic, µSv/h: a round figure inside the
     * 0.05-0.3 µSv/h range the Czech State Office for Nuclear Safety (SÚJB, sujb.gov.cz) gives for the ambient
     * dose-equivalent rate of gamma radiation (cosmic + terrestrial; SÚRO, suro.cz: terrestrial 0.006-0.245 plus
     * cosmic 0.03-0.07). It is a reference to compare against, not an official national average; the user can change it.
     */
    const val DEFAULT_BACKGROUND_MICRO_SV_H = 0.10

    fun microSvPerDay(backgroundMicroSvH: Double): Double = backgroundMicroSvH * 24.0

    /** [microSv] expressed as days of natural background at [backgroundMicroSvH]; null when the reference is not positive. */
    fun backgroundDays(microSv: Double, backgroundMicroSvH: Double): Double? =
        if (backgroundMicroSvH.isFinite() && backgroundMicroSvH > 0.0 && microSv.isFinite()) microSv / microSvPerDay(backgroundMicroSvH) else null
}

/** A personal reference level the user set (µSv over a period). */
enum class LevelPeriod { DAY, MONTH, YEAR }

data class LevelCrossing(val period: LevelPeriod, /** e.g. "2026-12-26", "2026-12", "2026". */ val periodKey: String, val levelMicroSv: Double, val totalMicroSv: Double)

object ReferenceLevels {
    /**
     * Levels crossed by [report]'s current day/month/year totals (a level of 0 or less = not set) that were not
     * already announced ([alreadyNotified] holds `"DAY:2026-12-26"`-style keys). A level notifies once per period.
     */
    fun crossings(report: DoseReport, today: LocalDate, day: Double, month: Double, year: Double, alreadyNotified: Set<String>): List<LevelCrossing> {
        val out = ArrayList<LevelCrossing>()
        fun check(p: LevelPeriod, key: String, level: Double, total: Double) {
            if (level > 0.0 && total >= level && "${p.name}:$key" !in alreadyNotified) out += LevelCrossing(p, key, level, total)
        }
        check(LevelPeriod.DAY, today.toString(), day, report.today)
        check(LevelPeriod.MONTH, YearMonth.from(today).toString(), month, report.thisMonth)
        check(LevelPeriod.YEAR, today.year.toString(), year, report.thisYear)
        return out
    }

    fun key(c: LevelCrossing): String = "${c.period.name}:${c.periodKey}"
}
