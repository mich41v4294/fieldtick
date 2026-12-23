package app.fieldtick.audiopulse

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// ---------------------------------------------------------------------------------------------
// Synthetic test signals: what a sound card would capture from a detector. Used by the unit tests,
// the driver's conformance simulator and the setup screen's previews. Analogue pulses are rendered at
// an oversampled rate, low-pass filtered (the codec's anti-alias filter) and decimated, then AC
// coupled, mixed with environmental sound and noise, clipped and quantised like a real input.
// ---------------------------------------------------------------------------------------------

/** An analogue pulse shape, peak ≈ 1 at its maximum. */
interface PulseShape {
    /** After this time the shape is zero. */
    val durationS: Double
    fun value(t: Double): Double
}

/**
 * Logic pulse with soft edges, e.g. the MightyOhm kit's 100 µs, 3 V PULSE output or a transistor
 * stage after a Geiger tube.
 */
class RectPulse(val widthS: Double, private val edgeS: Double = 2e-6) : PulseShape {
    override val durationS = widthS + 6 * edgeS
    override fun value(t: Double): Double {
        val rise = 0.5 * (1 + kotlin.math.tanh((t - 3 * edgeS) / edgeS))
        val fall = 0.5 * (1 - kotlin.math.tanh((t - 3 * edgeS - widthS) / edgeS))
        return rise * fall
    }
}

/** `t/τ · e^(1 − t/τ)`: CR-RC shaped preamp pulse (sound-card MCA), peak 1 at t = τ, FWHM ≈ 2.45 τ. */
class ShapedPulse(val tauS: Double) : PulseShape {
    override val durationS = 14 * tauS
    override fun value(t: Double): Double = if (t <= 0) 0.0 else t / tauS * exp(1 - t / tauS)
}

/** Fast rise, exponential decay: a Geiger tube's anode pulse through an RC network. */
class ExpPulse(private val riseS: Double, private val decayS: Double) : PulseShape {
    private val tPeak = riseS * decayS / (decayS - riseS) * ln(decayS / riseS)
    private val norm = exp(-tPeak / decayS) - exp(-tPeak / riseS)
    override val durationS = 8 * decayS
    override fun value(t: Double): Double = if (t <= 0) 0.0 else (exp(-t / decayS) - exp(-t / riseS)) / norm
}

/** A small speaker's click: a damped resonance. */
class RingingClick(private val freqHz: Double, private val decayS: Double) : PulseShape {
    override val durationS = 7 * decayS
    override fun value(t: Double): Double =
        if (t <= 0) 0.0 else sin(2 * PI * freqHz * t) * exp(-t / decayS) * (1 - exp(-t / 50e-6))
}

/** A piezo beep per count (MightyOhm: 3.125 kHz square tone for 10 ms), fundamental + 3rd harmonic. */
class BeepClick(private val freqHz: Double = 3_125.0, private val lengthS: Double = 0.010) : PulseShape {
    override val durationS = lengthS + 1e-3
    override fun value(t: Double): Double {
        if (t <= 0 || t >= durationS) return 0.0
        val env = min(1.0, t / 2e-4) * min(1.0, (durationS - t) / 1e-3)
        val w = 2 * PI * freqHz * t
        return env * (sin(w) + sin(3 * w) / 3) * 0.85
    }
}

/** A recorded waveform (e.g. FieldTick's own tick) at [rate] Hz, linearly interpolated. */
class SampledShape(private val samples: FloatArray, private val rate: Int) : PulseShape {
    override val durationS = samples.size.toDouble() / rate
    override fun value(t: Double): Double {
        val x = t * rate
        val i = x.toInt()
        if (t < 0 || i >= samples.size - 1) return 0.0
        val f = x - i
        return samples[i] * (1 - f) + samples[i + 1] * f
    }
}

/**
 * A Poisson pulse train.
 *
 * @param rateCps true event rate.
 * @param amplitude pulse amplitude (full scale at the codec input, before gain), or per-pulse from
 *   [amplitudes] (pulse-height spectra).
 * @param sign +1 or −1 (negative pulses).
 * @param sourceDeadTimeS the detector's own non-paralysable dead time: events closer than this to the
 *   previous emitted pulse produce no pulse (Geiger tube recovery).
 * @param echoes room reflections as (delay s, relative gain), for acoustic clicks.
 */
