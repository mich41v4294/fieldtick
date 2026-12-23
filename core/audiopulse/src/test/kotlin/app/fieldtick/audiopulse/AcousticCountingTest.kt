package app.fieldtick.audiopulse

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * Acoustic pickup: the phone microphone listens to a counter's speaker. Count accuracy for short
 * speaker clicks and 10 ms piezo beeps, and false counts from speech and wind, with and without the
 * impulsiveness check.
 */
class AcousticCountingTest {
    private val fs = 48_000
    private val acoustic = AudioPulseConfig.defaults(InputMode.ACOUSTIC)
    private val room = Codec(noiseRms = 5e-4, couplingHz = 80.0)

    private fun clicks(rate: Double, shape: PulseShape, seed: Long, amplitude: Double = 0.15): Pair<SyntheticSignal, PulseTrain> {
        val s = SyntheticSignal(fs, seed, room)
        // A reflection 2.5 ms later at −10 dB (a desk or wall next to the counter).
        val t = s.add(PulseTrain(rate, shape, amplitude = amplitude, amplitudeJitter = 0.1, sourceDeadTimeS = 190e-6, echoes = listOf(2.5e-3 to 0.3)))
        return s to t
    }

    @Test
    fun clickAndBeepCountAccuracy() {
        println("shape        rate_cps  emitted  counted  corrected_err%")
        for ((name, shape) in listOf("click" to RingingClick(3_200.0, 0.6e-3), "beep10ms" to BeepClick())) {
            for ((rate, secs) in listOf(0.5 to 240.0, 5.0 to 120.0, 15.0 to 60.0)) {
                val (s, train) = clicks(rate, shape, seed = rate.toLong() * 7 + name.length)
                val run = Run(fs, acoustic, s).seconds(secs)
                val trueRate = train.events / s.timeS
                val err = pct(run.correctedCps!!, trueRate)
                println("%-12s %8.1f %8d %8d %14.2f".format(name, rate, train.emitted, run.counts, err))
                if (rate <= 0.5) assertWithMessage("$name at $rate cps").that(run.counts.toDouble()).isWithin(train.emitted * 0.02 + 1).of(train.emitted.toDouble())
                val tol = 3 * DeadTime.relativeError(run.counts, run.counts / run.liveS, run.processor.deadTimeS, DeadTimeModel.LIVE_TIME) * 100 + 1.0
                assertWithMessage("$name corrected error at $rate cps").that(kotlin.math.abs(err)).isLessThan(tol)
            }
        }
    }

    private fun falseCounts(sound: EnvironmentSound, config: AudioPulseConfig, seconds: Double = 120.0): Run =
        Run(fs, config, SyntheticSignal(fs, 99, room).add(sound)).seconds(seconds)

    @Test
    fun speechAndWindFalseCounts() {
        val noCheck = acoustic.copy(impulsiveRatio = 0.0, minTonality = 0.0)
        println("interference         shape_checks  false_cpm  not_impulsive  not_click  too_long  clipped%")
        for ((name, make) in listOf<Pair<String, () -> EnvironmentSound>>(
            "speech 0.1" to { Speech(fs, 0.1) },
            "speech 0.3" to { Speech(fs, 0.3) },
            "wind 0.05" to { Wind(fs, 0.05) },
            "wind 0.3 (clips)" to { Wind(fs, 0.3) },
        )) {
            for ((label, cfg) in listOf("on" to acoustic, "off" to noCheck)) {
                val run = falseCounts(make(), cfg)
                val cpm = run.counts / run.durationS * 60
                val clipped = run.intervals.sumOf { it.level.clippedSamples }.toDouble() / run.intervals.sumOf { it.frames } * 100
                println("%-20s %13s %10.2f %14d %10d %9d %9.3f".format(name, label, cpm, run.rejects(RejectReason.NOT_IMPULSIVE), run.rejects(RejectReason.NOT_A_CLICK), run.rejects(RejectReason.TOO_LONG), clipped))
                if (label == "on" && name.startsWith("speech 0.1")) assertWithMessage("false counts from quiet speech").that(cpm).isLessThan(1.0)
                if (label == "on" && name.startsWith("wind 0.05")) assertWithMessage("false counts from light wind").that(cpm).isLessThan(1.0)
            }
        }
        // Loud wind clips the microphone: the interval must say so.
        val loud = falseCounts(Wind(fs, 0.3), acoustic, 20.0)
        assertThat(loud.intervals.any { it.saturated }).isTrue()
    }

    @Test
    fun clicksDuringSpeechAreStillCounted() {
        val (s, train) = clicks(2.0, RingingClick(3_200.0, 0.6e-3), seed = 5, amplitude = 0.3)
        s.add(Speech(fs, 0.08))
        val run = Run(fs, acoustic, s).seconds(120.0)
        val err = pct(run.correctedCps!!, train.events / s.timeS)
        val masked = run.intervals.map { it.maskedFraction }.average() * 100
        println("clicks during speech: emitted=${train.emitted} counted=${run.counts} masked=%.0f%% corrected_err=%.1f%% notImpulsive=${run.rejects(RejectReason.NOT_IMPULSIVE)}".format(masked, err))
        // Masked time is out of the live time, so the rate stays unbiased; only its statistics suffer.
        assertThat(masked).isGreaterThan(20.0)
        assertThat(kotlin.math.abs(err)).isLessThan(300.0 / kotlin.math.sqrt(run.counts.toDouble()))
    }
}
