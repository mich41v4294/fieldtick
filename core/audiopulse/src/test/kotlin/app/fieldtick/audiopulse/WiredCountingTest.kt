package app.fieldtick.audiopulse

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * Wired pulses (Geiger kit PULSE output into a mic/line input): count accuracy against the true event
 * rate, with dead-time correction, across four decades.
 */
class WiredCountingTest {
    private val fs = 48_000

    /** MightyOhm-like: 100 µs logic pulse, SBM-20 (dead time 190 µs), 20 Hz input coupling. */
    private fun geiger(rate: Double, seed: Long, sign: Int = 1, amplitude: Double = 0.3, codec: Codec = Codec(), width: Double = 100e-6): Pair<SyntheticSignal, PulseTrain> {
        val s = SyntheticSignal(fs, seed, codec)
        val t = s.add(PulseTrain(rate, RectPulse(width), amplitude = amplitude, sign = sign, sourceDeadTimeS = 190e-6))
        return s to t
    }

    private val wired = AudioPulseConfig.defaults(InputMode.WIRED_PULSES).copy(calibration = TubePresets.SBM_20.calibration)

    @Test
    fun countAccuracyAcrossRatesWithDeadTimeCorrection() {
        println("rate_cps  seconds  true_events  counted  raw_err%  corrected_err%  detect_eff%")
        for ((rate, seconds) in listOf(0.5 to 240.0, 5.0 to 120.0, 50.0 to 60.0, 500.0 to 30.0, 2_000.0 to 20.0)) {
            val (s, train) = geiger(rate, seed = rate.toLong() + 3)
            val run = Run(fs, wired, s).seconds(seconds)
            val trueRate = train.events / s.timeS
            val raw = run.counts / run.liveS
            val corrected = run.correctedCps!!
            val eff = run.counts.toDouble() / train.emitted * 100
            println("%8.1f %8.0f %12d %8d %9.2f %15.2f %12.2f".format(rate, seconds, train.events, run.counts, pct(raw, trueRate), pct(corrected, trueRate), eff))
            // No pulse that reached the input is missed while pile-up within our dead time is negligible.
            if (rate <= 5) assertWithMessage("every pulse detected at $rate cps").that(run.counts).isEqualTo(train.emitted)
            // Corrected rate within 3σ (Poisson, amplified by the correction) + 0.5 % of the true rate.
            val tol = 3 * DeadTime.relativeError(run.counts, raw, run.processor.deadTimeS) * 100 + 0.5
            if (train.events >= 100) assertWithMessage("corrected error at $rate cps").that(kotlin.math.abs(pct(corrected, trueRate))).isLessThan(tol)
        }
    }

    @Test
    fun negativePulsesAreLearnedAndCounted() {
        val (s, train) = geiger(20.0, seed = 5, sign = -1)
        val run = Run(fs, wired, s).seconds(30.0)
        assertThat(run.processor.polarity).isEqualTo(Polarity.NEGATIVE)
        assertThat(run.counts).isEqualTo(train.emitted)
    }

    @Test
    fun differentiatedLogicPulseIsCountedOnce() {
        // A 1 ms logic pulse through a 1 kHz coupling corner becomes a positive spike at the rising edge
        // and a negative one at the falling edge. AUTO must lock positive and ignore the second edge.
        val (s, train) = geiger(10.0, seed = 9, codec = Codec(couplingHz = 1_000.0), width = 1e-3, amplitude = 0.4)
        val run = Run(fs, wired.copy(deadTimeUs = 200.0), s).seconds(60.0)
        println("differentiated: emitted=${train.emitted} counted=${run.counts} undershoot=${run.rejects(RejectReason.UNDERSHOOT)} polarity=${run.processor.polarity}")
        assertThat(run.processor.polarity).isEqualTo(Polarity.POSITIVE)
        assertThat(run.counts.toDouble()).isWithin(train.emitted * 0.01 + 1).of(train.emitted.toDouble())
    }

    @Test
    fun noPulsesNoCounts_whiteNoiseAndHum() {
        val s = SyntheticSignal(fs, 17, Codec(noiseRms = 3e-4)).add(Hum(0.02))
        val run = Run(fs, wired, s).seconds(120.0)
        println("noise+hum: counts=${run.counts} threshold=${run.processor.threshold} sigma=${run.processor.noiseSigma}")
        assertThat(run.counts).isEqualTo(0)
    }

    @Test
    fun lowLevelPulsesAboveNoiseAreCounted() {
        // 20 dB SNR per pulse (amplitude 10× noise σ) is enough with the default 6σ threshold.
        val (s, train) = geiger(5.0, seed = 21, amplitude = 0.003, codec = Codec(noiseRms = 3e-4))
        val run = Run(fs, wired.copy(minThreshold = 0f), s).seconds(120.0)
        println("low level: emitted=${train.emitted} counted=${run.counts} threshold=${run.processor.threshold}")
        assertThat(run.counts.toDouble()).isWithin(train.emitted * 0.03 + 1).of(train.emitted.toDouble())
    }

    @Test
    fun intervalsCarryPoissonErrorsAndPulseTimes() {
        val (s, _) = geiger(100.0, seed = 33)
        val run = Run(fs, wired, s).seconds(10.0)
        assertThat(run.intervals).hasSize(10)
        for (iv in run.intervals.drop(1)) {
            assertThat(iv.pulseOffsetsNs.size.toLong()).isEqualTo(iv.counts)
            assertThat(iv.pulseOffsetsNs.all { it in 0 until 1_000_000_000L }).isTrue()
            val expected = 1 / kotlin.math.sqrt(iv.counts.toDouble())
            assertThat(iv.relativeError).isAtLeast(expected)
            assertThat(iv.relativeError).isLessThan(expected * 1.1)
        }
    }

    @Test
    fun gapIsNotLiveTime() {
        val (s, train) = geiger(50.0, seed = 41)
        val intervals = ArrayList<IntervalResult>()
        val p = AudioPulseProcessor(fs, wired) { intervals += it }
        val buf = FloatArray(480)
        repeat(1000) { // 10 s
            s.fill(buf)
            if (it == 500) { s.fill(FloatArray(fs / 4)); p.gap((fs / 4).toLong()) } // 250 ms overrun
            p.process(buf, buf.size)
        }
        val live = intervals.sumOf { it.liveFrames }.toDouble() / fs
        val rate = intervals.sumOf { it.counts } / live
        assertThat(intervals.sumOf { it.frames }.toLong()).isEqualTo(intervals.size * fs.toLong())
        assertThat(live).isWithin(0.01).of(intervals.size - 0.25)
        assertThat(rate).isWithin(50.0 * 0.12).of(train.events / s.timeS)
    }
}