class PulseTrain(
    val rateCps: Double,
    val shape: PulseShape,
    val amplitude: Double = 0.5,
    val amplitudeJitter: Double = 0.0,
    val sign: Int = 1,
    val sourceDeadTimeS: Double = 0.0,
    val amplitudes: ((Random) -> Double)? = null,
    val echoes: List<Pair<Double, Double>> = emptyList(),
) {
    /** Events that occurred (the "true" count). */
    var events = 0L
        internal set

    /** Pulses actually produced (events minus those lost in [sourceDeadTimeS]). */
    var emitted = 0L
        internal set

    /** Amplitudes of the emitted pulses, if [recordAmplitudes] (pulse-height tests). */
    val emittedAmplitudes = ArrayList<Double>()
    var recordAmplitudes = false

    internal var nextS = Double.NaN
    internal var lastEmittedS = Double.NEGATIVE_INFINITY
}

/** Something that adds sound at the output rate. */
interface EnvironmentSound {
    fun next(t: Double): Double
}

/** Mains hum with odd harmonics (ground loop on a wired input). */
class Hum(private val amplitude: Double, private val freqHz: Double = 50.0) : EnvironmentSound {
    override fun next(t: Double): Double {
        val w = 2 * PI * freqHz * t
        return amplitude * (sin(w) + 0.3 * sin(3 * w) + 0.15 * sin(5 * w))
    }
}

/**
 * Wind on a microphone: strong low-frequency rumble (low-passed noise) with gusts. At high levels
 * it clips the input, which produces broadband edges.
 */
class Wind(sampleRate: Int, private val rms: Double, seed: Long = 7, private val gustHz: Double = 0.4) : EnvironmentSound {
    private val g = Gaussian(Random(seed))
    private val lp = Biquad.lowPass(sampleRate, 150.0)
    private val lp2 = Biquad.lowPass(sampleRate, 150.0)
    private val scale = 1.0 / sqrt(2.22 * 150.0 / sampleRate) * 1.4
    private val phase = Random(seed).nextDouble() * 2 * PI
    override fun next(t: Double): Double {
        val gust = 0.6 + 0.5 * sin(2 * PI * gustHz * t + phase) + 0.3 * sin(2 * PI * gustHz * 2.7 * t)
        return rms * scale * max(0.1, gust) * lp2.process(lp.process(g.next().toFloat())).toDouble()
    }
}

/**
 * Talking near the microphone: voiced syllables (harmonics of a gliding f0 with formant weighting),
 * fricatives (high-passed noise) and plosive bursts (short, sharp noise bursts: the hardest case for
 * a click detector).
 */
class Speech(private val sampleRate: Int, private val level: Double, seed: Long = 11) : EnvironmentSound {
    private val rnd = Random(seed)
    private val g = Gaussian(Random(seed + 1))
    private val hp = Biquad.highPass(sampleRate, 3_000.0)
    private var segEnd = 0.0
    private var segStart = 0.0
    private var kind = 0 // 0 pause, 1 voiced, 2 fricative, 3 plosive
    private var f0 = 120.0
    private var phase = 0.0
    private val weights = DoubleArray(31)
    private var harmonics = 0

    override fun next(t: Double): Double {
        if (t >= segEnd) newSegment(t)
        val u = (t - segStart) / (segEnd - segStart)
        return when (kind) {
            1 -> {
                phase += 2 * PI * f0 * (1 + 0.05 * sin(2 * PI * 5 * t)) / sampleRate
                // sin(h·φ) by the Chebyshev recurrence: two multiplies per harmonic.
                val c2 = 2 * cos(phase)
                var sPrev = 0.0
                var sCur = sin(phase)
                var sum = 0.0
                for (h in 1..harmonics) {
                    sum += weights[h] * sCur
                    val next = c2 * sCur - sPrev
                    sPrev = sCur; sCur = next
                }
                level * sin(PI * u) * sum
            }
            2 -> level * 0.5 * sin(PI * u) * hp.process(g.next().toFloat())
            3 -> level * 0.9 * exp(-u * 4) * g.next()
            else -> 0.0
        }
    }

    private fun newSegment(t: Double) {
        segStart = t
        kind = when (val r = rnd.nextDouble()) {
            in 0.0..0.35 -> 0
            in 0.35..0.75 -> 1
            in 0.75..0.88 -> 2
            else -> 3
        }
        val len = when (kind) {
            0 -> 0.05 + rnd.nextDouble() * 0.25
            1 -> 0.12 + rnd.nextDouble() * 0.2
            2 -> 0.08 + rnd.nextDouble() * 0.1
            else -> 0.008 + rnd.nextDouble() * 0.012
        }
        f0 = 100 + rnd.nextDouble() * 120
        harmonics = 0
        for (h in 1 until weights.size) {
            val f = h * f0
            if (f > sampleRate * 0.45) break
            weights[h] = (1.0 / (1 + ((f - 600) / 250).let { it * it }) +
                0.6 / (1 + ((f - 1_500) / 300).let { it * it }) + 0.3 / (1 + ((f - 2_600) / 400).let { it * it })) / h
            harmonics = h
        }
        segEnd = t + len
    }
}

