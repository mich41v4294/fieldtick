package app.fieldtick.engine

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.alarms.AlarmKind
import app.fieldtick.audio.AlertKind
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AppSettings
import app.fieldtick.model.Clock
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

    private inner class H(
        val ts: TestScope,
        settings: AppSettings = AppSettings(),
        texts: EngineTexts = EnglishEngineTexts,
        tuning: EngineTuning = EngineTuning(),
    ) {
        val clock = object : Clock {
            override fun elapsedMs() = 5_000_000L + ts.testScheduler.currentTime
            override fun nowMs() = 1_766_000_000_000L + ts.testScheduler.currentTime
        }
        val field = Field()
        val sim = SimulatedRadiacode(field, clockMs = { clock.nowMs() }, random = Random(7))
        val transport = PausableTransport(sim)
        val session = DeviceSession(
            ApplicationProvider.getApplicationContext(), ts.backgroundScope, clock,
            drivers = testDrivers(), simulatorTransport = { transport }, captureDir = { null },
        )
        val store = FakeStore(settings)
        val audio = FakeAudio()
        val watch = FakeWatch { clock.elapsedMs() }
        val notifier = FakeNotifier()
        val dispatcher = StandardTestDispatcher(ts.testScheduler)
        val engine = SurveyEngine(
            session, store, audio, watch, notifier, FakeLocation(), FakeBattery(), clock, ts.backgroundScope,
            dispatcher = dispatcher, computeDispatcher = dispatcher, texts = texts, tuning = tuning,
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

    /** An exception after the freshness stamp (here: the audio path) must not freeze the value shown as live. */
    @Test
    fun failingAudioDoesNotFreezeTheDisplayedReading() = runTest {
        val h = H(this)
        h.start()
        h.advance(5_000)
        h.audio.failReadings = true
        val before = h.state.reading!!.elapsedMs
        h.advance(10_000)
        assertThat(h.state.reading!!.elapsedMs).isGreaterThan(before + 8_000)
        assertThat(h.state.link.readingStale).isFalse()
        assertThat(h.watch.frames.last().link).isEqualTo(LinkState.CONNECTED)
        assertThat(h.state.log.any { "audio reading failed" in it }).isTrue()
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

    // ---- #3 audio silently off -------------------------------------------------------------------------

    private fun H.audioNotices() = watch.alarms.filter { it.level == AlarmLevel.NOTICE && it.text == EnglishEngineTexts.audioOffNotice() }

    /** Unattended (background) start: audio can't start, so the watch is told once, and the notification lists it. */
    @Test
    fun backgroundStartWithoutAudioBuzzesTheWatchOnce() = runTest {
        val h = H(this)
        h.start(userVisible = false)
        h.advance(5_000)
        assertThat(h.audioNotices()).isEmpty() // grace: not before 8 s
        h.advance(5_000)
        assertThat(h.audioNotices()).hasSize(1)
        assertThat(h.state.health.audio).isEqualTo(AudioProblem.BLOCKED_IN_BACKGROUND)
        h.advance(60_000)
        assertThat(h.audioNotices()).hasSize(1) // once per episode
        h.engine.enableAudio()
        h.advance(2_000)
        assertThat(h.state.health.audio).isNull()
    }

    /** The audio output died (render thread gave up) or TTS failed while the survey runs. */
    @Test
    fun deadAudioOutputOrFailedSpeechIsReported() = runTest {
        val h = H(this)
        h.start()
        h.advance(10_000)
        assertThat(h.state.health.audio).isNull()
        assertThat(h.audioNotices()).isEmpty()

        h.audio.status.value = h.audio.status.value.copy(running = false)
        h.advance(10_000)
        assertThat(h.state.health.audio).isEqualTo(AudioProblem.OUTPUT_DEAD)
        assertThat(h.audioNotices()).hasSize(1)

        // Recovered, then a new episode (speech engine failed): told again.
        h.audio.status.value = h.audio.status.value.copy(running = true)
        h.advance(2_000)
        assertThat(h.state.health.audio).isNull()
        h.audio.status.value = h.audio.status.value.copy(ttsFailed = true)
        h.advance(10_000)
        assertThat(h.state.health.audio).isEqualTo(AudioProblem.SPEECH_FAILED)
        assertThat(h.audioNotices()).hasSize(2)
    }

    /**
     * The announcer clears `failed` while it re-binds the engine and sets it again when that fails: the flag
     * flaps every few seconds. Not ready across the whole grace (after a failure) is one SPEECH_FAILED episode.
     */
    @Test
    fun flappingSpeechFailureAcrossRebindsIsReportedOnce() = runTest {
        val h = H(this)
        h.start()
        h.audio.status.value = h.audio.status.value.copy(ttsReady = true)
        h.advance(5_000)
        assertThat(h.state.health.audio).isNull()
        repeat(6) {
            h.audio.status.value = h.audio.status.value.copy(ttsReady = false, ttsFailed = true)
            h.advance(1_500)
            h.audio.status.value = h.audio.status.value.copy(ttsFailed = false) // re-binding
            h.advance(1_500)
        }
        assertThat(h.state.health.audio).isEqualTo(AudioProblem.SPEECH_FAILED)
        assertThat(h.audioNotices()).hasSize(1)
        // Ready again: the episode is over.
        h.audio.status.value = h.audio.status.value.copy(ttsReady = true, ttsFailed = false)
        h.advance(2_000)
        assertThat(h.state.health.audio).isNull()
    }

    /** Speech that was never bound (off, or still initialising) and never failed is not an audio problem. */
    @Test
    fun speechNotYetReadyWithoutAFailureIsNotReported() = runTest {
        val h = H(this)
        h.start()
        h.audio.status.value = h.audio.status.value.copy(ttsReady = false, ttsFailed = false)
        h.advance(30_000)
        assertThat(h.state.health.audio).isNull()
        assertThat(h.audioNotices()).isEmpty()
    }

    /** "Audio off – open FieldTick" must lead somewhere: opening the app restarts a dead output. */
    @Test
    fun enablingAudioRestartsADeadOutput() = runTest {
        val h = H(this)
        h.start()
        h.advance(5_000)
        assertThat(h.audio.started).isEqualTo(1)
        h.engine.enableAudio()
        h.advance(100)
        assertThat(h.audio.started).isEqualTo(1) // healthy: nothing to do
        h.audio.status.value = h.audio.status.value.copy(running = false)
        h.advance(10_000)
        assertThat(h.state.health.audio).isEqualTo(AudioProblem.OUTPUT_DEAD)
        h.engine.enableAudio()
        h.advance(2_000)
        assertThat(h.audio.stopped).isEqualTo(1)
        assertThat(h.audio.started).isEqualTo(2)
        assertThat(h.state.health.audio).isNull()
    }

    /** A NOTICE message would replace a WARNING slot on the watch: the audio notice waits until it's over. */
    @Test
    fun audioNoticeWaitsWhileAWarningIsActive() = runTest {
        val h = H(this)
        h.field.cps = 1_500.0
        h.start()
        h.advance(15_000)
        assertThat(h.state.alarms.level).isAtLeast(AlarmLevel.WARNING)
        h.audio.status.value = h.audio.status.value.copy(running = false)
        h.advance(30_000)
        assertThat(h.state.health.audio).isEqualTo(AudioProblem.OUTPUT_DEAD)
        assertThat(h.audioNotices()).isEmpty()

        h.field.cps = 20.0
        h.advance(120_000)
        assertThat(h.state.alarms.level).isLessThan(AlarmLevel.WARNING)
        assertThat(h.audioNotices()).hasSize(1)
        // It went out after the watch was told the WARNING ended (in order, through the same queue).
        val last = h.watch.alarms.indexOfLast { it.level == AlarmLevel.NONE || it.level >= AlarmLevel.WARNING }
        assertThat(h.watch.alarms.indexOf(h.audioNotices().single())).isGreaterThan(last)
    }

    // ---- #4 watch not connected / guard not armed ----------------------------------------------------------

    private fun H.watchAlerts() = audio.alerts.map { it.kind }.filter { it.name.startsWith("WATCH_") }

    @Test
    fun expectedWatchThatStopsReceivingIsAnnouncedOnceAndWhenBack() = runTest {
        val h = H(this)
        h.watch.watchExpected = true
        h.watch.openResult = true
        h.start()
        h.advance(40_000)
        assertThat(h.watchAlerts()).isEmpty()
        assertThat(h.state.health.watch).isNull()

        h.watch.reachable = false
        h.advance(25_000)
        assertThat(h.watchAlerts()).isEmpty() // within 30 s
        h.advance(7_000)
        assertThat(h.watchAlerts()).containsExactly(AlertKind.WATCH_LOST)
        assertThat(h.state.health.watch).isEqualTo(WatchProblem.NOT_CONNECTED)
        h.advance(120_000)
        assertThat(h.watchAlerts()).containsExactly(AlertKind.WATCH_LOST) // once

        h.watch.reachable = true
        h.advance(2_000)
        assertThat(h.watchAlerts()).containsExactly(AlertKind.WATCH_LOST, AlertKind.WATCH_RESTORED).inOrder()
        assertThat(h.state.health.watch).isNull()
    }

    @Test
    fun watchGuardThatDidNotArmIsAnnounced() = runTest {
        val h = H(this)
        h.watch.watchExpected = true
        h.watch.openResult = false
        h.watch.guard = false
        h.start()
        h.advance(32_000)
        assertThat(h.watch.openCalls).isEqualTo(1)
        assertThat(h.watchAlerts()).containsExactly(AlertKind.WATCH_GUARD_OFF)
        assertThat(h.state.health.watch).isEqualTo(WatchProblem.GUARD_NOT_ARMED)
        // The wearer opened the app on the watch: the guard reports RUNNING.
        h.watch.guard = true
        h.advance(2_000)
        assertThat(h.watchAlerts()).containsExactly(AlertKind.WATCH_GUARD_OFF, AlertKind.WATCH_RESTORED).inOrder()
        assertThat(h.state.health.watch).isNull()
    }

    /** Someone who never used a watch with FieldTick isn't nagged. */
    @Test
    fun noWatchExpectedNoAnnouncement() = runTest {
        val h = H(this)
        h.watch.reachable = false
        h.start()
        h.advance(120_000)
        assertThat(h.watchAlerts()).isEmpty()
        assertThat(h.state.health.watch).isNull()
    }

    @Test
    fun watchAppAbsenceDoesNotSuppressPhoneAlarm() = runTest {
        val h = H(this)
        h.watch.appPresent = false
        h.start()
        h.advance(5_000)
        h.transport.unplugged = true
        h.advance(17_000)
        val shown = h.notifier.current!!
        assertThat(shown.level).isEqualTo(AlarmLevel.CONNECTION_LOST)
        assertThat(shown.localOnly).isFalse()
        assertThat(shown.alert).isTrue()
    }

    @Test
    fun connectedWithoutFirstReadingIsNoDataOnPhoneAndWatch() = runTest {
        // Relay before the simulator's first sample (at 1,000 ms), so both outputs are checked in the
        // actual pre-sample state rather than after a reading has arrived.
        val h = H(this, tuning = EngineTuning(watchRelayMs = 100))
        h.start()
        h.advance(100)
        assertThat(h.state.reading).isNull()
        assertThat(h.state.link.state).isEqualTo(LinkState.NO_DATA)
        h.ts.runCurrent() // drain the ordered watch queue without advancing to the first sample
        assertThat(h.watch.frames.last().link).isEqualTo(LinkState.NO_DATA)
    }

    @Test
    fun targetSwitchSendsOrderedEpochTaggedFinalFrame() = runTest {
        val h = H(this)
        h.start()
        h.advance(5_000)
        h.transport.unplugged = true
        h.advance(17_000)
        assertThat(h.watch.alarms.last().level).isEqualTo(AlarmLevel.CONNECTION_LOST)
        val oldEpoch = h.watch.frames.last().surveyEpoch!!
        h.transport.unplugged = false

        h.engine.startSurvey(Target.DriverSimulator("simulator"), userVisible = true)
        h.advance(5_000)

        val finalIndex = h.watch.events.indexOfLast { it == "live:DISCONNECTED" }
        val alarmIndex = h.watch.events.indexOfLast { it.startsWith("alarm:") }
        assertThat(finalIndex).isGreaterThan(alarmIndex)
        assertThat(h.watch.frames.last().surveyEpoch).isGreaterThan(oldEpoch)
        assertThat(h.watch.finals).isNotEmpty()
    }

    @Test
    fun newSurveyClearsDeviceAndSpectrumState() = runTest {
        val h = H(this)
        h.start()
        h.advance(30_000)
        assertThat(h.engine.readSpectrum().isSuccess).isTrue()
        assertThat(h.state.device).isNotNull()
        assertThat(h.state.spectrum.latest).isNotNull()
        h.transport.unplugged = true

        h.engine.startSurvey(Target.DriverSimulator("simulator"), userVisible = true)
        h.advance(100)

        assertThat(h.state.device).isNull()
        assertThat(h.state.spectrum.latest).isNull()
    }

    @Test
    fun findSummaryCarriesPrivacyFlag() = runTest {
        val settings = AppSettings(sharing = AppSettings().sharing.copy(privateByDefault = true))
        val h = H(this, settings)
        h.start()
        h.advance(5_000)
        h.engine.markFind()
        assertThat(h.store.finds.single().isPrivate).isTrue()
        assertThat(h.state.finds.last?.isPrivate).isTrue()
    }
}
