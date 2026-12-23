package app.fieldtick.signal.spectrum

import app.fieldtick.signal.Poisson
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Synthetic spectra, built independently of the classifier's own template code (different efficiency
 * exponent, explicit Compton-like continuum, Poisson noise).
 */
internal object Synth {
    val cal = EnergyCalibration.TYPICAL
    val res = EnergyResolution()

    /** Expected counts per channel for [activities] (photons emitted per series parent, arbitrary scale). */
    fun expected(activities: Map<Series, Double>, continuum: Double, effExp: Double = -1.1): DoubleArray {
        val out = DoubleArray(1024)
        for ((series, act) in activities) for (line in IsotopeLibrary.linesOf(series)) {
            val amp = act * line.intensity * (maxOf(line.energyKeV, 100.0) / 662.0).pow(effExp)
            val s = res.sigmaKeV(line.energyKeV)
            for (ch in 0 until 1024) {
                val e = cal.energyKeV(ch)
                val z = (e - line.energyKeV) / s
                if (z * z < 50) out[ch] += amp * cal.keVPerChannel(ch.toDouble()) * exp(-0.5 * z * z) / (s * 2.5066)
            }
            // Compton continuum: flat up to the Compton edge, a crude but realistic nuisance.
            val edge = line.energyKeV * (1 - 1 / (1 + 2 * line.energyKeV / 511.0))
            for (ch in 0 until 1024) {
                val e = cal.energyKeV(ch)
                if (e in 30.0..edge) out[ch] += amp * 2.5 * cal.keVPerChannel(ch.toDouble()) / edge
            }
        }
        for (ch in 0 until 1024) {
            val e = maxOf(cal.energyKeV(ch), 20.0)
            out[ch] += continuum * exp(-e / 400.0)
        }
        return out
    }

    fun sample(expected: DoubleArray, seed: Long, liveTimeS: Double = 600.0): SpectrumData {
        val p = Poisson(Random(seed))
        return SpectrumData.fromCounts(LongArray(expected.size) { p.next(expected[it]) }, liveTimeS, cal)
    }
}

class SpectrumTest {
    private val cal = EnergyCalibration(-5.0, 2.9, 3e-5)

    @Test
    fun energyChannelRoundTrip() {
        for (ch in listOf(0.0, 1.5, 100.0, 512.25, 1023.0)) {
            assertThat(cal.channel(cal.energyKeV(ch))!!).isWithin(1e-6).of(ch)
        }
        val linear = EnergyCalibration(0.0, 3.0, 0.0)
        assertThat(linear.channel(662.0)!!).isWithin(1e-9).of(662.0 / 3)
        // Concave calibration: choose the increasing branch.
        val concave = EnergyCalibration(0.0, 3.0, -1e-4)
        assertThat(concave.channel(concave.energyKeV(800.0))!!).isWithin(1e-6).of(800.0)
        assertThat(EnergyCalibration(0.0, -1.0, 0.0).channel(10.0)).isNull()
        assertThat(EnergyCalibration(0.0, 1.0, -1.0).channel(1e6)).isNull()
    }

    @Test
    fun resolutionScalesWithSqrtEnergy() {
        val r = EnergyResolution()
        assertThat(r.fwhmKeV(662.0)).isWithin(1e-9).of(0.084 * 662)
        assertThat(r.fwhmKeV(4 * 662.0)).isWithin(1e-9).of(2 * 0.084 * 662)
        assertThat(r.fwhmKeV(2614.0) / 2614.0).isLessThan(0.084)
    }

    @Test
    fun roiNetIsExactOnLinearContinuum() {
        // Linear continuum + a box "peak" of 1000 counts in channels 200..209.
        val counts = LongArray(1024) { 100L + it / 4 }
        for (ch in 200..209) counts[ch] += 100
        val spec = SpectrumData.fromCounts(counts, 100.0, EnergyCalibration(0.0, 1.0, 0.0))
        val r = RoiAnalysis.net(spec, RoiSpec(199.5, 210.5, 180.0..195.0, 215.0..230.0))
        assertThat(r.available).isTrue()
        assertThat(r.net).isWithin(1.0).of(1000.0)
        assertThat(r.netSigma).isGreaterThan(sqrt(r.gross))
        assertThat(r.netCps(100.0)).isWithin(0.01).of(10.0)
        assertThat(r.significance).isGreaterThan(10.0)
    }

    @Test
    fun roiOutsideRangeIsUnavailable() {
        val spec = SpectrumData.fromCounts(LongArray(1024) { 10 }, 10.0, EnergyCalibration(0.0, 2.5, 0.0)) // max 2557 keV
        val th = RoiAnalysis.net(spec, 2410.0, 2810.0)
        assertThat(th.available).isFalse()
        assertThat(th.significance).isEqualTo(0.0)
        // One band outside → flat continuum from the other.
        val r = RoiAnalysis.net(spec, RoiSpec(2400.0, 2500.0, 2300.0..2390.0, 2600.0..2700.0))
        assertThat(r.available).isTrue()
        assertThat(r.net).isWithin(1e-9).of(0.0)
    }

    @Test
    fun backgroundSubtractionScalesByLiveTime() {
        val sample = SpectrumData.fromCounts(LongArray(1024) { 30 }, 300.0, cal)
        val bg = SpectrumData.fromCounts(LongArray(1024) { 60 }, 3000.0, cal)
        val net = sample.subtractBackground(bg)
        assertThat(net.counts[100]).isWithin(1e-9).of(24.0)
        assertThat(net.variance[100]).isWithin(1e-9).of(30.0 + 0.01 * 60.0)
        assertThat(net.liveTimeS).isEqualTo(300.0)
    }

