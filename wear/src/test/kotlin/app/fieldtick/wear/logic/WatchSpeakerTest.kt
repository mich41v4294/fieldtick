package app.fieldtick.wear.logic

import app.fieldtick.audio.speech.PhraseBuilder
import app.fieldtick.audio.speech.SpeechLanguage
import app.fieldtick.audio.synth.Earcon
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState
import app.fieldtick.model.WatchSpeakerMode
import app.fieldtick.model.WatchSpeakerMode.ALARMS
import app.fieldtick.model.WatchSpeakerMode.ALARMS_AND_READINGS
import app.fieldtick.model.WatchSpeakerMode.EVERYTHING
import app.fieldtick.model.WatchSpeakerMode.OFF
import app.fieldtick.wearbridge.LiveFrame
import app.fieldtick.wearbridge.WatchSettingsMessage
import com.google.common.truth.Truth.assertThat
import kotlin.random.Random
import org.junit.Test

class WatchSpeakerRulesTest {
    private fun env(mode: WatchSpeakerMode, headset: Boolean? = false, live: Boolean = true) =
        SpeakerEnv(mode, phoneAudioOnHeadset = headset, sessionLive = live)

    @Test
    fun modesMapToWhatPlays() {
        assertThat(WatchSpeakerRules.soundsAlarms(env(OFF))).isFalse()
        for (m in listOf(ALARMS, ALARMS_AND_READINGS, EVERYTHING)) assertThat(WatchSpeakerRules.soundsAlarms(env(m))).isTrue()
        assertThat(WatchSpeakerRules.speaksReadings(env(ALARMS), ttsReady = true)).isFalse()
        assertThat(WatchSpeakerRules.speaksReadings(env(ALARMS_AND_READINGS), ttsReady = true)).isTrue()
        assertThat(WatchSpeakerRules.playsTicks(env(ALARMS_AND_READINGS))).isFalse()
        assertThat(WatchSpeakerRules.playsTicks(env(EVERYTHING))).isTrue()
        assertThat(WatchSpeakerRules.speaksReadings(env(EVERYTHING), ttsReady = true)).isTrue()
    }

    @Test
    fun phoneInEarbudsCapsTheWatchAtAlarms() {
        // Avoid double audio: the user already hears readings/ticks in the ears.
        assertThat(WatchSpeakerRules.effectiveMode(EVERYTHING, phoneAudioOnHeadset = true)).isEqualTo(ALARMS)
        assertThat(WatchSpeakerRules.playsTicks(env(EVERYTHING, headset = true))).isFalse()
        assertThat(WatchSpeakerRules.speaksReadings(env(ALARMS_AND_READINGS, headset = true), ttsReady = true)).isFalse()
        assertThat(WatchSpeakerRules.soundsAlarms(env(EVERYTHING, headset = true))).isTrue()
        // Unknown (older phone): the watch's own choice stands.
        assertThat(WatchSpeakerRules.effectiveMode(EVERYTHING, phoneAudioOnHeadset = null)).isEqualTo(EVERYTHING)
        assertThat(WatchSpeakerRules.effectiveMode(OFF, phoneAudioOnHeadset = true)).isEqualTo(OFF)
    }

    @Test
    fun noVoiceMeansEarconsOnly() {
        assertThat(WatchSpeakerRules.speaksReadings(env(EVERYTHING), ttsReady = false)).isFalse()
        assertThat(WatchSpeakerRules.soundsAlarms(env(EVERYTHING))).isTrue()
        assertThat(WatchSpeakerRules.playsTicks(env(EVERYTHING))).isTrue()
    }

    @Test
    fun ticksAndReadingsOnlyDuringALiveSurvey() {
        assertThat(WatchSpeakerRules.playsTicks(env(EVERYTHING, live = false))).isFalse()
        assertThat(WatchSpeakerRules.speaksReadings(env(EVERYTHING, live = false), ttsReady = true)).isFalse()
        // The phone-silent alarm happens exactly when the session is not live: alarms don't depend on it.
        assertThat(WatchSpeakerRules.soundsAlarms(env(ALARMS, live = false))).isTrue()
        assertThat(WatchSpeakerRules.sessionLive(true, LinkState.CONNECTED, Freshness.LIVE)).isTrue()
        assertThat(WatchSpeakerRules.sessionLive(false, LinkState.CONNECTED, Freshness.LIVE)).isFalse()
        assertThat(WatchSpeakerRules.sessionLive(true, LinkState.RECONNECTING, Freshness.DETECTOR_OFFLINE)).isFalse()
        assertThat(WatchSpeakerRules.sessionLive(true, LinkState.CONNECTED, Freshness.LAGGING)).isFalse()
    }

