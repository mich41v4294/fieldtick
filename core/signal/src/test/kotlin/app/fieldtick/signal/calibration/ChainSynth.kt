package app.fieldtick.signal.calibration

import app.fieldtick.signal.spectrum.EnergyCalibration
import app.fieldtick.signal.spectrum.EnergyResolution
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

/**
 * Realistic synthetic sources for calibration tests: *every* gamma line of the decay chain with ≥ ~0.5 % emission
 * probability (not only the calibration anchors), so overlapping neighbours bias single-peak fits the way they do on
 * a real detector. Emission probabilities (photons per decay of the chain head, secular equilibrium) from the
 * LNHB/DDEP "Nucleide-Lara" tables (lnhb.fr/nuclides/<nuclide>.lara.txt): Ac-228, Pb-212, Ra-224, Bi-212, Tl-208
 * (× 0.3594 Bi-212 → Tl-208 branch), Ra-226, Pb-214, Bi-214, Th-234, Pa-234m, U-235 (× 0.046 natural activity
 * ratio), K-40, Cs-137, Am-241.
 *
 * Detector: 1024-channel CsI(Tl) with √E resolution ([resolution], 8.4 % at 662 keV by default), a small-crystal
 * peak efficiency and peak-to-total, a Compton shelf with a smeared edge, a backscatter bump, single/double escape
 * peaks above 1.5 MeV, an environmental scatter continuum and the electronic threshold roll-off.
 */
internal object ChainSynth {
    const val CHANNELS = 1024

    data class Line(val energyKeV: Double, val photons: Double)

    private fun l(e: Double, p: Double) = Line(e, p / 100.0)

    private const val TL = 0.3594

    val TH232: List<Line> = listOf(
        // Ac-228
        l(129.07, 2.42), l(209.25, 3.89), l(270.24, 3.46), l(328.00, 2.95), l(338.32, 11.27), l(409.46, 1.92),
        l(463.00, 4.40), l(794.95, 4.25), l(835.71, 1.61), l(840.38, 0.91), l(904.19, 0.77), l(911.20, 25.8),
        l(964.77, 4.99), l(968.97, 15.8), l(1495.9, 0.86), l(1588.2, 3.22), l(1630.6, 1.51),
        // Pb-212, Ra-224, Bi-212 (incl. Bi K x-rays after Pb-212 decay)
        l(77.11, 16.6), l(74.82, 9.9), l(87.35, 5.7), l(238.632, 43.26), l(300.089, 3.24), l(240.986, 4.12),
        l(727.33, 6.67), l(785.37, 1.10), l(1620.5, 1.47),
        // Tl-208
        l(2614.511, 99.755 * TL), l(583.187, 85.0 * TL), l(510.77, 22.5 * TL), l(860.53, 12.4 * TL),
        l(277.37, 6.6 * TL), l(763.45, 1.8 * TL), l(252.71, 0.78 * TL),
    )

    val U238: List<Line> = listOf(
        // Th-234, Pa-234m, Ra-226, U-235 (natural U: 0.046 × U-238 activity)
        l(63.29, 3.75), l(92.38, 2.18), l(92.80, 2.15), l(766.36, 0.323), l(1001.03, 0.847), l(186.211, 3.555),
        l(185.720, 57.0 * 0.046), l(143.77, 10.94 * 0.046), l(163.36, 5.08 * 0.046), l(205.32, 5.02 * 0.046),
        // Pb-214 (+ Bi K x-rays)
        l(77.11, 10.5), l(74.82, 6.3), l(87.35, 3.6), l(241.997, 7.268), l(258.87, 0.53), l(295.224, 18.414),
        l(351.932, 35.60), l(785.96, 1.064), l(839.04, 0.587),
        // Bi-214
        l(609.312, 45.49), l(665.453, 1.530), l(768.356, 4.892), l(806.174, 1.262), l(934.061, 3.10), l(1120.287, 14.91),
        l(1155.19, 1.635), l(1238.111, 5.831), l(1280.96, 1.435), l(1377.669, 3.968), l(1401.50, 1.330), l(1407.98, 2.389),
        l(1509.228, 2.128), l(1661.28, 1.048), l(1729.595, 2.844), l(1764.494, 15.31), l(1847.420, 2.025),
        l(2118.55, 1.158), l(2204.21, 4.913), l(2447.86, 1.548),
    )

    val K40: List<Line> = listOf(l(1460.822, 10.66))
    val CS137: List<Line> = listOf(l(661.657, 85.1), l(32.19, 3.66), l(31.82, 1.99), l(36.45, 1.35))
    val AM241: List<Line> = listOf(l(59.5409, 35.92), l(26.3446, 2.31))

    /** Lines of a [ReferenceSource] as it is really measured (background = K + U + Th of soil). */
    fun linesOf(source: ReferenceSource): List<Line> = when (source) {
        ReferenceSource.TH232 -> TH232
        ReferenceSource.RA226 -> U238
        ReferenceSource.K40 -> K40
        ReferenceSource.CS137 -> CS137
        ReferenceSource.AM241 -> AM241
        ReferenceSource.BACKGROUND -> K40.map { it.copy(photons = it.photons * 8) } + U238.map { it.copy(photons = it.photons * 0.6) } + TH232.map { it.copy(photons = it.photons * 0.7) }
    }