    @Test
    fun peakSearchFindsCs137AndK40() {
        val exp = Synth.expected(mapOf(Series.CS137 to 5000.0, Series.K40 to 40_000.0), continuum = 200.0)
        val spec = Synth.sample(exp, 1)
        val peaks = PeakSearch.find(spec)
        val cs = peaks.firstOrNull { it.bestMatch?.nuclide == "Cs-137" }
        val k = peaks.firstOrNull { it.bestMatch?.nuclide == "K-40" }
        assertThat(cs).isNotNull()
        assertThat(cs!!.energyKeV).isWithin(10.0).of(661.7)
        assertThat(k).isNotNull()
        assertThat(k!!.energyKeV).isWithin(20.0).of(1460.8)
        // No peaks in a featureless spectrum.
        val flat = Synth.sample(Synth.expected(emptyMap(), continuum = 200.0), 2)
        assertThat(PeakSearch.find(flat)).isEmpty()
    }

    @Test
    fun libraryMatchPrefersNearbyPrimaryLines() {
        val m = IsotopeLibrary.match(612.0, 25.0)
        assertThat(m.first().nuclide).isEqualTo("Bi-214")
        assertThat(IsotopeLibrary.match(2614.0, 10.0).single().nuclide).isEqualTo("Tl-208")
        assertThat(IsotopeLibrary.primaryLines.map { it.energyKeV }).containsAtLeast(1460.8, 609.3, 2614.5, 661.7, 59.5)
    }

    private fun classify(acts: Map<Series, Double>, seed: Long, continuum: Double = 300.0, live: Double = 600.0): IsotopeHint {
        val spec = Synth.sample(Synth.expected(acts, continuum), seed, live)
        return IsotopeClassifier.classify(spec).also { h ->
            println("$acts seed=$seed → ${h.hint} ${h.confidence} χ²/dof=${"%.2f".format(h.reducedChiSquare)} " +
                h.components.joinToString { "${it.series}=${"%.2f".format(it.share)}±${"%.2f".format(it.shareSigma)} (${"%.1f".format(it.significance)}σ)" })
        }
    }

    @Test
    fun classifiesUraniumOre() {
        for (seed in 1L..5L) {
            val h = classify(mapOf(Series.U238 to 20_000.0, Series.K40 to 2_000.0), seed)
            assertThat(h.hint).isEqualTo(SourceHint.URANIUM)
            assertThat(h.confidence).isAnyOf(HintConfidence.MEDIUM, HintConfidence.HIGH)
            assertThat(h.component(Series.U238)!!.share).isGreaterThan(0.6)
            assertThat(h.windows.uranium.significance).isGreaterThan(3.0)
        }
    }

    @Test
    fun classifiesThoriumOre() {
        for (seed in 1L..5L) {
            val h = classify(mapOf(Series.TH232 to 20_000.0, Series.K40 to 2_000.0), seed)
            assertThat(h.hint).isEqualTo(SourceHint.THORIUM)
            assertThat(h.confidence).isAnyOf(HintConfidence.MEDIUM, HintConfidence.HIGH)
            assertThat(h.component(Series.TH232)!!.share).isGreaterThan(0.6)
            assertThat(h.windows.thorium.significance).isGreaterThan(3.0)
        }
    }

    @Test
    fun classifiesPotassiumCesiumAndMixed() {
        assertThat(classify(mapOf(Series.K40 to 100_000.0), 7).hint).isEqualTo(SourceHint.POTASSIUM)
        assertThat(classify(mapOf(Series.CS137 to 20_000.0, Series.U238 to 1_000.0), 8).hint).isEqualTo(SourceHint.CESIUM_137)
        val mixed = classify(mapOf(Series.U238 to 15_000.0, Series.TH232 to 15_000.0), 9)
        assertThat(mixed.hint).isEqualTo(SourceHint.URANIUM_THORIUM)
        val shares = mixed.components.sumOf { it.share }
        assertThat(shares).isWithin(1e-9).of(1.0)
    }

    @Test
    fun insufficientDataIsSaidSo() {
        val h = classify(mapOf(Series.U238 to 30.0), 10, continuum = 5.0, live = 60.0)
        assertThat(h.confidence).isAnyOf(HintConfidence.INSUFFICIENT, HintConfidence.LOW)
        val empty = IsotopeClassifier.classify(SpectrumData.fromCounts(LongArray(1024), 10.0, EnergyCalibration.TYPICAL))
        assertThat(empty.hint).isEqualTo(SourceHint.NONE)
        assertThat(empty.confidence).isEqualTo(HintConfidence.INSUFFICIENT)
    }

    @Test
    fun classifierWorksOnBackgroundSubtractedSpectrum() {
        val bgExp = Synth.expected(mapOf(Series.K40 to 3000.0, Series.U238 to 1500.0, Series.TH232 to 1500.0), continuum = 300.0)
        val bg = Synth.sample(bgExp.map { it * 6 }.toDoubleArray(), 11, liveTimeS = 3600.0)
        val oreExp = Synth.expected(mapOf(Series.U238 to 12_000.0), continuum = 0.0)
        val sample = Synth.sample(DoubleArray(1024) { bgExp[it] + oreExp[it] }, 12, liveTimeS = 600.0)
        val h = IsotopeClassifier.classify(sample.subtractBackground(bg))
        assertThat(h.hint).isEqualTo(SourceHint.URANIUM)
    }
}
