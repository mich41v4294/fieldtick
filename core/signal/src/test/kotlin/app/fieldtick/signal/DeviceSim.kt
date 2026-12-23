package app.fieldtick.signal

import app.fieldtick.model.Sample
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToLong
import kotlin.math.sqrt
import kotlin.random.Random

/** Seeded Poisson sampler: Knuth below λ=30, rounded normal approximation above. */
class Poisson(private val random: Random) {
    fun next(lambda: Double): Long {
        if (lambda <= 0.0) return 0
        if (lambda < 30.0) {
            val l = exp(-lambda)
            var k = 0L
            var p = 1.0
            do {
                k++
                p *= random.nextDouble()
            } while (p > l)
            return k - 1
        }
        return max(0L, (lambda + sqrt(lambda) * gaussian()).roundToLong())
    }

    private fun gaussian(): Double {
        // Box–Muller
        val u1 = random.nextDouble().coerceAtLeast(1e-300)
        val u2 = random.nextDouble()
        return sqrt(-2.0 * kotlin.math.ln(u1)) * kotlin.math.cos(2 * Math.PI * u2)
    }
}

/**
 * Model of the RadiaCode's on-device count-rate filter, used to make the statistical tests honest:
 * raw Poisson counts per 500 ms tick go through a filter, and the emitted sample carries the filtered cps
 * plus a *consistent* error `100/√(counts in the filter)`. Consecutive samples are therefore strongly
 * autocorrelated, exactly like the real device.
 *
 * Models:
 * - [Model.ADAPTIVE]: moving sum grown until it holds `targetCounts` (between 1 s and 30 s of ticks); if the
 *   newest two ticks disagree with the running average by > 4σ the history is truncated to them (fast step
 *   response — what a good dosimeter does).
 * - [Model.BOXCAR]: fixed 10 s moving average, no step reset (worst-case lag).
 */
class DeviceSim(
    seed: Long,
    private val model: Model = Model.ADAPTIVE,
    private val microSvHPerCps: Double = 1.0 / 77.0,
    private val targetCounts: Long = 400,
) {
    enum class Model { ADAPTIVE, BOXCAR }

    private val poisson = Poisson(Random(seed))
    private val ticks = ArrayDeque<Long>()
    private var t = 0L
    val tickMs = 500L

    /** Advance one tick with true rate [rateCps]; returns the emitted sample. */
    fun next(rateCps: Double): Sample {
        t += tickMs
        val c = poisson.next(rateCps * tickMs / 1000.0)
        ticks.addLast(c)
        val maxTicks = 60
        while (ticks.size > maxTicks) ticks.removeFirst()
        var sum = 0L
        var n = 0
        when (model) {
            Model.BOXCAR -> {
                val w = 20
                for (i in ticks.indices.reversed()) {
                    if (n >= w) break
                    sum += ticks[i]; n++
                }
            }
            Model.ADAPTIVE -> {
                // Step detection: newest 2 ticks vs the rest.
                if (ticks.size > 6) {
                    val recent = ticks[ticks.size - 1] + ticks[ticks.size - 2]
                    var olderSum = 0L
                    var olderN = 0
                    for (i in ticks.size - 3 downTo 0) {
                        if (olderSum >= targetCounts) break
                        olderSum += ticks[i]; olderN++
                    }
                    val expected = olderSum.toDouble() / olderN * 2
                    val z = (recent - expected) / sqrt(max(expected, 1.0))
                    if (z > 4.0 || z < -4.0) {
                        val keep = listOf(ticks[ticks.size - 2], ticks[ticks.size - 1])
                        ticks.clear(); ticks.addAll(keep)
                    }
                }
                for (i in ticks.indices.reversed()) {
                    if (n >= 2 && sum >= targetCounts) break
                    sum += ticks[i]; n++
                }
            }
        }
        val windowS = n * tickMs / 1000.0
        val cps = sum / windowS
        val err = if (sum > 0) 100.0 / sqrt(sum.toDouble()) else 100.0
        return Sample(
            elapsedMs = t,
            wallMs = 1_700_000_000_000L + t,
            cps = cps,
            cpsErrPct = err,
            doseRateMicroSvH = cps * microSvHPerCps,
            doseRateErrPct = err,
        )
    }
}