/** A sound card input: anti-alias filter, AC coupling, gain, noise, clipping and 16-bit quantisation. */
data class Codec(
    /** Analogue rendering oversampling; 1 disables the anti-alias model. */
    val oversample: Int = 4,
    /** −3 dB corner of the input coupling capacitor, Hz. */
    val couplingHz: Double = 20.0,
    val gain: Double = 1.0,
    /** Input noise RMS (full scale). 16-bit codecs: ≈ 3e-5 … 3e-4. */
    val noiseRms: Double = 1e-4,
    val clip: Boolean = true,
    val quantize16: Boolean = true,
)

/**
 * Streaming generator. Add pulse trains and environmental sounds, then pull samples with [fill].
 * Deterministic for a given [seed].
 */
class SyntheticSignal(val sampleRate: Int, seed: Long = 1, val codec: Codec = Codec()) {
    private val rnd = Random(seed)
    private val noise = Gaussian(Random(seed * 31 + 7))
    private val trains = ArrayList<PulseTrain>()
    private val sounds = ArrayList<EnvironmentSound>()

    private val os = max(1, codec.oversample)
    private val osRate = sampleRate.toDouble() * os
    private val fir: DoubleArray = if (os == 1) doubleArrayOf(1.0) else lowPassFir(16 * os + 1, 0.45 / os)
    private val hist = DoubleArray(fir.size)
    private var histPos = 0
    private val coupling = DcBlocker(sampleRate, codec.couplingHz)

    // Active pulses.
    private var actStart = DoubleArray(64)
    private var actAmp = DoubleArray(64)
    private var actShape = arrayOfNulls<PulseShape>(64)
    private var actCount = 0

    // One-off scheduled sounds (e.g. our own ticks), sorted by time.
    private val scheduled = java.util.PriorityQueue<Triple<Double, PulseShape, Double>>(compareBy { it.first })

    private var osIndex = 0L
    private var outIndex = 0L

    /** Time of the next output sample, s. */
    val timeS: Double get() = outIndex.toDouble() / sampleRate

    /** Frames produced so far. */
    val frames: Long get() = outIndex

    fun add(train: PulseTrain): PulseTrain {
        train.nextS = timeS + nextGap(train.rateCps)
        trains += train
        return train
    }

    fun add(sound: EnvironmentSound): SyntheticSignal { sounds += sound; return this }

    /** Plays [shape] at [timeS] with [amplitude] (one-off). */
    fun schedule(timeS: Double, shape: PulseShape, amplitude: Double) {
        synchronized(scheduled) { scheduled.add(Triple(timeS, shape, amplitude)) }
    }

    private fun nextGap(rate: Double): Double = if (rate <= 0) Double.POSITIVE_INFINITY else -ln(1 - rnd.nextDouble()) / rate

    private fun activate(start: Double, amp: Double, shape: PulseShape) {
        if (actCount == actStart.size) {
            actStart = actStart.copyOf(actCount * 2); actAmp = actAmp.copyOf(actCount * 2); actShape = actShape.copyOf(actCount * 2)
        }
        actStart[actCount] = start; actAmp[actCount] = amp; actShape[actCount] = shape; actCount++
    }

    /** Renders the next [n] samples into [out]. */
    fun fill(out: FloatArray, n: Int = out.size) {
        for (k in 0 until n) out[k] = nextSample()
    }

    fun next(n: Int): FloatArray = FloatArray(n).also { fill(it) }

    private fun spawnUntil(t: Double) {
        for (tr in trains) {
            while (tr.nextS <= t) {
                val at = tr.nextS
                tr.events++
                if (at - tr.lastEmittedS >= tr.sourceDeadTimeS) {
                    tr.lastEmittedS = at
                    tr.emitted++
                    var a = tr.amplitudes?.invoke(rnd) ?: tr.amplitude
                    if (tr.amplitudeJitter > 0) a *= 1 + tr.amplitudeJitter * noise.next()
                    if (tr.recordAmplitudes) tr.emittedAmplitudes += a
                    activate(at, tr.sign * a, tr.shape)
                    for ((d, gn) in tr.echoes) activate(at + d, tr.sign * a * gn, tr.shape)
                }
                tr.nextS = at + nextGap(tr.rateCps)
            }
        }
        synchronized(scheduled) {
            while (scheduled.isNotEmpty() && scheduled.peek().first <= t) {
                val (s, shape, a) = scheduled.poll()
                activate(s, a, shape)
            }
        }
    }