    @Test
    fun watchSettingsAreRespected() {
        val quiet = env(EVERYTHING).copy(quiet = true)
        assertThat(WatchSpeakerRules.playsTicks(quiet)).isFalse()
        assertThat(WatchSpeakerRules.speaksReadings(quiet, ttsReady = true)).isFalse()
        assertThat(WatchSpeakerRules.soundsAlarms(quiet)).isTrue() // USAGE_ALARM; the system's DND policy decides
        val theater = env(EVERYTHING).copy(theater = true)
        assertThat(WatchSpeakerRules.soundsAlarms(theater)).isFalse()
        assertThat(WatchSpeakerRules.playsTicks(theater)).isFalse()
        val muted = env(EVERYTHING).copy(phoneMuted = true)
        assertThat(WatchSpeakerRules.playsTicks(muted)).isFalse()
        // The phone's mute silences the watch completely (readings and alarms too); see WatchSoundProfileTest.
        assertThat(WatchSpeakerRules.speaksReadings(muted, ttsReady = true)).isFalse()
        assertThat(WatchSpeakerRules.soundsAlarms(muted)).isFalse()
        val noSpeaker = env(EVERYTHING).copy(hasOutput = false)
        assertThat(WatchSpeakerRules.soundsAlarms(noSpeaker)).isFalse()
        assertThat(WatchSpeakerRules.playsTicks(noSpeaker)).isFalse()
    }

    @Test
    fun phoneModeMergesLastWriterWins() {
        val msg = WatchSettingsMessage(EVERYTHING, speakerChangedAtMs = 2_000)
        assertThat(WatchSpeakerRules.mergePhoneMode(localChangedAtMs = 1_000, msg = msg)).isEqualTo(EVERYTHING to 2_000L)
        // Changed on the wrist after the phone: the phone's (re-sent) older value doesn't undo it.
        assertThat(WatchSpeakerRules.mergePhoneMode(localChangedAtMs = 3_000, msg = msg)).isNull()
        assertThat(WatchSpeakerRules.mergePhoneMode(localChangedAtMs = 2_000, msg = msg)).isNull()
        // Never changed on the phone / unknown mode: keep the watch's.
        assertThat(WatchSpeakerRules.mergePhoneMode(0, WatchSettingsMessage(ALARMS, 0))).isNull()
        assertThat(WatchSpeakerRules.mergePhoneMode(0, WatchSettingsMessage(null, 5_000))).isNull()
    }

    @Test
    fun toggleCycles() {
        assertThat(generateSequence(OFF) { WatchSpeakerRules.next(it) }.take(5).toList())
            .containsExactly(OFF, ALARMS, ALARMS_AND_READINGS, EVERYTHING, OFF).inOrder()
    }
}

class WatchSonifierTest {
    private val rate = 16_000

    private fun frame(cps: Float, link: LinkState = LinkState.CONNECTED, sigma: Float = Float.NaN) = LiveFrame(
        timestampMs = 0, doseRateMicroSvH = cps / 77f, cps = cps, cpsErrPct = 5f, backgroundRatio = 1f, link = link,
        alarm = AlarmLevel.NONE, deviceBatteryPct = 80, muted = false, sigma = sigma,
    )

    /**
     * Simulates [seconds] of rendering with 1 Hz frames arriving at the given phase. [frameFor] gives the frame
     * delivered at second n (null = none that second). Returns ticks per second.
     */
    private fun run(seconds: Int, seed: Int = 1, frameFor: (Int) -> LiveFrame?): List<Long> {
        val s = WatchSonifier(rate, Random(seed))
        val block = rate / 50
        val buf = FloatArray(block)
        var latest: LiveFrame? = null
        var latestAt = 0L
        val perSecond = ArrayList<Long>()
        var t = 0L // ms
        for (sec in 0 until seconds) {
            frameFor(sec)?.let { latest = it; latestAt = t }
            val before = s.synth.ticksEmitted
            repeat(50) {
                s.render(buf, block) { latest to (t - latestAt) }
                t += 20
            }
            perSecond += s.synth.ticksEmitted - before
        }
        return perSecond
    }

    @Test
    fun ticksFollowTheFrameRate() {
        val ticks = run(60) { frame(10f) }.sum()
        // Poisson, 600 expected; ±5 σ.
        assertThat(ticks).isIn(478L..722L)
    }

    @Test
    fun highRatesAreDividedToAReadableTickRate() {
        val s = run(30) { frame(400f) }
        val steady = s.drop(5)
        assertThat(steady.average()).isAtMost(25.0)
        assertThat(steady.average()).isAtLeast(8.0)
    }

    @Test
    fun aLateFrameDoesNotStutter() {
        // Data Layer jitter: a frame every 3 s still ticks continuously (frames count for 3.5 s).
        val s = run(30) { sec -> if (sec % 3 == 0) frame(20f) else null }
        assertThat(s.drop(1).count { it == 0L }).isAtMost(1)
    }

    @Test
    fun silenceWhenFramesStopOrTheDetectorIsOffline() {
        val stale = run(20) { sec -> if (sec < 5) frame(30f) else null }
        assertThat(stale.drop(10).sum()).isEqualTo(0L)
        val offline = run(10) { frame(30f, link = LinkState.RECONNECTING) }
        assertThat(offline.sum()).isEqualTo(0L)
    }

