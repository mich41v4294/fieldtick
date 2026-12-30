package app.fieldtick.data

import app.fieldtick.data.db.EventKinds
import app.fieldtick.data.db.Session
import app.fieldtick.model.AlarmLevel
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SessionRecorderTest {
    private var g = TestGraph(recorderConfig = RecorderConfig(flushIntervalMs = 60_000, flushBatchSize = 50))

    @After fun tearDown() = g.close()

    private suspend fun start() = g.sessions.startSession("RC-110-123", "RC-110", "4.15")

    @Test fun flushesByBatchSize() = runBlocking<Unit> {
        val rec = start()
        repeat(49) { rec.append(sample(it * 0.5), null) }
        Thread.sleep(200)
        assertThat(g.db.sampleDao().count(rec.sessionId)).isEqualTo(0) // interval is 60 s, batch not reached
        rec.append(sample(24.5), null)
        eventually { g.db.sampleDao().count(rec.sessionId) == 50 }
        assertThat(g.db.sessionDao().get(rec.sessionId)!!.sampleCount).isEqualTo(50)
        rec.finish()
    }

    @Test fun flushesByTimer() = runBlocking<Unit> {
        g.close()
        g = TestGraph(recorderConfig = RecorderConfig(flushIntervalMs = 100, flushBatchSize = 1_000))
        val rec = start()
        repeat(3) { rec.append(sample(it.toDouble()), null) }
        rec.event(EventKinds.ALARM, AlarmLevel.WARNING, """{"x":1}""")
        eventually { g.db.sampleDao().count(rec.sessionId) == 3 && g.db.eventDao().all(rec.sessionId).size == 1 }
        rec.finish()
    }

    @Test fun appendNeverBlocksAndFinishDrainsEverything() = runBlocking<Unit> {
        val rec = start()
        val t = System.nanoTime()
        repeat(10_000) { rec.append(sample(it * 0.5), fix(it * 0.5)) }
        val ms = (System.nanoTime() - t) / 1e6
        assertThat(ms).isLessThan(2_000.0)
        rec.finish()
        assertThat(rec.isClosed).isTrue()
        assertThat(g.db.sampleDao().count(rec.sessionId)).isEqualTo(10_000)
        val s = g.db.sessionDao().get(rec.sessionId)!!
        assertThat(s.endWallMs).isEqualTo(sample(9_999 * 0.5).wallMs)
        assertThat(s.sampleCount).isEqualTo(10_000)
        assertThat(g.sessions.activeRecorder.value).isNull()
        // after finish: rejected, finish idempotent
        assertThat(rec.append(sample(1e6), null)).isFalse()
        rec.finish()
    }

    @Test fun statsIntegrateDoseSkippingGapsAndTrackDistance() = runBlocking<Unit> {
        val rec = start()
        // 1 h at 1 µSv/h sampled every 2 s → 1 µSv; then a 60 s gap (not integrated); 0.5 h at 2 µSv/h → +1 µSv
        var t = 0.0
        while (t <= 3600.0) { rec.append(sample(t, cps = 77.0, dose = 1.0), fix(t, northM = t * 0.1)); t += 2.0 }
        t = 3660.0
        val end = 3660.0 + 1800.0
        while (t <= end) { rec.append(sample(t, cps = 154.0, dose = 2.0), fix(t, northM = 3600 * 0.1)); t += 2.0 }
        rec.finish()
        val s = g.db.sessionDao().get(rec.sessionId)!!
        assertThat(s.sessionDoseMicroSv).isWithin(0.01).of(2.0)
        assertThat(s.maxDoseRate).isEqualTo(2.0)
        assertThat(s.maxCps).isEqualTo(154.0)
        // the jitter filter withholds the last partial gate (~15 m) of a walk without Doppler speed
        assertThat(s.distanceM).isWithin(25.0).of(360.0)
        assertThat(rec.stats.value.sessionDoseMicroSv).isWithin(1e-9).of(s.sessionDoseMicroSv)
    }

    @Test fun staleFixIsNotAttached() = runBlocking<Unit> {
        val rec = start()
        rec.append(sample(0.0), fix(0.0))
        rec.append(sample(30.0), fix(0.0)) // fix 30 s old
        rec.finish()
        val rows = g.db.sampleDao().all(rec.sessionId)
        assertThat(rows[0].lat).isNotNull()
        assertThat(rows[1].lat).isNull()
        assertThat(rows[0].altitudeM).isEqualTo(300.0)
    }

    @Test fun pressureIsStoredWhenGivenAndNullOtherwise() = runBlocking<Unit> {
        val rec = start()
        rec.append(sample(0.0), fix(0.0), pressureHpa = 975.5)
        rec.append(sample(1.0), fix(1.0))
        rec.append(sample(2.0), fix(2.0), pressureHpa = Double.NaN)
        rec.finish()
        assertThat(g.db.sampleDao().all(rec.sessionId).map { it.pressureHpa }).containsExactly(975.5, null, null).inOrder()
    }

    @Test fun backgroundIsWritten() = runBlocking<Unit> {
        val rec = start()
        rec.setBackground(21.0, 0.27, T0)
        rec.flush()
        val s = g.db.sessionDao().get(rec.sessionId)!!
        assertThat(s.backgroundCps).isEqualTo(21.0)
        assertThat(s.backgroundMicroSvH).isEqualTo(0.27)
        rec.finish()
    }

    @Test fun startingAnotherSessionFinishesTheActiveOne() = runBlocking<Unit> {
        val a = start()
        a.append(sample(0.0), null)
        val b = start()
        assertThat(a.isClosed).isTrue()
        assertThat(g.db.sessionDao().get(a.sessionId)!!.endWallMs).isNotNull()
        assertThat(g.sessions.activeRecorder.value).isSameInstanceAs(b)
        b.finish()
    }

    // ---- resuming an interrupted session ---------------------------------------------------------------

    private val window = 30 * 60_000L

    /** Records [n] samples (walking north, cps rising to [peakCps]) and "kills the process": nothing finishes it. */
    private suspend fun crashAfterRecording(serial: String = "RC-110-123", n: Int = 100, peakCps: Double = 150.0): Long {
        val rec = g.sessions.startSession(serial, "RC-110", "4.15")
        repeat(n) { i ->
            val cps = if (i == n / 2) peakCps else 20.0
            rec.append(sample(i * 1.0, cps = cps, dose = cps / 77.0), fix(i * 1.0, northM = i * 1.0))
        }
        rec.event(EventKinds.CONNECTED, wallMs = sample(1.0).wallMs)
        rec.flush()
        // Process death: the recorder's coroutines die with the process, the row stays open.
        g.scope.cancel()
        g = TestGraph(db = g.db, recorderConfig = RecorderConfig(flushIntervalMs = 60_000, flushBatchSize = 50), now = sample(n - 1.0).wallMs)
        return rec.sessionId
    }

    @Test fun restartWithinWindowContinuesTheInterruptedSession() = runBlocking<Unit> {
        val sid = crashAfterRecording()
        val before = g.db.sessionDao().get(sid)!!
        g.now += 5 * 60_000 // back 5 min later
        g.sessions.recoverUnfinished() // app start (closes it as RECOVERED)
        val rec = g.sessions.startSession("RC-110-123", "RC-110", "4.15", resumeWithinMs = window)
        assertThat(rec.sessionId).isEqualTo(sid)
        assertThat(rec.resumed).isTrue()
        assertThat(g.db.sessionDao().get(sid)!!.endWallMs).isNull()
        assertThat(rec.stats.value.sampleCount).isEqualTo(100)
        assertThat(rec.stats.value.maxCps).isEqualTo(150.0)
        // New samples after the gap: the first flush must not wipe the stored part's stats.
        repeat(60) { i -> rec.append(sample(400.0 + i, cps = 30.0, dose = 30.0 / 77.0), fix(400.0 + i, northM = 100.0 + i)) }
        rec.flush()
        val mid = g.db.sessionDao().get(sid)!!
        assertThat(mid.sampleCount).isEqualTo(160)
        assertThat(mid.maxCps).isEqualTo(150.0)
        assertThat(mid.sessionDoseMicroSv).isGreaterThan(before.sessionDoseMicroSv)
        assertThat(mid.distanceM).isGreaterThan(before.distanceM.coerceAtLeast(90.0))
        rec.finish()
        val s = g.db.sessionDao().get(sid)!!
        assertThat(s.endWallMs).isEqualTo(sample(459.0).wallMs)
        assertThat(g.db.sampleDao().count(sid)).isEqualTo(160)
        assertThat(g.db.eventDao().all(sid).map { it.kind }).containsAtLeast(EventKinds.RECOVERED, EventKinds.RESUMED).inOrder()
        assertThat(g.db.sessionDao().count()).isEqualTo(1)
    }

    @Test fun resumeWorksWhetherOrNotStartUpRecoveryRanFirst() = runBlocking<Unit> {
        val sid = crashAfterRecording()
        g.now += 60_000
        // The engine may start recording before onAppStart's recovery: the open row is recovered, then reopened.
        val rec = g.sessions.startSession("RC-110-123", "RC-110", "4.15", resumeWithinMs = window)
        assertThat(rec.sessionId).isEqualTo(sid)
        assertThat(rec.stats.value.sampleCount).isEqualTo(100)
        // Recovery running afterwards leaves the now-active session alone.
        assertThat(g.sessions.recoverUnfinished()).isEmpty()
        assertThat(g.db.sessionDao().get(sid)!!.endWallMs).isNull()
        rec.finish()
    }

    @Test fun tooOldOtherDetectorOrStoppedByTheUserStartsANewSession() = runBlocking<Unit> {
        // 31 min later.
        var sid = crashAfterRecording()
        g.now += 31 * 60_000
        g.sessions.recoverUnfinished()
        var rec = g.sessions.startSession("RC-110-123", "RC-110", "4.15", resumeWithinMs = window)
        assertThat(rec.sessionId).isNotEqualTo(sid)
        assertThat(rec.resumed).isFalse()
        rec.finish()

        // Another detector.
        sid = crashAfterRecording(serial = "RC-110-999")
        g.now += 60_000
        g.sessions.recoverUnfinished()
        rec = g.sessions.startSession("RC-110-123", "RC-110", "4.15", resumeWithinMs = window)
        assertThat(rec.sessionId).isNotEqualTo(sid)
        rec.finish()
        assertThat(g.db.sessionDao().get(sid)!!.endWallMs).isNotNull()

        // Stopped by the user a minute ago: never reopened.
        val stopped = g.sessions.startSession("RC-110-123", "RC-110", "4.15")
        stopped.append(sample(1_000.0), null)
        stopped.finish()
        g.now = sample(1_060.0).wallMs
        rec = g.sessions.startSession("RC-110-123", "RC-110", "4.15", resumeWithinMs = window)
        assertThat(rec.sessionId).isNotEqualTo(stopped.sessionId)
        rec.finish()

        // Resume off (default): always new.
        sid = crashAfterRecording()
        g.now += 60_000
        rec = g.sessions.startSession("RC-110-123", "RC-110", "4.15")
        assertThat(rec.sessionId).isNotEqualTo(sid)
        rec.finish()
    }

    @Test fun recoverClosesCrashedSessionsWithRecomputedStats() = runBlocking<Unit> {
        // Simulate a crash: session row + samples written, stats stale, no end.
        val sid = g.db.sessionDao().insert(Session(startWallMs = T0, deviceSerial = "x"))
        g.db.sampleDao().insertAll((0..100).map { i ->
            val s = sample(i * 1.0, cps = 50.0 + i, dose = 1.0)
            val f = fix(i * 1.0, northM = i * 1.0)
            app.fieldtick.data.db.SamplePoint(
                sessionId = sid, wallMs = s.wallMs, elapsedMs = s.elapsedMs, cps = s.cps, cpsErrPct = 1.0,
                doseRateMicroSvH = s.doseRateMicroSvH, lat = f.lat, lon = f.lon, accuracyM = 4f,
            )
        })
        val empty = g.db.sessionDao().insert(Session(startWallMs = T0 + 5, deviceSerial = "y"))
        val active = start()

        val recovered = g.sessions.recoverUnfinished()
        assertThat(recovered).containsExactly(sid, empty)
        val s = g.db.sessionDao().get(sid)!!
        assertThat(s.endWallMs).isEqualTo(sample(100.0).wallMs)
        assertThat(s.sampleCount).isEqualTo(101)
        assertThat(s.maxCps).isEqualTo(150.0)
        assertThat(s.sessionDoseMicroSv).isWithin(1e-6).of(100.0 / 3600.0)
        assertThat(s.distanceM).isWithin(25.0).of(100.0)
        assertThat(g.db.sessionDao().get(empty)!!.endWallMs).isEqualTo(T0 + 5)
        assertThat(g.db.eventDao().all(sid).single().kind).isEqualTo(EventKinds.RECOVERED)
        assertThat(g.db.sessionDao().get(active.sessionId)!!.endWallMs).isNull() // active untouched
        assertThat(g.sessions.recoverUnfinished()).isEmpty()
        active.finish()
    }

    @Test fun chartAndSummaryFlows() = runBlocking<Unit> {
        val rec = start()
        repeat(1200) { rec.append(sample(it * 0.5, cps = if (it == 600) 999.0 else 20.0), null) }
        rec.finish()
        val chart = g.sessions.chart(rec.sessionId, T0, T0 + 600_000, maxPoints = 100)
        assertThat(chart.size).isAtMost(100)
        assertThat(chart.maxOf { it.cpsMax }).isEqualTo(999.0)
        assertThat(g.sessions.observeChart(rec.sessionId, T0, T0 + 600_000, 100).first()).isEqualTo(chart)
        assertThat(g.sessions.observeSessions().first().single().session.sampleCount).isEqualTo(1200)
    }

    @Test fun nonFiniteReadingsAreDroppedAndDoNotPoisonTheSession() = runBlocking<Unit> {
        val rec = start()
        rec.append(sample(0.0, dose = 1.0), fix(0.0))
        rec.append(sample(0.5, dose = Double.NaN), fix(0.5))
        rec.append(sample(1.0, cps = Double.POSITIVE_INFINITY), null)
        rec.append(sample(1.0).copy(cpsErrPct = Double.NaN, doseRateErrPct = Double.NaN), fix(1.0).copy(accuracyM = Float.NaN))
        rec.append(sample(2.0, dose = 1.0), fix(2.0))
        rec.finish()
        val s = g.db.sessionDao().get(rec.sessionId)!!
        assertThat(s.sampleCount).isEqualTo(3)
        assertThat(s.sessionDoseMicroSv.isFinite()).isTrue()
        assertThat(rec.stats.value.droppedInvalid).isEqualTo(2)
        val rows = g.db.sampleDao().all(rec.sessionId)
        assertThat(rows).hasSize(3)
        assertThat(rows[1].cpsErrPct).isEqualTo(0.0)
        assertThat(rows[1].accuracyM).isNull()
    }

    @Test fun batchedReadingsWithSameElapsedUseWallClockForDose() = runBlocking<Unit> {
        val rec = start()
        // 1 h of 1 µSv/h where each pair of readings shares one elapsed timestamp
        var i = 0
        while (i <= 7200) {
            val base = sample(i * 0.5, dose = 1.0)
            rec.append(base.copy(elapsedMs = E0 + (i / 2) * 1000L), null)
            i++
        }
        rec.finish()
        assertThat(g.db.sessionDao().get(rec.sessionId)!!.sessionDoseMicroSv).isWithin(0.01).of(1.0)
    }

    @Test fun bucketWidthKeepsPointCountWithinLimit() {
        val r = g.sessions
        for ((from, to, n) in listOf(Triple(0L, 999L, 10), Triple(0L, 1000L, 10), Triple(T0, T0 + 600_000, 600), Triple(0L, Long.MAX_VALUE, 600), Triple(5L, 5L, 100))) {
            val b = r.bucketMs(from, to, n)
            assertThat(b).isAtLeast(1)
            assertThat((to - from) / b).isLessThan(n.toLong())
        }
    }

    @Test fun systemicWriteFailureKeepsRowsBufferedWithBackoffAndRecovers() = runBlocking<Unit> {
        g.close()
        g = TestGraph(recorderConfig = RecorderConfig(flushIntervalMs = 20, flushBatchSize = 5))
        val rec = start()
        g.db.openHelper.writableDatabase.execSQL("PRAGMA query_only = 1") // every write now fails (not a constraint)
        repeat(200) { rec.append(sample(it * 0.5), null) }
        eventually { rec.stats.value.flushFailures >= 2 }
        Thread.sleep(300)
        val failures = rec.stats.value.flushFailures
        assertThat(failures).isLessThan(15) // backoff, not one attempt per append/tick
        assertThat(rec.stats.value.droppedInvalid).isEqualTo(0)
        assertThat(g.db.sampleDao().count(rec.sessionId)).isEqualTo(0)
        g.db.openHelper.writableDatabase.execSQL("PRAGMA query_only = 0")
        rec.finish()
        assertThat(g.db.sampleDao().count(rec.sessionId)).isEqualTo(200)
        assertThat(rec.stats.value.droppedInvalid).isEqualTo(0)
    }

    @Test fun constraintViolationsAreDroppedNotRetriedForever() = runBlocking<Unit> {
        g.close()
        g = TestGraph(recorderConfig = RecorderConfig(flushIntervalMs = 20, flushBatchSize = 5))
        val rec = start()
        rec.append(sample(0.0), null)
        rec.flush()
        g.db.sessionDao().delete(rec.sessionId) // FK now fails for every further row
        repeat(20) { rec.append(sample(1.0 + it), null) }
        eventually { rec.stats.value.droppedInvalid == 20 }
        rec.finish()
        assertThat(rec.isClosed).isTrue()
    }
}