    private fun peakEff(e: Double) = (max(e, 120.0) / 662.0).pow(-1.25) * (1 - exp(-(e / 45.0).pow(2)))
    private fun peakToTotal(e: Double) = min(0.85, 0.30 * (e / 662.0).pow(-0.55))

    private fun erfc(x: Double): Double {
        val t = 1.0 / (1.0 + 0.3275911 * abs(x))
        val y = t * (0.254829592 + t * (-0.284496736 + t * (1.421413741 + t * (-1.453152027 + t * 1.061405429)))) * exp(-x * x)
        return if (x >= 0) y else 2 - y
    }

    /**
     * Expected counts per channel for [lines] measured through the true energy axis [cal], normalised so the
     * whole spectrum holds [totalCounts] counts; [scatter] adds the environmental continuum (fraction of total).
     */
    fun expected(
        lines: List<Line>,
        cal: EnergyCalibration,
        totalCounts: Double,
        resolution: EnergyResolution = EnergyResolution(),
        scatter: Double = 0.3,
        nonProportional: Boolean = false,
        /** Relative light-yield excess at low energy for [nonProportional] (≈ the excess at 60 keV × 1.65). */
        nonProportionalAmplitude: Double = 0.10,
    ): DoubleArray {
        val out = DoubleArray(CHANNELS)
        // Channel edges in energy (channel i spans i−½ … i+½, as the centroid convention assumes).
        val eLo = DoubleArray(CHANNELS) { cal.energyKeV(it - 0.5) }
        val eHi = DoubleArray(CHANNELS) { cal.energyKeV(it + 0.5) }
        fun deposit(f: (Double) -> Double) {
            // Midpoint integral over each channel's energy span with 4 sub-steps.
            for (ch in 0 until CHANNELS) {
                val w = eHi[ch] - eLo[ch]
                if (w <= 0) continue
                var s = 0.0
                for (k in 0 until 4) s += f(eLo[ch] + (k + 0.5) * w / 4)
                out[ch] += s * w / 4
            }
        }
        fun gauss(e: Double, mu: Double, sigma: Double): Double {
            val z = (e - mu) / sigma
            return if (abs(z) < 7) exp(-0.5 * z * z) / (sigma * 2.5066282746) else 0.0
        }
        for (line in lines) {
            val energy = line.energyKeV
            // Scintillator non-proportionality: the light (and so the channel) of a full-energy event is that of a
            // slightly different energy. CsI(Tl): ~ +8 % relative light yield at 60 keV, ~ +2 % at 300 keV vs 662 keV.
            val a = nonProportionalAmplitude
            val seen = if (nonProportional) energy * (1 + a * exp(-energy / 120.0) - a * exp(-662.0 / 120.0)) else energy
            val pp = line.photons * peakEff(energy)
            val compton = pp * (1 / peakToTotal(energy) - 1)
            val sigma = resolution.sigmaKeV(seen)
            val alpha = energy / 511.0
            val edge = energy * 2 * alpha / (1 + 2 * alpha)
            val bs = energy / (1 + 2 * alpha)
            val edgeSigma = resolution.sigmaKeV(edge) * 1.6
            deposit { e ->
                if (e <= 0) 0.0 else {
                    var d = pp * gauss(e, seen, sigma)
                    val ramp = 0.6 + 0.4 * (e / edge).coerceIn(0.0, 1.0)
                    d += 0.88 * compton * ramp / (edge * 0.8) * 0.5 * erfc((e - edge) / (edgeSigma * 1.4142))
                    d += 0.12 * compton * gauss(e, bs, 28.0)
                    if (energy > 1500) {
                        d += 0.03 * pp * gauss(e, energy - 511, resolution.sigmaKeV(energy - 511))
                        d += 0.015 * pp * gauss(e, energy - 1022, resolution.sigmaKeV(energy - 1022))
                    }
                    d
                }
            }
        }
        val lineTotal = out.sum()
        if (scatter > 0) {
            val sc = DoubleArray(CHANNELS)
            for (ch in 0 until CHANNELS) {
                val e = cal.energyKeV(ch.toDouble())
                if (e > 0) sc[ch] = (e / 100.0).pow(-1.35) * (1 - exp(-(e / 70.0).pow(2))) * (eHi[ch] - eLo[ch])
            }
            val k = scatter / (1 - scatter) * lineTotal / sc.sum()
            for (ch in 0 until CHANNELS) out[ch] += k * sc[ch]
        }
        for (ch in 0 until CHANNELS) out[ch] *= 1 / (1 + exp(-(cal.energyKeV(ch.toDouble()) - 24.0) / 3.0))
        val norm = totalCounts / out.sum()
        for (ch in 0 until CHANNELS) out[ch] *= norm
        return out
    }

    fun sample(expected: DoubleArray, rnd: Random): DoubleArray = DoubleArray(expected.size) { CalSynth.poisson(expected[it], rnd).toDouble() }
}
