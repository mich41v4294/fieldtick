package app.fieldtick.signal.spectrum

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Copy of feature/spectrum's `SyntheticSpectra` (test reference for the classifier and peak matching).
 *
 * Realistic-looking synthetic RC-110 spectra (1024 ch, CsI(Tl) 14³ mm, 8.4 % FWHM at 662 keV).
 *
 * Per gamma line: a Gaussian full-energy peak (√E resolution model, power-law peak efficiency), a Compton
 * continuum up to the Compton edge with a smoothed edge (small crystal → low peak-to-total), and a
 * backscatter bump at E/(1+2E/mₑc²). Plus an environmental scatter continuum, Pb K x-rays from the
 * surroundings and the electronic threshold roll-off below ~25 keV. Poisson noise from a seeded [Random].
 */
internal object RealisticSpectra {
    const val CHANNELS = 1024
    val calibration = EnergyCalibration.TYPICAL
    private val res = EnergyResolution(0.084)

    /** Emission weights per series (relative photons per decay, secular equilibrium). */
    class Mix(
        val k: Double = 0.0, val u: Double = 0.0, val th: Double = 0.0, val cs: Double = 0.0, val am: Double = 0.0, val scatter: Double = 0.0,
        /** Extra (energy keV, photons) lines not in the library, e.g. an unmodelled Co-60 source. */
        val extra: List<Pair<Double, Double>> = emptyList(),
    )

    private fun peakEff(e: Double) = (max(e, 120.0) / 662.0).pow(-1.25) * (1 - exp(-(e / 45.0).pow(2)))

    /** Peak-to-total of a 14 mm CsI cube (≈ 0.3 at 662 keV, falling with energy). */
    private fun peakToTotal(e: Double) = min(0.85, 0.30 * (e / 662.0).pow(-0.55))

    private fun erfc(x: Double): Double {
        // Abramowitz–Stegun 7.1.26
        val t = 1.0 / (1.0 + 0.3275911 * kotlin.math.abs(x))
        val y = t * (0.254829592 + t * (-0.284496736 + t * (1.421413741 + t * (-1.453152027 + t * 1.061405429)))) * exp(-x * x)
        return if (x >= 0) y else 2 - y
    }

    /** Noise-free expected-count *shape* for a mix (arbitrary normalisation). */
    fun shape(mix: Mix): DoubleArray {
        val out = DoubleArray(CHANNELS)
        val e = DoubleArray(CHANNELS) { calibration.energyKeV(it) }
        val w = DoubleArray(CHANNELS) { calibration.keVPerChannel(it.toDouble()) }
        fun addLine(energy: Double, photons: Double) {
            if (photons <= 0) return
            val pp = photons * peakEff(energy)
            val compton = pp * (1 / peakToTotal(energy) - 1)
            val sigma = res.sigmaKeV(energy)
            val alpha = energy / 511.0
            val edge = energy * 2 * alpha / (1 + 2 * alpha)
            val bs = energy / (1 + 2 * alpha)
            val edgeSigma = res.sigmaKeV(edge) * 1.6
            // Compton shelf density: gently rising towards the edge, normalised over [0, edge].
            val shelfNorm = edge * 0.8
            for (ch in 0 until CHANNELS) {
                val en = e[ch]
                if (en <= 0) continue
                val z = (en - energy) / sigma
                var d = if (kotlin.math.abs(z) < 6) pp * exp(-0.5 * z * z) / (sigma * 2.5066) else 0.0
                val ramp = 0.6 + 0.4 * (en / edge).coerceIn(0.0, 1.0)
                d += 0.88 * compton * ramp / shelfNorm * 0.5 * erfc((en - edge) / (edgeSigma * 1.4142))
                val zb = (en - bs) / 28.0
                d += 0.12 * compton * exp(-0.5 * zb * zb) / (28.0 * 2.5066)
                out[ch] += d * w[ch]
            }
        }
        fun addSeries(s: Series, weight: Double) {
            if (weight <= 0) return
            for (l in IsotopeLibrary.linesOf(s)) addLine(l.energyKeV, l.intensity * weight)
        }
        addSeries(Series.K40, mix.k)
        addSeries(Series.U238, mix.u)
        addSeries(Series.U235, mix.u * 0.046)
        addSeries(Series.TH232, mix.th)
        addSeries(Series.CS137, mix.cs)
        addSeries(Series.AM241, mix.am)
        for ((energy, photons) in mix.extra) addLine(energy, photons)
        // Pb K x-rays (74.97 / 72.80 / 84.9 keV) from shielding/surroundings: ∝ U+Th activity.
        val xr = 0.02 * (mix.u + mix.th) + 0.004 * mix.k
        if (xr > 0) for (ch in 0 until CHANNELS) {
            for ((xe, xi) in listOf(74.97 to 1.0, 72.80 to 0.6, 84.9 to 0.35)) {
                val s = res.sigmaKeV(xe)
                val z = (e[ch] - xe) / s
                if (kotlin.math.abs(z) < 6) out[ch] += xr * xi * exp(-0.5 * z * z) / (s * 2.5066) * w[ch]
            }
        }
        // Environmental (skyshine / multiply-scattered) continuum: falling power law with a soft low-E hump.
        if (mix.scatter > 0) for (ch in 0 until CHANNELS) {
            val en = e[ch]
            if (en <= 0) continue
            out[ch] += mix.scatter * (en / 100.0).pow(-1.35) * (1 - exp(-(en / 70.0).pow(2))) * w[ch] / 100.0
        }
        // Electronic threshold roll-off.
        for (ch in 0 until CHANNELS) out[ch] *= 1 / (1 + exp(-(e[ch] - 24.0) / 3.0))
        return out
    }

