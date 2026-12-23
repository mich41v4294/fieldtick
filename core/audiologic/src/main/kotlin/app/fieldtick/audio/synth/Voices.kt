package app.fieldtick.audio.synth

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

private const val TWO_PI = 2 * PI

/**
 * One-pole parameter smoother: `y += (target - y) * k` per sample, so parameter changes become
 * exponential glides rather than steps (no zipper noise).
 */
class Smoother(sampleRate: Int, timeConstantMs: Double, initial: Double = 0.0) {
    private val k = 1.0 - exp(-1.0 / (timeConstantMs / 1000.0 * sampleRate))
    var value: Double = initial
        private set
    var target: Double = initial

    /** Advances one sample and returns the smoothed value. */
    fun next(): Double {
        value += (target - value) * k
        return value
    }

    /** Jumps to [v] immediately (only for silent moments). */
    fun snap(v: Double) {
        value = v; target = v
    }
}

/**
 * Variometer voice: repeated beeps whose repetition rate and pitch rise with `intensity` 0..1.
 *
 * - **Dead band:** silent below [onThreshold]. Once sounding, it stops only below
 *   [offThreshold], so it doesn't warble at the edge.
 * - **Pitch:** [baseHz] at the threshold, rising two octaves at intensity 1 (exponential, so
 *   equal steps of intensity sound like equal musical steps).
 * - **Rhythm:** 2 to 10 beeps/s, duty cycle 45 % to 75 %.
 * - **Click-free:** a phase-continuous oscillator, per-sample smoothed frequency and intensity,
 *   and a linear attack/release envelope of [rampMs], so the largest step between samples is
 *   bounded by `gain · (2π·f/sr + 1/rampSamples)`.
 *
 * Not thread-safe; owned by the render thread.
 */
class VarioVoice(
    private val sampleRate: Int,
    val onThreshold: Double = 0.04,
    val offThreshold: Double = 0.02,
    val baseHz: Double = 440.0,
    rampMs: Double = 5.0,
) {
    private val intensity = Smoother(sampleRate, 120.0)
    private val freq = Smoother(sampleRate, 25.0, baseHz)
    private val envStep = 1.0 / (rampMs / 1000.0 * sampleRate)
    private var env = 0.0
    private var phase = 0.0
    private var cycle = 0.0
    private var active = false

    /** Target intensity 0..1; smoothed internally. */
    fun setIntensity(v: Double) {
        intensity.target = v.coerceIn(0.0, 1.0)
    }

    /** True while the voice is (or is still fading) audible. */
    val isSounding: Boolean get() = active || env > 0.0

    /** Adds `gain`-scaled output into [buf]. */
    fun render(buf: FloatArray, offset: Int, frames: Int, gain: Double) {
        for (i in offset until offset + frames) {
            val x = intensity.next()
            if (!active && x >= onThreshold) {
                active = true
                cycle = 0.0 // start a beep straight away
            } else if (active && x < offThreshold) {
                active = false
            }
            val span = ((x - onThreshold) / (1 - onThreshold)).coerceIn(0.0, 1.0)
            freq.target = baseHz * 2.0.pow(2 * span)
            val f = freq.next()
            val rep = 2.0 + 8.0 * span
            val duty = 0.45 + 0.30 * span
            cycle += rep / sampleRate
            if (cycle >= 1.0) cycle -= 1.0
            val gate = active && cycle < duty
            env = if (gate) minOf(1.0, env + envStep) else maxOf(0.0, env - envStep)
            phase += TWO_PI * f / sampleRate
            if (phase > TWO_PI) phase -= TWO_PI
            if (env > 0.0) buf[i] += (gain * env * (sin(phase) + 0.15 * sin(2 * phase)) / 1.15).toFloat()
        }
    }

    /** Silences immediately (used only when nothing is audible anyway, e.g. mode switch). */
    fun reset() {
        intensity.snap(0.0); freq.snap(baseHz)
        env = 0.0; active = false; cycle = 0.0
    }
}

/**
 * Anomaly chirp voice: silent until intensity crosses [threshold], then a rising chirp.
 *
 * It re-arms once the intensity drops below `threshold × rearmFraction`. While intensity stays
 * above the threshold it re-chirps after a refractory time that shrinks from [slowRepeatMs]
 * (at the threshold) to [fastRepeatMs] (at intensity 1), so a hot spot keeps reminding the
 * listener without becoming a continuous siren. The chirp's top pitch rises with intensity.
 *
 * Not thread-safe; owned by the render thread.
 */
class ChirpVoice(
    private val sampleRate: Int,
    val threshold: Double = 0.25,
    val rearmFraction: Double = 0.6,
    val slowRepeatMs: Double = 2_500.0,
    val fastRepeatMs: Double = 700.0,
    chirpMs: Double = 280.0,
) {
    private val chirpLen = (chirpMs / 1000 * sampleRate).toInt()
    private val attack = (0.006 * sampleRate).toInt()
    private val release = (0.060 * sampleRate).toInt()
    private var target = 0.0
    private var armed = true
    private var sinceTrigger = Long.MAX_VALUE / 2
    private var pos = -1 // -1 = not playing
    private var f0 = 500.0
    private var f1 = 1500.0
    private var phase = 0.0

    /** Number of chirps started (diagnostics/tests). */
    var chirps: Int = 0
        private set

    fun setIntensity(v: Double) {
        target = v.coerceIn(0.0, 1.0)
    }

    fun render(buf: FloatArray, offset: Int, frames: Int, gain: Double) {
        for (i in offset until offset + frames) {
            sinceTrigger++
            if (target < threshold * rearmFraction) armed = true
            if (target >= threshold && pos < 0) {
                val span = ((target - threshold) / (1 - threshold)).coerceIn(0.0, 1.0)
                val refractory = (slowRepeatMs + (fastRepeatMs - slowRepeatMs) * span) / 1000 * sampleRate
                if (armed || sinceTrigger >= refractory) {
                    armed = false
                    sinceTrigger = 0
                    pos = 0
                    phase = 0.0
                    f0 = 500.0
                    f1 = 1000.0 + 1200.0 * span
                    chirps++
                }
            }
            if (pos >= 0) {
                val t = pos.toDouble() / chirpLen
                val f = f0 * (f1 / f0).pow(t)
                phase += TWO_PI * f / sampleRate
                if (phase > TWO_PI) phase -= TWO_PI
                val env = when {
                    pos < attack -> pos.toDouble() / attack
                    pos > chirpLen - release -> (chirpLen - pos).toDouble() / release
                    else -> 1.0
                }
                buf[i] += (gain * env * sin(phase)).toFloat()
                pos++
                if (pos >= chirpLen) pos = -1
            }
        }
    }

    fun reset() {
        target = 0.0; armed = true; pos = -1; sinceTrigger = Long.MAX_VALUE / 2
    }
}

/**
 * Soft limiter: linear up to [knee], then a tanh curve that approaches but never reaches 1.0.
 * Continuous in value and slope at the knee, so it doesn't add audible distortion to anything
 * that merely brushes the knee.
 */
object SoftLimiter {
    const val KNEE = 0.75f

    fun apply(x: Float): Float {
        val a = if (x < 0) -x else x
        if (a <= KNEE) return x
        if (a.isNaN()) return 0f
        val y = KNEE + (1 - KNEE) * kotlin.math.tanh((a - KNEE) / (1 - KNEE))
        // tanh rounds to 1.0f for large inputs; keep strictly inside [-1, 1].
        val c = minOf(y, 0.9999f)
        return if (x < 0) -c else c
    }
}
