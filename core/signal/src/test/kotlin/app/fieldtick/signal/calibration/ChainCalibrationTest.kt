package app.fieldtick.signal.calibration

import app.fieldtick.signal.spectrum.EnergyCalibration
import app.fieldtick.signal.spectrum.EnergyResolution
import app.fieldtick.signal.spectrum.PeakFit
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Calibration on realistic synthetic spectra ([ChainSynth]: all chain lines, Compton continuum, escape peaks,
 * scatter, threshold, Poisson noise) — the overlaps that bias a real detector are present, unlike in [CalSynth].
 */
class ChainCalibrationTest {
    private val truth = EnergyCalibration(-6.0, 2.95, 2.0e-5)
    private val res = EnergyResolution()

    private fun capture(source: ReferenceSource, total: Double, seed: Int, cal: EnergyCalibration = truth, r: EnergyResolution = res, nonProportional: Double = 0.0) =
        ChainSynth.sample(ChainSynth.expected(ChainSynth.linesOf(source), cal, total, r, nonProportional = nonProportional > 0, nonProportionalAmplitude = nonProportional), Random(seed))

    private fun find(source: ReferenceSource, counts: DoubleArray, old: EnergyCalibration = truth) = PeakAssigner.find(counts, source, source.lines, old)

    // ---- reference data ---------------------------------------------------------------------------------

    @Test fun `every offered line is one of its source emissions and agrees with the LNHB energies pinned here to 0_05 keV`() {
        for (s in ReferenceSource.entries) for (l in s.lines) {
            val e = s.emissions.filter { abs(it.energyKeV - l.energyKeV) <= 0.05 }
            assertWithMessage("${s.id} ${l.energyKeV}").that(e).isNotEmpty()
        }
        val expected = mapOf(
            1460.8 to 1460.822, 238.6 to 238.632, 583.2 to 583.187, 911.2 to 911.20, 2614.5 to 2614.511, 186.2 to 186.211,
            295.2 to 295.224, 351.9 to 351.932, 609.3 to 609.312, 1120.3 to 1120.287, 1764.5 to 1764.494, 661.7 to 661.657, 59.5 to 59.5409,
        )
        val offered = ReferenceSource.entries.flatMap { it.lines }.map { it.energyKeV }.toSet()
        assertThat(offered).isEqualTo(expected.keys)
        for ((k, v) in expected) assertThat(k).isWithin(0.05).of(v)
    }

    // ---- crowding (predicted pull of unresolved neighbours) ---------------------------------------------

    private fun pull(source: ReferenceSource, keV: Double, r: EnergyResolution = res) =
        PeakAssigner.predictedPullKeV(source.lines.first { it.energyKeV == keV }, source.emissions, truth, r, 1024, source.disequilibria)

    @Test fun `Ac-228 911 keV is crowded by the 965-969 keV doublet at CsI resolution but not at LaBr3 resolution`() {
        assertThat(abs(pull(ReferenceSource.TH232, 911.2))).isGreaterThan(0.004 * 911.2)
        assertThat(abs(pull(ReferenceSource.TH232, 911.2, EnergyResolution(0.03)))).isLessThan(0.004 * 911.2)
    }

    @Test fun `background Bi-214 609 keV is crowded by Tl-208 583 keV and Pb-214 295-352 keV crowd each other`() {
        assertThat(abs(pull(ReferenceSource.BACKGROUND, 609.3))).isGreaterThan(0.004 * 609.3)
        for (e in listOf(295.2, 351.9)) {
            val p = pull(ReferenceSource.RA226, e)
            assertThat(!p.isFinite() || abs(p) > 0.004 * e).isTrue()
        }
    }