    /** Expected counts for [cps] total rate over [liveS] seconds. */
    fun expected(mix: Mix, cps: Double, liveS: Double): DoubleArray {
        val s = shape(mix)
        val total = s.sum()
        return DoubleArray(CHANNELS) { s[it] / total * cps * liveS }
    }

    fun poisson(expected: DoubleArray, seed: Int): LongArray {
        val rnd = Random(seed)
        return LongArray(expected.size) { i ->
            val lam = expected[i]
            when {
                lam <= 0 -> 0L
                lam < 30 -> {
                    // Knuth
                    val l = exp(-lam)
                    var k = 0L
                    var p = 1.0
                    do { k++; p *= rnd.nextDouble() } while (p > l)
                    k - 1
                }
                else -> {
                    // Normal approximation (Box–Muller), fine for λ ≥ 30.
                    val u1 = rnd.nextDouble().coerceAtLeast(1e-12)
                    val u2 = rnd.nextDouble()
                    val z = sqrt(-2 * kotlin.math.ln(u1)) * kotlin.math.cos(2 * Math.PI * u2)
                    max(0L, kotlin.math.round(lam + sqrt(lam) * z).toLong())
                }
            }
        }
    }

    fun spectrum(expected: DoubleArray, liveS: Double, seed: Int): SpectrumData =
        SpectrumData.fromCounts(poisson(expected, seed), liveS, calibration)

    // ---- Scenarios -------------------------------------------------------------------------------

    /** Typical CZ outdoor background, ~20 cps on the RC-110. */
    val backgroundMix = Mix(k = 14.0, u = 0.8, th = 1.0, scatter = 2.2)
    const val BG_CPS = 20.0

    fun background(liveS: Double = 3600.0, seed: Int = 1) = spectrum(expected(backgroundMix, BG_CPS, liveS), liveS, seed)

    /** Field measurement of a sample = sample signal + local background at the same live time. */
    fun withBackground(sample: Mix, sampleCps: Double, liveS: Double, seed: Int): SpectrumData {
        val a = expected(sample, sampleCps, liveS)
        val b = expected(backgroundMix, BG_CPS, liveS)
        return spectrum(DoubleArray(CHANNELS) { a[it] + b[it] }, liveS, seed)
    }

    /** Uraninite / pitchblende-bearing rock from a dump, held on the detector: ~1500 cps, 10 min. */
    fun uraninite(liveS: Double = 600.0, seed: Int = 2) = withBackground(Mix(u = 1.0, th = 0.02, k = 0.05, scatter = 0.35), 1500.0, liveS, seed)

    /** Monazite sand / pebble: Th-dominated with some U, ~400 cps, 10 min. */
    fun monazite(liveS: Double = 600.0, seed: Int = 3) = withBackground(Mix(th = 1.0, u = 0.22, k = 0.03, scatter = 0.3), 400.0, liveS, seed)

    /** K-feldspar (orthoclase) block: modest K-40 signal, 30 min. */
    fun kFeldspar(liveS: Double = 1800.0, seed: Int = 4) = withBackground(Mix(k = 1.0, u = 0.004, th = 0.005, scatter = 0.25), 18.0, liveS, seed)

    /** Cs-137 check source near the detector: ~300 cps, 5 min. */
    fun cs137(liveS: Double = 300.0, seed: Int = 5) = withBackground(Mix(cs = 1.0, scatter = 0.15), 300.0, liveS, seed)

    /** A very short background accumulation: almost no counts. */
    fun lowCount(liveS: Double = 25.0, seed: Int = 6) = background(liveS, seed)
}