    @Test
    fun feedMapsSigmaToIntensityAndRejectsGarbage() {
        assertThat(WatchTickFeed.input(frame(10f, sigma = 8f), 100).intensity).isGreaterThan(0.25)
        assertThat(WatchTickFeed.input(frame(Float.NaN), 100)).isEqualTo(TickInput(0.0, 0.0))
        assertThat(WatchTickFeed.input(frame(10f), 4_000)).isEqualTo(TickInput.SILENT)
        assertThat(WatchTickFeed.input(null, 0)).isEqualTo(TickInput.SILENT)
    }
}

class WatchAlarmSoundTest {
    private val ev = { level: AlarmLevel, local: Boolean -> AlarmEffect.Record(AlarmEvent(level, "", 0L, local)) }

    @Test
    fun aBuzzPlaysAndSpeaksTheLevel() {
        val fx = listOf(ev(AlarmLevel.WARNING, false), AlarmEffect.Buzz(AlarmLevel.WARNING), AlarmEffect.ShowSerious(AlarmSlot(AlarmLevel.WARNING, "", 0, 0), false))
        assertThat(WatchAlarmSound.decide(fx)).isEqualTo(AlarmSound.Play(AlarmLevel.WARNING, local = false))
    }

    @Test
    fun theWatchsOwnAlarmIsMarkedLocal() {
        val r = AlarmMachine.onPhoneLost(AlarmState(), "No data from phone", 0, 0)
        assertThat(WatchAlarmSound.decide(r.effects)).isEqualTo(AlarmSound.Play(AlarmLevel.CONNECTION_LOST, local = true))
        val back = AlarmMachine.onPhoneBack(r.state, "Phone back", 0)
        assertThat(WatchAlarmSound.decide(back.effects)).isEqualTo(AlarmSound.Play(AlarmLevel.NONE, local = true))
    }

    @Test
    fun backToNormalAndAcknowledge() {
        val raised = AlarmMachine.onPhoneMessage(AlarmState(), AlarmLevel.DANGER, "x", 0, 0)
        val acked = AlarmMachine.onAck(raised.state, nowElapsed = 0)
        assertThat(WatchAlarmSound.decide(acked.effects)).isEqualTo(AlarmSound.Stop)
        val cleared = AlarmMachine.onPhoneMessage(raised.state, AlarmLevel.NONE, "ok", 0, 20_000)
        assertThat(WatchAlarmSound.decide(cleared.effects)).isEqualTo(AlarmSound.Play(AlarmLevel.NONE, local = false))
    }

    @Test
    fun aNoticeAfterASeriousAlarmPlaysTheNotice() {
        // StopVibration (old alarm) and Buzz(NOTICE) in one batch: the notice must sound, not be silenced.
        val raised = AlarmMachine.onPhoneMessage(AlarmState(), AlarmLevel.WARNING, "x", 0, 0)
        val notice = AlarmMachine.onPhoneMessage(raised.state, AlarmLevel.NOTICE, "n", 0, 20_000)
        assertThat(WatchAlarmSound.decide(notice.effects)).isEqualTo(AlarmSound.Play(AlarmLevel.NOTICE, local = false))
    }

    @Test
    fun nothingNewIsSilent() {
        assertThat(WatchAlarmSound.decide(emptyList())).isEqualTo(AlarmSound.None)
        assertThat(WatchAlarmSound.decide(listOf(AlarmEffect.CancelNotice))).isEqualTo(AlarmSound.None)
    }
}

class WatchPhrasesTest {
    @Test
    fun phrasesAreBuiltInTheVoicesLanguage() {
        val en = PhraseBuilder(SpeechLanguage.EN)
        assertThat(WatchPhrases.alarm(AlarmLevel.WARNING, false, 2.5, en)!!.lowercase()).contains("warning")
        assertThat(WatchPhrases.alarm(AlarmLevel.NONE, false, 0.1, en)!!.lowercase()).contains("back to normal")
        assertThat(WatchPhrases.alarm(AlarmLevel.CONNECTION_LOST, false, null, en)!!.lowercase()).contains("connection lost")
        val cs = PhraseBuilder(SpeechLanguage.CS)
        assertThat(WatchPhrases.alarm(AlarmLevel.NONE, false, null, cs)).contains("Opět v normě")
        // Local alarms come from the watch's string resources.
        assertThat(WatchPhrases.alarm(AlarmLevel.CONNECTION_LOST, true, null, en)).isNull()
        // Garbage dose values are left out rather than spoken.
        assertThat(WatchPhrases.alarm(AlarmLevel.NOTICE, false, Double.NaN, en)).doesNotContain("NaN")
    }

    @Test
    fun earcons() {
        assertThat(WatchPhrases.earcon(AlarmLevel.DANGER, false)).isEqualTo(Earcon.DANGER)
        assertThat(WatchPhrases.earcon(AlarmLevel.NONE, true)).isEqualTo(Earcon.CONNECTION_RESTORED)
        assertThat(WatchPhrases.earcon(AlarmLevel.NONE, false)).isEqualTo(Earcon.BACK_TO_NORMAL)
        assertThat(WatchPhrases.earcon(AlarmLevel.CONNECTION_LOST, true)).isEqualTo(Earcon.CONNECTION_LOST)
    }
}
