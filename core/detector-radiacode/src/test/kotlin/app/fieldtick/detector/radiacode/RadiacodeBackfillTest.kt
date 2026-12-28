package app.fieldtick.detector.radiacode

import app.fieldtick.protocol.DataBufResult
import app.fieldtick.protocol.DataRecord
import app.fieldtick.protocol.OLD_DATA_FLAG
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** History replayed in a reconnect's DATA_BUF backlog → past readings (synthetic buffers). */
class RadiacodeBackfillTest {
    private val readElapsed = 5_000_000L
    private val readWall = 1_798_027_200_000L

    private fun current(ts: Int, seq: Int = 0) = DataRecord.RealTime(seq, ts, 20.0, 2e-5, 5.0, 6.0, flags = 0, realTimeFlags = 0)
    private fun oldRt(ts: Int, cps: Double = 30.0) = DataRecord.RealTime(0, ts, cps, 3e-5, 5.0, 6.0, flags = OLD_DATA_FLAG or 0x1000, realTimeFlags = 0)
    private fun db(ts: Int, cps: Double) = DataRecord.DoseRateDb(0, ts, count = 10, countRate = cps, doseRate = 2e-5, doseRateErrPct = 7.0, flags = 0x9000)
    private fun result(vararg r: DataRecord) = DataBufResult(r.toList(), DataBufResult.COMPLETE, 0, 0)

    @Test
    fun historyBecomesPastReadingsOldestFirstOnTheReadTimeBase() {
        val block = DataRecord.DoseRateDbBlock(1, -30_000, 100, listOf(db(-30_000, 11.0), db(-29_900, 12.0), db(-29_800, 13.0)))
        val r = RadiacodeBackfill.readings(result(current(50), block, db(-20_000, 14.0)), readElapsed, readWall)
        assertThat(r.readings.map { it.cps }).containsExactly(11.0, 12.0, 13.0, 14.0).inOrder()
        // ts × 10 ms before the read (-30 000 ticks = 300 s ago).
        assertThat(r.readings.first().elapsedMs).isEqualTo(readElapsed - 300_000)
        assertThat(r.readings.first().wallMs).isEqualTo(readWall - 300_000)
        assertThat(r.readings.all { it.backfilled }).isTrue()
        assertThat(r.readings.first().doseRateMicroSvH).isWithin(1e-9).of(0.2)
        assertThat(r.readings.zipWithNext { a, b -> b.elapsedMs > a.elapsedMs }.all { it }).isTrue()
        assertThat(r.note).contains("4 reading(s)")
    }

    @Test
    fun aReplayedRealTimeRecordAtTheSameMomentAsADatabaseSampleIsOneReading() {
        val r = RadiacodeBackfill.readings(result(current(0), db(-1_000, 14.0), oldRt(-1_000, cps = 99.0), oldRt(-990)), readElapsed, readWall)
        assertThat(r.readings.map { it.cps }).containsExactly(14.0).inOrder() // -990 is 100 ms later: the same one
        assertThat(r.note).contains("2 duplicate(s)")
    }

    @Test
    fun nothingIsBackfilledWhenTheTimeBaseCannotBeChecked() {
        // No current record to anchor against.
        assertThat(RadiacodeBackfill.readings(result(db(-1_000, 14.0)), readElapsed, readWall).readings).isEmpty()
        // Current records that don't come out at the read time: the offsets mean something else on this firmware.
        val off = RadiacodeBackfill.readings(result(current(12_800), db(-1_000, 14.0)), readElapsed, readWall)
        assertThat(off.readings).isEmpty()
        assertThat(off.note).contains("not used")
    }

    @Test
    fun recordsAtOrAfterTheReadAndUnusableRatesAreNotHistory() {
        val r = RadiacodeBackfill.readings(
            result(current(10), db(-500, Double.NaN), db(-400, -1.0), db(-300, 5.0), db(0, 6.0), db(20, 7.0)),
            readElapsed, readWall,
        )
        assertThat(r.readings.map { it.cps }).containsExactly(5.0)
    }

    @Test
    fun anEmptyOrLiveOnlyBacklogGivesNothing() {
        assertThat(RadiacodeBackfill.readings(result(), readElapsed, readWall).readings).isEmpty()
        assertThat(RadiacodeBackfill.readings(result(current(-50), current(0)), readElapsed, readWall).readings).isEmpty()
    }
}
