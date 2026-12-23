package app.fieldtick.audiopulse

import app.fieldtick.audio.synth.ClickShape
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Random

/**
 * Our own ticks played on the phone speaker and heard by the microphone: a closed loop. Each counted
 * pulse makes the app play one tick at a random time within the next interval (exact-count mode);
 * the tick reaches the microphone a route latency later.
 */
class FeedbackTest {
    private val fs = 48_000

    private class Loop(val fs: Int, val config: AudioPulseConfig, val tickSound: PulseShape, val tickAmplitude: Double, val reportTicks: Boolean, trueCps: Double) {
        val signal = SyntheticSignal(fs, 77, Codec(noiseRms = 5e-4, couplingHz = 80.0))
        val train = signal.add(PulseTrain(trueCps, RingingClick(3_200.0, 0.6e-3), amplitude = 0.15, amplitudeJitter = 0.1))
        val run = Run(fs, config, signal)
        private val rnd = Random(3)
        private var seen = 0
        val latencyS = 0.150

        init {
            run.afterBlock = { p ->
                while (seen < run.intervals.size) {
                    val iv = run.intervals[seen++]
                    val end = (iv.startFrame + iv.frames).toDouble() / fs
                    repeat(iv.counts.toInt()) {
                        val at = end + rnd.nextDouble() * iv.durationS // engine spreads ticks over the next interval
                        if (reportTicks) p.onOwnTick((at * fs).toLong())
                        signal.schedule(at + latencyS, tickSound, tickAmplitude)
                    }
                }
            }
        }
    }

    /** The app's tick as the microphone hears it: the Ricker click through a small speaker's resonance. */
    private val tickThroughSpeaker = RingingClick(2_600.0, 0.5e-3)

    @Test
    fun ownTicksRunAwayWithoutTheGuardAndAreBlankedWithIt() {
        val cfg = AudioPulseConfig.defaults(InputMode.ACOUSTIC)
        val trueCps = 1.0
        val open = Loop(fs, cfg, tickThroughSpeaker, 0.2, reportTicks = false, trueCps).also { it.run.seconds(90.0) }
        val guarded = Loop(fs, cfg, tickThroughSpeaker, 0.2, reportTicks = true, trueCps).also { it.run.seconds(90.0) }

        fun lateRate(l: Loop): Double {
            val late = l.run.intervals.drop(30)
            val live = late.sumOf { it.liveFrames }.toDouble() / fs
            return late.sumOf { it.counts } / live
        }
        val openRate = lateRate(open)
        val guardedRate = lateRate(guarded)
        val truth = guarded.train.events / guarded.signal.timeS
        val late = guarded.run.intervals.drop(30)
        println("feedback: true=%.2f cps, ticks unreported=%.2f cps, guard=%.2f cps, lag=%.0f ms, echoes rejected=%d, suspected=%s"
            .format(truth, openRate, guardedRate, late.last().feedbackLagMs, guarded.run.rejects(RejectReason.OWN_TICK), late.all { it.feedbackSuspected }))
        assertThat(openRate).isGreaterThan(3 * truth) // the loop inflates the rate many times
        assertThat(late.all { it.feedbackSuspected }).isTrue()
        assertThat(late.last().feedbackLagMs).isWithin(5.0).of(open.latencyS * 1000)
        val counts = late.sumOf { it.counts }
        assertThat(kotlin.math.abs(pct(guardedRate, truth))).isLessThan(300.0 / kotlin.math.sqrt(counts.toDouble()) + 5)
    }

    @Test
    fun rawRickerTickRejectedByShapeIsNotRelieOn() {
        // For the record only: the bare Ricker tick (no speaker resonance) happens to fail the tonality
        // test, but a real speaker rings, so the guard and the mute rule are what protect the count.
        val ricker = ClickShape(fs, 2_600.0).samples
        val cfg = AudioPulseConfig.defaults(InputMode.ACOUSTIC)
        val s = SyntheticSignal(fs, 5, Codec(noiseRms = 5e-4, couplingHz = 80.0))
        s.add(PulseTrain(2.0, SampledShape(ricker, fs), amplitude = 0.2))
        val run = Run(fs, cfg, s).seconds(30.0)
        println("bare Ricker ticks at 2 cps: counted=${run.counts} notAClick=${run.rejects(RejectReason.NOT_A_CLICK)}")
    }

    @Test
    fun rulesMuteTicksOnTheSpeakerInAcousticMode() {
        assertThat(FeedbackRules.decide(InputMode.ACOUSTIC, TickOutputRoute.PHONE_SPEAKER, inputIsBuiltInMic = true)).isEqualTo(FeedbackAction.MUTE_TICKS)
        assertThat(FeedbackRules.decide(InputMode.WIRED_PULSES, TickOutputRoute.PHONE_SPEAKER, inputIsBuiltInMic = false)).isEqualTo(FeedbackAction.OK)
        assertThat(FeedbackRules.decide(InputMode.WIRED_PULSES, TickOutputRoute.WIRED_SAME_ADAPTER, inputIsBuiltInMic = false)).isEqualTo(FeedbackAction.WARN)
        assertThat(FeedbackRules.decide(InputMode.ACOUSTIC, TickOutputRoute.OTHER_DEVICE, inputIsBuiltInMic = true)).isEqualTo(FeedbackAction.OK)
        assertThat(FeedbackRules.decide(InputMode.ACOUSTIC, TickOutputRoute.NONE, inputIsBuiltInMic = true)).isEqualTo(FeedbackAction.OK)
    }

    @Test
    fun guardStaysQuietWithoutEchoes() {
        val g = FeedbackGuard(fs)
        val rnd = Random(1)
        var t = 0L
        repeat(2_000) {
            t += (rnd.nextDouble() * fs).toLong()
            g.onOwnTick(t)
            g.observe(t + (rnd.nextDouble() * fs * 0.4).toLong()) // unrelated pulses
            if (it % 50 == 0) g.evaluate(t)
        }
        g.evaluate(t)
        assertThat(g.suspected).isFalse()
    }
}
