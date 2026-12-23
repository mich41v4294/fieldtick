package app.fieldtick.signal.spectrum

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Library matching of found peaks, with and without context from the other peaks. */
class PeakMatchingTest {
    private val res = EnergyResolution()

    private fun peakNear(peaks: List<Peak>, keV: Double) = peaks.filter { kotlin.math.abs(it.energyKeV - keV) < 25 }.maxBy { it.significance }

    @Test fun uraniniteResolves925PeakToBi214() {
        for (seed in listOf(2, 12, 22)) {
            val peaks = PeakSearch.find(RealisticSpectra.uraninite(seed = seed), res)
            val p = peakNear(peaks, 925.0)
            assertThat(p.bestMatch!!.energyKeV).isEqualTo(934.1)
            // Ac-228 911 stays a candidate (CsI can't separate them), just not the best one.
            assertThat(p.matches.map { it.energyKeV }).contains(911.2)
            // Every peak that a uranium-series line can explain is attributed to uranium (a lone Tl-208 2614 from
            // the thorium in the surroundings may still be found, and is then rightly thorium).
            val explainable = peaks.filter { p -> p.matches.any { SeriesContext.family(it.series) == Series.U238 } }
            assertThat(explainable.map { SeriesContext.family(it.bestMatch!!.series) }.toSet()).containsExactly(Series.U238)
            // 609 stays Bi-214, not Tl-208 583.
            assertThat(peakNear(peaks, 609.0).bestMatch!!.nuclide).isEqualTo("Bi-214")
        }
    }

    @Test fun monaziteKeeps911AsAc228() {
        for (seed in listOf(3, 13, 23)) {
            val peaks = PeakSearch.find(RealisticSpectra.monazite(seed = seed), res)
            assertThat(peakNear(peaks, 920.0).bestMatch!!.energyKeV).isEqualTo(911.2)
            assertThat(peakNear(peaks, 585.0).bestMatch!!.energyKeV).isEqualTo(583.2)
            assertThat(peakNear(peaks, 2614.0).bestMatch!!.energyKeV).isEqualTo(2614.5)
            assertThat(peakNear(peaks, 239.0).bestMatch!!.energyKeV).isEqualTo(238.6)
            // The weak ~66 keV peak (Th-234 from the monazite's uranium, Pb x-rays) is not a man-made Am-241 source.
            assertThat(peakNear(peaks, 66.0).bestMatch!!.nuclide).isEqualTo("Th-234")
        }
    }

    @Test fun withoutContextCloserLineWinsAtComparablePlausibility() {
        val tol = res.fwhmKeV(925.0) / 2
        // Equal support for both series: the stronger Ac-228 line is the more plausible single explanation…
        assertThat(IsotopeLibrary.match(925.7, tol).first().energyKeV).isEqualTo(911.2)
        // … but with uranium confirmed elsewhere and no thorium, Bi-214 934 wins.
        val ctx = SeriesContext.of(mapOf(Series.U238 to 40.0))
        assertThat(IsotopeLibrary.match(925.7, tol, ctx).first().energyKeV).isEqualTo(934.1)
        // Thorium confirmed: Ac-228 911.
        assertThat(IsotopeLibrary.match(925.7, tol, SeriesContext.of(mapOf(Series.TH232 to 30.0, Series.U238 to 5.0))).first().energyKeV).isEqualTo(911.2)
    }

    @Test fun closenessStillMatters() {
        // A peak right on Tl-208 583 is Tl-208 even though Bi-214 609 is stronger and within reach.
        assertThat(IsotopeLibrary.match(583.0, 30.0, sigmaKeV = res.sigmaKeV(583.0)).first().nuclide).isEqualTo("Tl-208")
        assertThat(IsotopeLibrary.match(609.0, 30.0, sigmaKeV = res.sigmaKeV(609.0)).first().nuclide).isEqualTo("Bi-214")
        // A lone ~60 keV peak is most plausibly Am-241 (36 % line) …
        assertThat(IsotopeLibrary.match(59.6, 5.0).first().nuclide).isEqualTo("Am-241")
        // … but in uranium ore (U confirmed by other peaks, no Am evidence) the 62 keV peak is Th-234.
        assertThat(IsotopeLibrary.match(61.8, 5.0, SeriesContext.of(mapOf(Series.U238 to 40.0))).first().nuclide).isEqualTo("Th-234")
        // Natural U-235 (4.6 % of U-238 activity) vs Ra-226 at 186 keV: both kept as candidates.
        assertThat(IsotopeLibrary.match(185.9, 10.0).map { it.nuclide }).containsAtLeast("Ra-226", "U-235")
    }

