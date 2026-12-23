package app.fieldtick.service

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Regression tests for the safety review (#7 wake lock renewal, #8 service stop flow). */
class ServiceLifecycleTest {
    @Test fun wakeLockIsRenewedPeriodicallyWhileASurveyRuns() {
        val r = WakeLockRenewal(intervalMs = 60 * 60_000L, startMs = 0)
        assertThat(r.due(30 * 60_000L, surveyRunning = true)).isFalse()
        assertThat(r.due(60 * 60_000L, surveyRunning = true)).isTrue()
        assertThat(r.due(61 * 60_000L, surveyRunning = true)).isFalse()
        // Hours later (past the original 10 h cap) it keeps being renewed.
        var renewals = 0
        for (h in 2..14) if (r.due(h * 60 * 60_000L, surveyRunning = true)) renewals++
        assertThat(renewals).isEqualTo(13)
        // Not while idle.
        assertThat(r.due(20 * 60 * 60_000L, surveyRunning = false)).isFalse()
    }

    @Test fun serviceStopsAfterTheStopEvenIfAnAckArrivedMeanwhile() {
        val g = StopGate()
        g.onStopRequested()
        // An ACTION_ACK during the stop bumps the start id (stopSelfResult(oldId) would then fail) but is no start.
        assertThat(g.shouldStop(engineRunning = false)).isTrue()
    }

    @Test fun aStartDuringTheStopKeepsTheService() {
        val g = StopGate()
        g.onStopRequested()
        g.onStartRequested()
        assertThat(g.shouldStop(engineRunning = false)).isFalse()
        // The next stop resets it.
        g.onStopRequested()
        assertThat(g.shouldStop(engineRunning = false)).isTrue()
        // And a running engine is never left without its service.
        assertThat(g.shouldStop(engineRunning = true)).isFalse()
    }
}
