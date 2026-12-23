package app.fieldtick.audiopulse

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/** A streaming single-sample filter. */
interface SampleFilter {
    fun process(x: Float): Float
    fun reset()
}

/** Pass-through. */
object Identity : SampleFilter {
    override fun process(x: Float) = x
    override fun reset() {}
}

/**
 * First-order DC blocker `y[n] = x[n] − x[n−1] + R·y[n−1]` with its −3 dB corner at [cornerHz]. Cheap
 * and phase-gentle: a 100 µs pulse through a 10 Hz corner loses < 0.7 % of its amplitude.
 */
class DcBlocker(sampleRate: Int, cornerHz: Double) : SampleFilter {
    private val r = exp(-2 * PI * cornerHz / sampleRate).toFloat()
    private var x1 = 0f
    private var y1 = 0f

    override fun process(x: Float): Float {
        val y = x - x1 + r * y1
        x1 = x
        y1 = y
        return y
    }

    override fun reset() { x1 = 0f; y1 = 0f }
}

/**
 * RBJ "Audio EQ Cookbook" biquad (direct form I, double state) for high- and low-pass sections.
 * Coefficients: Robert Bristow-Johnson, public cookbook formulae.
 */
class Biquad private constructor(
    private val b0: Double, private val b1: Double, private val b2: Double,
    private val a1: Double, private val a2: Double,
) : SampleFilter {
    private var x1 = 0.0
    private var x2 = 0.0
    private var y1 = 0.0
    private var y2 = 0.0

    override fun process(x: Float): Float {
        val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1; x1 = x.toDouble()
        y2 = y1; y1 = y
        return y.toFloat()
    }

    override fun reset() { x1 = 0.0; x2 = 0.0; y1 = 0.0; y2 = 0.0 }

    companion object {
        private const val BUTTERWORTH_Q = 0.7071067811865476

        fun highPass(sampleRate: Int, cornerHz: Double, q: Double = BUTTERWORTH_Q): Biquad {
            require(cornerHz > 0 && cornerHz < sampleRate / 2.0) { "corner $cornerHz Hz outside (0, fs/2)" }
            val w = 2 * PI * cornerHz / sampleRate
            val alpha = sin(w) / (2 * q)
            val c = cos(w)
            val a0 = 1 + alpha
            return Biquad((1 + c) / 2 / a0, -(1 + c) / a0, (1 + c) / 2 / a0, -2 * c / a0, (1 - alpha) / a0)
        }

        fun lowPass(sampleRate: Int, cornerHz: Double, q: Double = BUTTERWORTH_Q): Biquad {
            require(cornerHz > 0 && cornerHz < sampleRate / 2.0) { "corner $cornerHz Hz outside (0, fs/2)" }
            val w = 2 * PI * cornerHz / sampleRate
            val alpha = sin(w) / (2 * q)
            val c = cos(w)
            val a0 = 1 + alpha
            return Biquad((1 - c) / 2 / a0, (1 - c) / a0, (1 - c) / 2 / a0, -2 * c / a0, (1 - alpha) / a0)
        }
    }
}

/** Filters in series. */
class Cascade(private val stages: List<SampleFilter>) : SampleFilter {
    override fun process(x: Float): Float {
        var v = x
        for (s in stages) v = s.process(v)
        return v
    }

    override fun reset() = stages.forEach { it.reset() }

    companion object {
        /** 4th-order Butterworth high-pass (two biquads, Q = 0.541 and 1.307). */
        fun highPass4(sampleRate: Int, cornerHz: Double) = Cascade(
            listOf(Biquad.highPass(sampleRate, cornerHz, 0.5411961), Biquad.highPass(sampleRate, cornerHz, 1.3065630)),
        )
    }
}

/** Gaussian noise without boxing; Box–Muller with a cached second value. */
class Gaussian(private val random: java.util.Random) {
    private var spare = 0.0
    private var hasSpare = false

    fun next(): Double {
        if (hasSpare) { hasSpare = false; return spare }
        var u: Double
        var v: Double
        var s: Double
        do {
            u = random.nextDouble() * 2 - 1
            v = random.nextDouble() * 2 - 1
            s = u * u + v * v
        } while (s >= 1 || s == 0.0)
        val m = sqrt(-2.0 * kotlin.math.ln(s) / s)
        spare = v * m
        hasSpare = true
        return u * m
    }
}