    @Test fun contextFromPeaksIgnoresAmbiguousOnes() {
        val bi1764 = IsotopeLibrary.lines.first { it.energyKeV == 1764.5 }
        val bi1729 = IsotopeLibrary.lines.first { it.energyKeV == 1729.6 }
        val ac911 = IsotopeLibrary.lines.first { it.energyKeV == 911.2 }
        val bi934 = IsotopeLibrary.lines.first { it.energyKeV == 934.1 }
        val ctx = SeriesContext.fromMatches(listOf(listOf(bi1764, bi1729) to 30.0, listOf(ac911, bi934) to 12.0))
        assertThat(ctx.weight(Series.U238)).isWithin(1e-9).of(1.0)
        assertThat(ctx.weight(Series.U235)).isWithin(1e-9).of(1.0)
        assertThat(ctx.weight(Series.TH232)).isLessThan(0.1)
        assertThat(ctx.weight(Series.K40)).isAtLeast(0.5) // K-40 is everywhere
        assertThat(SeriesContext.fromMatches(listOf(listOf(ac911, bi934) to 12.0))).isEqualTo(SeriesContext.NONE)
    }

    @Test fun am241CheckSourceStaysAm241InTheField() {
        // Raw spectrum (no subtraction): the background's Bi-214 peaks give the U series context support.
        for ((live, seed) in listOf(300.0 to 1, 1800.0 to 2, 3600.0 to 3)) {
            val spec = RealisticSpectra.withBackground(RealisticSpectra.Mix(am = 1.0, scatter = 0.15), 200.0, live, seed)
            val peaks = PeakSearch.find(spec, res)
            println("am live=$live: " + peaks.joinToString { "%.1f(%.0fσ)=%s".format(it.energyKeV, it.significance, it.matches.joinToString("/") { m -> m.nuclide }) })
            assertThat(peakNear(peaks, 60.0).bestMatch!!.nuclide).isEqualTo("Am-241")
        }
        // Check source laid on uranium ore: the uranium is confirmed by unambiguous Bi-214/Pb-214 peaks, but the
        // huge 60 keV peak is still Am-241 (Th-234 63 keV would need its 93 keV twin at similar strength).
        for (seed in 4..6) {
            val spec = RealisticSpectra.withBackground(RealisticSpectra.Mix(am = 1.0, u = 0.15, scatter = 0.2), 400.0, 1800.0, seed)
            val peaks = PeakSearch.find(spec, res)
            println("am+u: " + peaks.joinToString { "%.1f(%.0fσ)=%s".format(it.energyKeV, it.significance, it.matches.joinToString("/") { m -> m.nuclide }) })
            assertThat(peaks.any { p -> p.matches.isNotEmpty() && p.matches.all { SeriesContext.family(it.series) == Series.U238 } }).isTrue()
            assertThat(peakNear(peaks, 60.0).bestMatch!!.nuclide).isEqualTo("Am-241")
        }
    }

    @Test fun contextStrengthFollowsPeakSignificance() {
        val ctx = SeriesContext.of(mapOf(Series.U238 to 50.0))
        assertThat(ctx.forPeak(0.0).weight(Series.TH232)).isWithin(1e-9).of(0.05)
        assertThat(ctx.forPeak(50.0).weight(Series.TH232)).isWithin(1e-9).of(Math.sqrt(0.05))
        assertThat(ctx.forPeak(1e9).weight(Series.AM241)).isWithin(1e-3).of(1.0)
        assertThat(SeriesContext.NONE.forPeak(10.0)).isEqualTo(SeriesContext.NONE)
    }
}
