package app.fieldtick.signal.calibration

import app.fieldtick.signal.spectrum.EnergyCalibration
import app.fieldtick.signal.spectrum.EnergyResolution
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.random.Random

/** Synthetic detector spectra for calibration tests: known peaks (Gaussians), exponential continuum, Poisson noise. */
internal object CalSynth {
    /** The detector's true energy axis (slightly non-linear, like a real scintillator + PMT/SiPM chain). */
    val TRUE = EnergyCalibration(-6.0, 2.95, 2.0e-5)
    const val CHANNELS = 1024
    val resolution = EnergyResolution()

    fun poisson(mean: Double, rnd: Random): Long {
        if (mean <= 0) return 0
        if (mean > 40) return max(0L, (mean + sqrt(mean) * gauss(rnd)).let { floor(it + 0.5).toLong() })
        val l = exp(-mean)
        var k = 0L
        var p = 1.0
        do { k++; p *= rnd.nextDouble() } while (p > l)
        return k - 1
    }

    private fun gauss(rnd: Random): Double {
        var u = 0.0
        while (u == 0.0) u = rnd.nextDouble()
        return sqrt(-2 * kotlin.math.ln(u)) * kotlin.math.cos(2 * Math.PI * rnd.nextDouble())
    }

    /**
     * Expected counts: [peaks] energy → net area in counts, plus a continuum of
     * `continuumAt100 · exp(−E/600 keV)` counts per channel.
     */
    fun expected(peaks: Map<Double, Double>, continuumAt100: Double, cal: EnergyCalibration = TRUE): DoubleArray {
        val out = DoubleArray(CHANNELS)
        for (ch in 0 until CHANNELS) out[ch] = continuumAt100 * exp(-(cal.energyKeV(ch) - 100) / 600.0)
        for ((e, area) in peaks) {
            val centre = cal.channel(e) ?: continue
            val sigmaCh = resolution.sigmaKeV(e) / cal.keVPerChannel(centre)
            for (ch in 0 until CHANNELS) {
                val z = (ch - centre) / sigmaCh
                if (z * z < 60) out[ch] += area * exp(-0.5 * z * z) / (sigmaCh * 2.5066282746)
            }
        }
        return out
    }

    fun sample(expected: DoubleArray, rnd: Random): DoubleArray = DoubleArray(expected.size) { poisson(expected[it], rnd).toDouble() }

    /** Counts of one source captured for a while: relative line weights times [scale]. */
    fun capture(source: ReferenceSource, scale: Double, continuum: Double, rnd: Random): DoubleArray {
        val peaks = source.lines.associate { it.energyKeV to scale * (if (it.weak) 0.5 else 1.0) * (1.0 + 0.5 * (it.energyKeV % 3) / 3) }
        return sample(expected(peaks, continuum), rnd)
    }
}
