package app.fieldtick.signal

import app.fieldtick.model.Sample
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sign
import kotlin.math.sqrt

/** Display values from [AdaptiveSmoother]. */
data class SmoothedValue(
    val cps: Double,
    val doseRateMicroSvH: Double,
    /** Number of samples currently averaged (1 right after a real change). */
    val samplesAveraged: Int,
    /** True if this sample was judged a statistically real change and the average restarted. */
    val reset: Boolean,
    /** Time covered by the average so far (first to latest sample of the current run, capped at `smoothMaxTauMs`), ms. */
    val spanMs: Long = 0L,
)

/**
 * Display smoothing that is fast when a change is statistically real and slow otherwise — the
 * behaviour of a good survey meter.
 *
 * A running mean (α = 1/n) grows up to `smoothMaxTauMs` worth of samples while readings agree with it.
 * A sample more than `smoothResetSigma` away, or two consecutive same-side samples beyond
 * `smoothSoftResetSigma`, restarts the mean at the new value. The dose rate follows the same
 * decisions so cps and µSv/h always move together.
 */
class AdaptiveSmoother(private val config: SignalConfig = SignalConfig()) {
    private var cps = Double.NaN
    private var dose = Double.NaN
    private var n = 0
    private var lastT = Long.MIN_VALUE
    private var startT = Long.MIN_VALUE
    private var dtMs = 500.0
    private var lastSoftSide = 0.0

    var value: SmoothedValue? = null
        private set

    fun reset() {
        cps = Double.NaN; dose = Double.NaN; n = 0; lastT = Long.MIN_VALUE; startT = Long.MIN_VALUE; lastSoftSide = 0.0; value = null
    }

    fun update(sample: Sample, teffS: Double): SmoothedValue {
        if (lastT != Long.MIN_VALUE) {
            val dt = (sample.elapsedMs - lastT).toDouble()
            if (dt > 0) dtMs = 0.8 * dtMs + 0.2 * dt
        }
        lastT = sample.elapsedMs
        var reset = false
        if (n == 0 || !cps.isFinite()) {
            cps = sample.cps; dose = sample.doseRateMicroSvH; n = 1; reset = true; startT = sample.elapsedMs
        } else {
            val sigma = sqrt(max(max(cps, sample.cps), Stats.MIN_RATE) / teffS)
            val z = (sample.cps - cps) / sigma
            val soft = abs(z) >= config.smoothSoftResetSigma
            val side = sign(z)
            if (abs(z) >= config.smoothResetSigma || (soft && side == lastSoftSide)) {
                cps = sample.cps; dose = sample.doseRateMicroSvH; n = 1; reset = true; startT = sample.elapsedMs
                lastSoftSide = 0.0
            } else {
                lastSoftSide = if (soft) side else 0.0
                val nMax = max((config.smoothMaxTauMs / dtMs).toInt(), 1)
                n = minOf(n + 1, nMax)
                val a = 1.0 / n
                cps += a * (sample.cps - cps)
                dose += a * (sample.doseRateMicroSvH - dose)
            }
        }
        val span = (sample.elapsedMs - startT).coerceIn(0L, config.smoothMaxTauMs)
        return SmoothedValue(cps, dose, n, reset, span).also { value = it }
    }
}
