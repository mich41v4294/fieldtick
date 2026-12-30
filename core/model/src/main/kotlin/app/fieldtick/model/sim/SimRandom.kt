package app.fieldtick.model.sim

import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/** Random draws for the simulators (demo audio, fake detectors); not for anything that needs real randomness. */
object SimRandom {
    /** Above this mean the count is drawn from the normal approximation: Knuth's loop would need `exp(-mean)`, which underflows near 745. */
    const val NORMAL_ABOVE = 50.0

    /** A standard normal draw (Box–Muller). */
    fun gaussian(random: kotlin.random.Random): Double {
        val u1 = 1.0 - random.nextDouble() // (0, 1]
        val u2 = random.nextDouble()
        return sqrt(-2.0 * ln(u1)) * cos(2.0 * Math.PI * u2)
    }

    /** A Poisson-distributed count with the given [mean] (0 for a non-positive or non-finite mean). */
    fun poisson(random: kotlin.random.Random, mean: Double): Long {
        if (!(mean > 0) || !mean.isFinite()) return 0
        if (mean > NORMAL_ABOVE) return max(0.0, mean + sqrt(mean) * gaussian(random) + 0.5).toLong()
        val limit = exp(-mean)
        var k = 0L
        var p = 1.0
        do {
            k++
            p *= random.nextDouble()
        } while (p > limit)
        return k - 1
    }
}