    @Test fun `isolated anchors are not crowded`() {
        for ((s, e) in listOf(
            ReferenceSource.TH232 to 238.6, ReferenceSource.TH232 to 583.2, ReferenceSource.TH232 to 2614.5,
            ReferenceSource.RA226 to 609.3, ReferenceSource.RA226 to 1120.3, ReferenceSource.RA226 to 1764.5,
            ReferenceSource.K40 to 1460.8, ReferenceSource.BACKGROUND to 1460.8, ReferenceSource.CS137 to 661.7, ReferenceSource.AM241 to 59.5,
        )) {
            assertWithMessage("${s.id} $e").that(abs(pull(s, e))).isLessThan(0.004 * e)
        }
        // Ra-226 186.2 keV is a composite with U-235 185.7 keV (and its 163/205 keV neighbours): a keV or two,
        // depending on radon loss or leaching, so it is not pre-selected.
        assertThat(abs(pull(ReferenceSource.RA226, 186.2))).isLessThan(0.015 * 186.2)
    }

    @Test fun `pre-selected peaks of realistic sources sit within their stated uncertainty of the true energy`() {
        // High statistics, so a bias (not noise) would show.
        for ((source, total) in listOf(ReferenceSource.TH232 to 2e6, ReferenceSource.RA226 to 2e6, ReferenceSource.BACKGROUND to 6e5, ReferenceSource.K40 to 3e5)) {
            val found = find(source, capture(source, total, 1), EnergyCalibration(-3.0, 2.95 * 1.04, 0.0))
            for (p in found.filter { it.enabled }) {
                val e = truth.energyKeV(p.channel!!)
                val sigma = sqrt((p.channelSigma!! * truth.keVPerChannel(p.channel))
                    .let { it * it } + CalibrationFitter.systematicKeV(p.line.energyKeV, p.pullKeV).let { it * it })
                assertWithMessage("${source.id} ${p.line.energyKeV}: ${e - p.line.energyKeV} keV, σ $sigma").that(abs(e - p.line.energyKeV)).isLessThan(3 * sigma)
            }
            if (source == ReferenceSource.TH232) assertThat(found.first { it.line.energyKeV == 911.2 }.note).isEqualTo(PeakNote.CROWDED)
            if (source == ReferenceSource.BACKGROUND) assertThat(found.first { it.line.energyKeV == 609.3 }.enabled).isFalse()
        }
    }

    // ---- detectors with other resolutions -----------------------------------------------------------------

    @Test fun `the resolution is measured from the capture so sharper and broader detectors are judged fairly`() {
        for (fwhm in listOf(0.03, 0.06, 0.12)) {
            val r = EnergyResolution(fwhm)
            val counts = capture(ReferenceSource.TH232, 2e6, 3, r = r)
            val found = find(ReferenceSource.TH232, counts)
            // At 12 % FWHM Tl-208 583 keV merges with 510.8 keV and Pb-212 238.6 keV with the Ac-228 lines around it.
            val strong = found.filter { it.line.energyKeV in if (fwhm > 0.1) setOf(2614.5) else setOf(238.6, 583.2, 2614.5) }
            assertWithMessage("FWHM $fwhm: ${found.map { it.line.energyKeV to it.note }}").that(strong.all { it.enabled }).isTrue()
            assertThat(found.none { it.note == PeakNote.ODD_WIDTH }).isTrue()
            val measured = PeakAssigner.measuredResolution(PeakAssigner.find(counts, ReferenceSource.TH232, ReferenceSource.TH232.lines, truth, res, 0.12), truth, res)
            assertThat(measured.fwhmAt662).isWithin(0.25 * fwhm).of(fwhm)
            // The 911 keV line is a usable anchor once the detector resolves the 969 keV doublet.
            val ac = found.first { it.line.energyKeV == 911.2 }
            if (fwhm <= 0.03) assertThat(ac.enabled).isTrue() else assertThat(ac.enabled).isFalse()
        }
    }

    // ---- statistics ----------------------------------------------------------------------------------------

    @Test fun `centroid pulls on a realistic Cs-137 capture are standard normal`() {
        val exp = ChainSynth.expected(ChainSynth.CS137, truth, 60_000.0, res)
        val c = truth.channel(661.657)!!
        val pulls = (1..300).mapNotNull { seed ->
            val counts = ChainSynth.sample(exp, Random(1000 + seed))
            val f = PeakFit.fit(counts, c, 30, res.fwhmKeV(661.7) / truth.keVPerChannel(c)) ?: return@mapNotNull null
            (f.centroid - c) / f.centroidSigma
        }
        assertThat(pulls.size).isAtLeast(295)
        val mean = pulls.average()
        val sd = sqrt(pulls.sumOf { (it - mean) * (it - mean) } / (pulls.size - 1))
        assertThat(mean).isWithin(0.2).of(0.0)
        assertThat(sd).isWithin(0.15).of(1.0)
    }

