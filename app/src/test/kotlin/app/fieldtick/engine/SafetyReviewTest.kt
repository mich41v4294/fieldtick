package app.fieldtick.engine

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.alarms.AlarmKind
import app.fieldtick.audio.AlertKind
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AppSettings
import app.fieldtick.model.LinkState
import app.fieldtick.model.Sample
import app.fieldtick.protocol.sim.SimulatedRadiacode
import app.fieldtick.session.DeviceSession
import app.fieldtick.session.DeviceUpdate
import app.fieldtick.session.Target
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

/**
 * Regression tests for the safety review (frozen values presented as live, NaN dose read as 0, watchdog
 * exclusions). Same harness as [SurveyEngineTest]: the real [DeviceSession] against the byte-level simulator.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SafetyReviewTest {
    private class Field(var cps: Double = 20.0) : (Double) -> Double {
        override fun invoke(t: Double) = cps
    }

    private inner class H(val ts: TestScope, settings: AppSettings = AppSettings(), texts: EngineTexts = EnglishEngineTexts) {
        val clock = object : SurveyClock {
            override fun elapsedMs() = 5_000_000L + ts.testScheduler.currentTime
            override fun wallMs() = 1_766_000_000_000L + ts.testScheduler.currentTime
        }
        val field = Field()
        val sim = SimulatedRadiacode(field, clockMs = { clock.wallMs() }, random = Random(7))
        val transport = PausableTransport(sim)
        val session = DeviceSession(
            ApplicationProvider.getApplicationContext(), ts.backgroundScope, clock,
            simulatorTransport = { transport }, captureDir = null,
        )
        val store = FakeStore(settings)
        val audio = FakeAudio()
        val watch = FakeWatch()
        val notifier = FakeNotifier()
        val dispatcher = StandardTestDispatcher(ts.testScheduler)
        val engine = SurveyEngine(
            session, store, audio, watch, notifier, FakeLocation(), FakeBattery(), clock, ts.backgroundScope,
            dispatcher = dispatcher, computeDispatcher = dispatcher, texts = texts,
        )
        val state get() = engine.state.value

        fun start(userVisible: Boolean = true) {
            engine.startSurvey(Target.Simulator, userVisible)
            ts.runCurrent()
        }

        fun advance(ms: Long) {
            ts.advanceTimeBy(ms)
            ts.runCurrent()
        }

        /** Rewrites every sample between the session and the engine. */
        fun corrupt(f: (Sample) -> Sample) {
            val orig = session.sink!!
            session.sink = { u -> orig(if (u is DeviceUpdate.Samples) DeviceUpdate.Samples(u.samples.map(f)) else u) }
        }
    }

    // ---- #1 frozen value presented as live -------------------------------------------------------

    /** Records keep arriving but every count rate is rejected by the signal chain: the watchdog must still run. */
    @Test
    fun rejectedSamplesDoNotCountAsFreshData() = runTest {
        val h = H(this)
        h.start()
        h.advance(10_000)
        assertThat(h.state.link.state).isEqualTo(LinkState.CONNECTED)
        val frozenAt = h.state.reading!!.elapsedMs
        h.corrupt { it.copy(cps = Double.NaN) }

        h.advance(7_000)
        assertThat(h.state.reading!!.elapsedMs).isEqualTo(frozenAt)
        assertThat(h.state.alarms.of(AlarmKind.CONNECTION)?.level).isEqualTo(AlarmLevel.WARNING)
        assertThat(h.audio.alerts.map { it.kind }).contains(AlertKind.NO_DATA)
        assertThat(h.state.link.readingStale).isTrue()
        // The watch is not told the old value is live, even though DeviceSession (which saw finite records) says CONNECTED.
        assertThat(h.watch.frames.last().link).isEqualTo(LinkState.NO_DATA)

        h.advance(12_000)
        assertThat(h.state.alarms.level).isEqualTo(AlarmLevel.CONNECTION_LOST)
        assertThat(h.watch.frames.last().alarm).isEqualTo(AlarmLevel.CONNECTION_LOST)
        assertThat(h.notifier.current?.level).isEqualTo(AlarmLevel.CONNECTION_LOST)
    }

    /** The detector itself reports NaN count rates: DeviceSession must not call that fresh (NO_DATA, then reconnect). */
    @Test
    fun nonFiniteRecordsFromTheDetectorTripTheSessionWatchdogs() = runTest {
        val h = H(this)
        h.start()
        h.advance(10_000)
        assertThat(h.session.state.value.link).isEqualTo(LinkState.CONNECTED)
        h.sim.faultCountRate = Double.NaN

        h.advance(7_000)
        assertThat(h.session.state.value.link).isEqualTo(LinkState.NO_DATA)
        assertThat(h.state.alarms.of(AlarmKind.CONNECTION)?.level).isEqualTo(AlarmLevel.WARNING)

        h.advance(12_000)
        assertThat(h.state.alarms.level).isEqualTo(AlarmLevel.CONNECTION_LOST)
        h.advance(10_000)
        // FORCE_RECONNECT_MS (20 s) without usable records: the session reconnected.
        assertThat(h.state.log.any { "forcing reconnect" in it }).isTrue()

        // Valid data again: everything recovers.
        h.sim.faultCountRate = null
        h.advance(30_000)
        assertThat(h.state.link.state).isEqualTo(LinkState.CONNECTED)
        assertThat(h.state.alarms.level).isEqualTo(AlarmLevel.NONE)
        assertThat(h.state.link.readingStale).isFalse()
        assertThat(h.watch.frames.last().link).isEqualTo(LinkState.CONNECTED)
    }

    // ---- #2 NaN dose -------------------------------------------------------------------------------

    /** An active dose-rate WARNING, then the dose channel turns NaN: the alarm holds, nothing says "back to normal". */
    @Test
    fun unknownDoseRateDoesNotClearAnActiveDoseAlarm() = runTest {
        val h = H(this)
        h.field.cps = 1_500.0 // ≈ 19 µSv/h on an RC-110
        h.start()
        h.advance(15_000)
        assertThat(h.state.alarms.of(AlarmKind.DOSE_RATE)?.level).isAtLeast(AlarmLevel.WARNING)
        val levelBefore = h.state.alarms.level
        h.audio.alerts.clear()
        val watchAlarmsBefore = h.watch.alarms.size

        h.sim.faultDoseRate = Double.NaN
        h.advance(30_000)
        val r = h.state.reading!!
        assertThat(r.doseRateMicroSvH.isNaN()).isTrue()
        assertThat(r.smoothedDoseRateMicroSvH.isNaN()).isTrue()
        assertThat(r.cps).isGreaterThan(1_000.0)
        assertThat(h.state.alarms.of(AlarmKind.DOSE_RATE)?.level).isAtLeast(AlarmLevel.WARNING)
        assertThat(h.state.alarms.level).isEqualTo(levelBefore)
        assertThat(h.audio.alerts.map { it.kind }).doesNotContain(AlertKind.BACK_TO_NORMAL)
        assertThat(h.watch.alarms.drop(watchAlarmsBefore).map { it.level }).doesNotContain(AlarmLevel.NONE)
        // Unknown, not 0: the watch shows "–" and periodic speech has no dose to voice.
        assertThat(h.watch.frames.last().doseRateMicroSvH.isNaN()).isTrue()
        assertThat(h.audio.readings.last().doseRateMicroSvH).isNull()
        // The session dose integral skips unknown intervals instead of going NaN.
        assertThat(h.state.sessionDoseMicroSv.isFinite()).isTrue()
        assertThat(h.state.history.last().doseRateMicroSvH.isNaN()).isTrue()

        // A find marked now does not take NaN (→ 0) as its peak.
        h.sim.faultDoseRate = null
        h.advance(3_000)
        val id = h.engine.markFind(null)
        assertThat(id).isNotNull()
        assertThat(h.store.finds.last().peakDoseRate).isGreaterThan(1.0)
    }

    // ---- #6 bulk commands and the watchdog -----------------------------------------------------------

    /** A bulk read that hangs may hold off the no-data watchdog for ≈ 10 s, not 35 s. */
    @Test
    fun hungBulkReadPausesTheWatchdogForAtMostTenSeconds() = runTest {
        val h = H(this)
        h.start()
        h.advance(10_000)
        h.transport.replyDelayMs = 60_000
        val read = async { h.engine.readSpectrum() }
        // 10 s excluded + 5 s warning = 15 s (+ a poll / tick of slack).
        h.advance(17_000)
        assertThat(h.state.alarms.of(AlarmKind.CONNECTION)?.level).isAtLeast(AlarmLevel.WARNING)
        h.transport.replyDelayMs = 0
        read.cancel()
    }
}
