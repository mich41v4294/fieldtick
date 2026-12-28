package app.fieldtick.detector.radiacode

import app.fieldtick.detector.DetectorEvent
import app.fieldtick.protocol.DataBufResult
import app.fieldtick.protocol.DataRecord
import app.fieldtick.protocol.Units

/**
 * Turns the DATA_BUF backlog a RadiaCode replays after a reconnect into past readings.
 *
 * What the detector provides (reverse-engineered, not vendor-documented; cdump/radiacode PR #67 `docs/PROTOCOL.md` §8
 * and the firmware 4.15 report in that PR's discussion): reading DATA_BUF drains it; after a disconnect it holds the
 * current records followed by replayed history, flagged "old data" (flag bit 15), mostly as DoseRateDB samples
 * (single records or `eid = 1` multi-sample blocks). A record's time is the host time of the read plus
 * `ts_offset × 10 ms` (history has negative offsets). How far back the detector keeps history is not documented.
 *
 * Because the time base is the least certain part, it is checked on every backlog: the newest *current* record must
 * come out at the read time (within [ANCHOR_TOLERANCE_PAST_MS] / [ANCHOR_TOLERANCE_FUTURE_MS]). If it doesn't, or
 * there is no current record to check against, nothing is backfilled.
 */
object RadiacodeBackfill {
    const val ANCHOR_TOLERANCE_PAST_MS = 15_000L
    const val ANCHOR_TOLERANCE_FUTURE_MS = 5_000L
    /** Two history records closer than this are the same measurement (DoseRateDB and a replayed real-time record). */
    const val DUPLICATE_WINDOW_MS = 200L

    class Result(val readings: List<DetectorEvent.Reading>, val note: String)

    /**
     * Past readings (oldest first, strictly increasing times, all before the read) from [backlog], read at
     * [readElapsedMs] / [readWallMs]. Never throws; an unusable backlog gives no readings and says why in [Result.note].
     */
    fun readings(backlog: DataBufResult, readElapsedMs: Long, readWallMs: Long): Result {
        val records = backlog.records
        val history = ArrayList<DataRecord.DoseRateDb>()
        val oldRealTime = ArrayList<DataRecord.RealTime>()
        var newestCurrentTs: Int? = null
        for (r in records) {
            when (r) {
                is DataRecord.DoseRateDbBlock -> history += r.samples
                is DataRecord.DoseRateDb -> history += r
                is DataRecord.RealTime -> if (r.oldData) oldRealTime += r else newestCurrentTs = maxOf(newestCurrentTs ?: Int.MIN_VALUE, r.tsOffset10ms)
                else -> Unit
            }
        }
        if (history.isEmpty() && oldRealTime.isEmpty()) return Result(emptyList(), "no history in the backlog (${records.size} record(s))")
        val anchor = newestCurrentTs
            ?: return Result(emptyList(), "history not used: no current record to check the time base against")
        val anchorMs = anchor * 10L
        if (anchorMs < -ANCHOR_TOLERANCE_PAST_MS || anchorMs > ANCHOR_TOLERANCE_FUTURE_MS) {
            return Result(emptyList(), "history not used: current records come out ${anchorMs / 1000.0} s from the read time")
        }

        class Candidate(val offsetMs: Long, val reading: (Long, Long) -> DetectorEvent.Reading)
        val candidates = ArrayList<Candidate>(history.size + oldRealTime.size)
        for (d in history) {
            val cps = d.countRate.usable() ?: continue
            candidates += Candidate(d.tsOffset10ms * 10L) { e, w ->
                DetectorEvent.Reading(
                    e, w, cps = cps,
                    doseRateMicroSvH = Units.doseRateToMicroSvH(d.doseRate).usable(),
                    doseRateErrPct = d.doseRateErrPct.usable(),
                    backfilled = true,
                )
            }
        }
        val fromDb = candidates.size
        for (rt in oldRealTime) {
            val cps = rt.countRate.usable() ?: continue
            candidates += Candidate(rt.tsOffset10ms * 10L) { e, w ->
                DetectorEvent.Reading(
                    e, w, cps = cps, cpsErrPct = rt.countRateErrPct.usable(),
                    doseRateMicroSvH = Units.doseRateToMicroSvH(rt.doseRate).usable(),
                    doseRateErrPct = rt.doseRateErrPct.usable(),
                    deviceFiltered = true, backfilled = true,
                )
            }
        }
        // DoseRateDB first: on a tie it wins (it is the detector's own database record).
        val byTime = candidates.withIndex().sortedWith(compareBy({ it.value.offsetMs }, { it.index })).map { it.value }
        val out = ArrayList<DetectorEvent.Reading>()
        var lastMs = Long.MIN_VALUE
        var duplicates = 0
        for (c in byTime) {
            if (c.offsetMs >= 0) continue // not history: at or after the read
            if (lastMs != Long.MIN_VALUE && c.offsetMs - lastMs < DUPLICATE_WINDOW_MS) { duplicates++; continue }
            lastMs = c.offsetMs
            out += c.reading(readElapsedMs + c.offsetMs, readWallMs + c.offsetMs)
        }
        val span = if (out.isEmpty()) "" else ", ${(-(out.first().elapsedMs - readElapsedMs)) / 1000} s back"
        return Result(out, "history: ${out.size} reading(s) ($fromDb DoseRateDB, ${oldRealTime.size} replayed real-time, $duplicates duplicate(s)$span)")
    }

    private fun Double.usable(): Double? = takeIf { it.isFinite() && it >= 0.0 }
}