    @Test fun `end to end over many seeds the true axis lies within the propagated uncertainty`() {
        var inside = 0
        var total = 0
        var good = 0
        val pulls = ArrayList<Double>()
        repeat(40) { k ->
            val rnd = Random(500 + k)
            val cal = EnergyCalibration(-8.0 + 12 * rnd.nextDouble(), 2.8 + 0.3 * rnd.nextDouble(), 3.0e-5 * rnd.nextDouble())
            val old = EnergyCalibration(cal.a0 + 4, cal.a1 * (0.95 + 0.1 * rnd.nextDouble()), 0.0)
            val session = CalibrationSession(1024, old)
            for ((s, n) in listOf(ReferenceSource.TH232 to 4e5, ReferenceSource.RA226 to 4e5, ReferenceSource.CS137 to 1e5, ReferenceSource.K40 to 1e5)) {
                session.addCapture(s, capture(s, n, 600 + k, cal), 1200.0)
            }
            val fit = session.fit(session.suggestedDegree())!!
            if (FitWarning.LARGE_RESIDUAL !in fit.warnings && FitWarning.HIGH_CHI2 !in fit.warnings) good++
            for (ch in listOf(150.0, 300.0, 500.0, 700.0, 850.0)) {
                val d = fit.calibration.energyKeV(ch) - cal.energyKeV(ch)
                val s = fit.energySigmaKeV(ch)
                pulls += d / s
                total++
                if (abs(d) < 3 * s) inside++
            }
        }
        val mean = pulls.average()
        val sd = sqrt(pulls.sumOf { (it - mean) * (it - mean) } / (pulls.size - 1))
        println("END2END pull mean=%.3f sd=%.3f inside3σ=%.3f good=%d/40".format(mean, sd, inside.toDouble() / total, good))
        assertWithMessage("pulls ${pulls.map { "%.1f".format(it) }}").that(inside.toDouble() / total).isAtLeast(0.95)
        // The stated ± must not be optimistic; it is conservative (sd < 1) because the systematic floor of
        // 0.5 keV + 0.03 % is not present in the synthetic data.
        assertThat(sd).isLessThan(1.2)
        assertThat(good).isAtLeast(38)
    }

    @Test fun `a short capture finds nothing to trust`() {
        val counts = capture(ReferenceSource.TH232, 1500.0, 7)
        val found = find(ReferenceSource.TH232, counts)
        assertThat(found.count { it.enabled }).isAtMost(1)
        val session = CalibrationSession(1024, truth)
        session.addCapture(ReferenceSource.TH232, counts, 10.0)
        assertThat(session.fit(FitDegree.LINEAR)?.takeIf { it.warnings.isEmpty() }).isNull()
    }

    @Test fun `a peak placed on the wrong line is caught by the residual check`() {
        val session = CalibrationSession(1024, truth)
        session.addCapture(ReferenceSource.TH232, capture(ReferenceSource.TH232, 1e6, 8), 1200.0)
        session.addCapture(ReferenceSource.CS137, capture(ReferenceSource.CS137, 2e5, 9), 600.0)
        assertThat(session.fit(FitDegree.LINEAR)!!.warnings).containsNoneOf(FitWarning.LARGE_RESIDUAL, FitWarning.HIGH_CHI2)
        // The user drags the 583 keV marker onto Tl-208 510.8 keV.
        session.place(583.2, truth.channel(510.77)!!)
        val fit = session.fit(FitDegree.LINEAR)!!
        assertThat(fit.warnings).containsAnyOf(FitWarning.LARGE_RESIDUAL, FitWarning.HIGH_CHI2)
    }