    private fun analogueAt(t: Double): Double {
        var v = 0.0
        var i = 0
        while (i < actCount) {
            val dt = t - actStart[i]
            val sh = actShape[i]!!
            if (dt > sh.durationS) {
                actCount--
                actStart[i] = actStart[actCount]; actAmp[i] = actAmp[actCount]; actShape[i] = actShape[actCount]
                actShape[actCount] = null
                continue
            }
            if (dt >= 0) v += actAmp[i] * sh.value(dt)
            i++
        }
        return v
    }

    private fun nextSample(): Float {
        var filtered = 0.0
        for (j in 0 until os) {
            val t = osIndex / osRate
            spawnUntil(t)
            hist[histPos] = analogueAt(t)
            histPos = (histPos + 1) % hist.size
            osIndex++
        }
        if (os == 1) filtered = hist[(histPos - 1 + hist.size) % hist.size]
        else {
            var p = histPos
            for (c in fir.indices) {
                p = if (p == 0) hist.size - 1 else p - 1
                filtered += fir[c] * hist[p]
            }
        }
        val t = outIndex / sampleRate.toDouble()
        var y = coupling.process(filtered.toFloat()).toDouble()
        for (s in sounds) y += s.next(t)
        y = y * codec.gain + codec.noiseRms * noise.next()
        if (codec.clip) y = y.coerceIn(-1.0, 32767.0 / 32768)
        if (codec.quantize16) y = (y * 32768).roundToInt() / 32768.0
        outIndex++
        return y.toFloat()
    }

    companion object {
        /** Blackman-windowed sinc low-pass, unity DC gain; [fc] as a fraction of the sample rate. */
        fun lowPassFir(taps: Int, fc: Double): DoubleArray {
            val m = taps - 1
            val h = DoubleArray(taps) { i ->
                val x = i - m / 2.0
                val sinc = if (x == 0.0) 2 * fc else sin(2 * PI * fc * x) / (PI * x)
                val w = 0.42 - 0.5 * cos(2 * PI * i / m) + 0.08 * cos(4 * PI * i / m)
                sinc * w
            }
            val s = h.sum()
            return DoubleArray(taps) { h[it] / s }
        }
    }
}

/**
 * Energy deposited by gamma lines in a small NaI(Tl)-like scintillator, for pulse-height tests:
 * a Gaussian photopeak (FWHM ∝ √E, [resolution662] at 662 keV), a flat Compton continuum up to the
 * Compton edge, a backscatter bump at E − E_edge, and an exponential low-energy scatter background.
 */
class GammaSpectrumModel(
    val lines: List<Line>,
    val resolution662: Double = 0.075,
    val scatterFraction: Double = 0.15,
    val scatterMeanKeV: Double = 120.0,
) {
    /** A gamma line: [energyKeV], relative [weight], fraction of events in the photopeak. */
    data class Line(val energyKeV: Double, val weight: Double, val peakFraction: Double)

    private val total = lines.sumOf { it.weight }

    fun sample(rnd: Random): Double {
        if (rnd.nextDouble() < scatterFraction) return -ln(1 - rnd.nextDouble()) * scatterMeanKeV
        var r = rnd.nextDouble() * total
        var line = lines.last()
        for (l in lines) { r -= l.weight; if (r <= 0) { line = l; break } }
        val e = line.energyKeV
        val edge = e * (2 * e / 511) / (1 + 2 * e / 511)
        val u = rnd.nextDouble()
        val dep = when {
            u < line.peakFraction -> e
            u < line.peakFraction + 0.05 -> e - edge
            else -> rnd.nextDouble() * edge
        }
        val sigma = resolution662 * 662 * sqrt(max(dep, 1.0) / 662) / 2.3548
        return max(0.0, dep + sigma * gaussian(rnd))
    }

    private fun gaussian(rnd: Random): Double = rnd.nextGaussian()

    /** FWHM at [energyKeV], keV. */
    fun fwhmKeV(energyKeV: Double): Double = resolution662 * 662 * sqrt(energyKeV / 662)

    companion object {
        val CS137 = Line(661.7, 1.0, 0.35)
        val K40 = Line(1_460.8, 1.0, 0.2)
    }
}

/** Fraction of samples clipped in [x] (for test assertions). */
fun clippedFraction(x: FloatArray): Double = x.count { abs(it) >= 0.999f }.toDouble() / x.size