    @Test fun `a scintillator's low-energy non-proportionality neither breaks the fit nor drags the MeV lines`() {
        // Light-yield excess at 59.5 keV of +6 % and +10 % over 662 keV (CsI(Tl) rises up to ~+20 % at 20 keV).
        for (amp in listOf(0.10, 0.165)) {
            val session = CalibrationSession(1024, truth)
            for ((s, n) in listOf(ReferenceSource.TH232 to 1e6, ReferenceSource.CS137 to 2e5, ReferenceSource.AM241 to 2e5, ReferenceSource.K40 to 2e5)) {
                session.addCapture(s, capture(s, n, 20 + s.ordinal, nonProportional = amp), 1200.0)
            }
            val fit = session.fit(FitDegree.QUADRATIC)!!
            session.setEnabled(59.5, false)
            val without = session.fit(FitDegree.QUADRATIC)!!
            val dev = listOf(661.657, 1460.822, 2614.511).map { e -> fit.calibration.energyKeV(truth.channel(e)!!) - e }
            val devWithout = listOf(661.657, 1460.822, 2614.511).map { e -> without.calibration.energyKeV(truth.channel(e)!!) - e }
            println("NONPROP amp=$amp warn=${fit.warnings} am=${fit.residuals.first { it.point.energyKeV == 59.5 }.residualKeV} dev=$dev without=$devWithout")
            assertWithMessage("${fit.warnings} ${fit.residuals.map { it.point.energyKeV to it.residualKeV }}")
                .that(fit.warnings).doesNotContain(FitWarning.NOT_MONOTONIC)
            for ((e, d) in listOf(661.657, 1460.822, 2614.511).zip(dev)) assertWithMessage("$e: $d keV").that(abs(d)).isLessThan(0.004 * e)
        }
    }

    // ---- extrapolation -----------------------------------------------------------------------------------

    private fun exact(vararg e: Double) = e.map { CalibrationPoint(truth.channel(it)!!, 0.1, it) }

    @Test fun `a quadratic through a narrow middle range warns about extrapolation, a wide one does not`() {
        val narrow = CalibrationFitter.fit(exact(609.3, 1120.3, 1460.8, 1764.5), FitDegree.QUADRATIC, 1024)!!
        assertThat(narrow.warnings).contains(FitWarning.NARROW_RANGE)
        val wide = CalibrationFitter.fit(exact(238.6, 583.2, 661.7, 1460.8, 2614.5), FitDegree.QUADRATIC, 1024)!!
        assertThat(wide.warnings).doesNotContain(FitWarning.NARROW_RANGE)
        // Propagated uncertainty grows outside the anchors and uses the coefficient correlations.
        assertThat(narrow.energySigmaKeV(1000.0)).isGreaterThan(narrow.energySigmaKeV(400.0))
        val naive = sqrt(narrow.coefficientSigma.withIndex().sumOf { (i, s) -> (s * Math.pow(400.0, i.toDouble())).let { it * it } })
        assertThat(narrow.energySigmaKeV(400.0)).isLessThan(naive)
    }

    // ---- robustness ----------------------------------------------------------------------------------------

    @Test fun `non-finite points give no fit instead of a crash`() {
        val pts = exact(238.6, 661.7, 2614.5) + CalibrationPoint(Double.NaN, 0.1, 1460.8)
        assertThat(CalibrationFitter.fit(pts, FitDegree.LINEAR, 1024)).isNull()
        assertThat(CalibrationFitter.fit(exact(238.6, 661.7).map { it.copy(channelSigma = Double.POSITIVE_INFINITY) }, FitDegree.LINEAR, 1024)).isNull()
    }

    @Test fun `empty, zero and NaN spectra find nothing and do not throw`() {
        for (counts in listOf(DoubleArray(1024), DoubleArray(1024) { Double.NaN }, DoubleArray(0), DoubleArray(10) { 5.0 })) {
            val found = PeakAssigner.find(counts, ReferenceSource.TH232, ReferenceSource.TH232.lines, truth)
            assertThat(found.none { it.enabled }).isTrue()
        }
    }
}
