package app.fieldtick.signal.calibration

import app.fieldtick.signal.spectrum.EnergyCalibration
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class CalibrationFitTest {
    private val true0 = CalSynth.TRUE

    private fun exactPoints(energies: List<Double>, sigmaCh: Double = 0.2) =
        energies.map { e -> CalibrationPoint(true0.channel(e)!!, sigmaCh, e) }

    @Test fun `exact quadratic data recovers the coefficients and the residuals vanish`() {
        val fit = CalibrationFitter.fit(exactPoints(listOf(59.5, 238.6, 661.7, 1460.8, 2614.5)), FitDegree.QUADRATIC, 1024)!!
        assertThat(fit.calibration.a0).isWithin(0.01).of(true0.a0)
        assertThat(fit.calibration.a1).isWithin(1e-4).of(true0.a1)
        assertThat(fit.calibration.a2).isWithin(1e-8).of(true0.a2)
        assertThat(fit.rmsResidualKeV).isLessThan(1e-6)
        assertThat(fit.rSquared).isGreaterThan(0.999999)
        assertThat(fit.ndf).isEqualTo(2)
        assertThat(fit.warnings).isEmpty()
    }

    @Test fun `a linear fit of non-linear data leaves a visible curved residual pattern`() {
        val fit = CalibrationFitter.fit(exactPoints(listOf(238.6, 661.7, 1460.8, 2614.5)), FitDegree.LINEAR, 1024)!!
        assertThat(fit.calibration.a2).isEqualTo(0.0)
        // Parabola residuals: ends have one sign, the middle the other.
        val r = fit.residuals.map { it.residualKeV }
        assertThat(r.first() * r[1] < 0 || r[1] * r.last() < 0).isTrue()
        val quad = CalibrationFitter.fit(exactPoints(listOf(238.6, 661.7, 1460.8, 2614.5)), FitDegree.QUADRATIC, 1024)!!
        assertThat(quad.rmsResidualKeV).isLessThan(fit.rmsResidualKeV)
    }

    @Test fun `coefficient uncertainty is honest over repeated noisy fits`() {
        val rnd = Random(5)
        val e = listOf(238.6, 583.2, 661.7, 911.2, 1460.8, 1764.5, 2614.5)
        var inside = 0
        val runs = 300
        repeat(runs) {
            val pts = e.map { en ->
                val ch = true0.channel(en)!!
                CalibrationPoint(ch + 0.3 * (rnd.nextDouble() + rnd.nextDouble() + rnd.nextDouble() - 1.5) * 2, 0.3, en)
            }
            val fit = CalibrationFitter.fit(pts, FitDegree.QUADRATIC, 1024)!!
            if (abs(fit.calibration.a1 - true0.a1) < 2 * fit.coefficientSigma[1]) inside++
        }
        // ~95 % for honest 2σ; allow for the systematic floor making it conservative.
        assertThat(inside.toDouble() / runs).isAtLeast(0.9)
    }

    @Test fun `too few points yield no fit and exactly determined fits warn`() {
        assertThat(CalibrationFitter.fit(exactPoints(listOf(661.7)), FitDegree.LINEAR, 1024)).isNull()
        assertThat(CalibrationFitter.fit(exactPoints(listOf(661.7, 1460.8)), FitDegree.QUADRATIC, 1024)).isNull()
        val two = CalibrationFitter.fit(exactPoints(listOf(661.7, 1460.8)), FitDegree.LINEAR, 1024)!!
        assertThat(two.warnings).contains(FitWarning.FEW_POINTS)
        assertThat(two.ndf).isEqualTo(0)
        val dup = listOf(CalibrationPoint(100.0, 0.2, 100.0), CalibrationPoint(100.0, 0.2, 200.0))
        assertThat(CalibrationFitter.fit(dup, FitDegree.LINEAR, 1024)).isNull()
    }

    @Test fun `a wrong line assignment is detected as a poor fit`() {
        val pts = exactPoints(listOf(238.6, 583.2, 661.7, 911.2, 1460.8, 2614.5))
            .map { if (it.energyKeV == 911.2) it.copy(energyKeV = 969.0) else it } // doublet picked wrongly
        val fit = CalibrationFitter.fit(pts, FitDegree.LINEAR, 1024)!!
        assertThat(fit.warnings).containsAnyOf(FitWarning.LARGE_RESIDUAL, FitWarning.HIGH_CHI2)
        assertThat(fit.good).isFalse()
    }

    @Test fun `peaks bunched at one end warn about extrapolation`() {
        val fit = CalibrationFitter.fit(exactPoints(listOf(583.2, 609.3, 661.7, 727.3)), FitDegree.LINEAR, 1024)!!
        assertThat(fit.warnings).contains(FitWarning.NARROW_RANGE)
    }

    @Test fun `a fit whose energy axis decreases is flagged`() {
        val pts = listOf(CalibrationPoint(100.0, 0.2, 2000.0), CalibrationPoint(300.0, 0.2, 1000.0), CalibrationPoint(500.0, 0.2, 100.0))
        val fit = CalibrationFitter.fit(pts, FitDegree.LINEAR, 1024)!!
        assertThat(fit.warnings).contains(FitWarning.NOT_MONOTONIC)
    }

    // ---- whole pipeline on noisy synthetic spectra ----------------------------------------------------

    private val old = EnergyCalibration(-3.0, 2.95 * 1.05, 0.0) // a 5 % gain error the user wants to fix

    @Test fun `thorium and uranium sources recover the true calibration end to end`() {
        val rnd = Random(11)
        val th = CalSynth.capture(ReferenceSource.TH232, 6000.0, 150.0, rnd)
        val ra = CalSynth.capture(ReferenceSource.RA226, 6000.0, 150.0, rnd)
        val cs = CalSynth.capture(ReferenceSource.CS137, 8000.0, 150.0, rnd)
        val peaks = PeakAssigner.merge(
            listOf(
                PeakAssigner.find(th, ReferenceSource.TH232, ReferenceSource.TH232.lines, old, CalSynth.resolution),
                PeakAssigner.find(ra, ReferenceSource.RA226, ReferenceSource.RA226.lines, old, CalSynth.resolution),
                PeakAssigner.find(cs, ReferenceSource.CS137, ReferenceSource.CS137.lines, old, CalSynth.resolution),
            ),
        )
        // The 295/352 keV doublet overlaps at scintillator resolution: found, but not pre-selected.
        assertThat(peaks.filter { it.line.energyKeV == 295.2 || it.line.energyKeV == 351.9 }.map { it.note }).containsExactly(PeakNote.CROWDED, PeakNote.CROWDED)
        val used = peaks.filter { it.enabled }
        assertThat(used.size).isAtLeast(6)
        val fit = CalibrationFitter.fit(used.mapNotNull { it.point }, FitDegree.QUADRATIC, 1024)!!
        // Inside the range the peaks anchor (239 keV and up); below the lowest line the axis is an extrapolation.
        for (ch in listOf(100.0, 300.0, 600.0, 790.0)) {
            assertThat(fit.calibration.energyKeV(ch)).isWithin(2.0 + 0.002 * true0.energyKeV(ch)).of(true0.energyKeV(ch))
        }
        assertThat(fit.rmsResidualKeV).isLessThan(3.0)
        assertThat(fit.warnings).containsNoneOf(FitWarning.LARGE_RESIDUAL, FitWarning.NOT_MONOTONIC)
    }

    @Test fun `every found centroid lies within its stated uncertainty of the truth`() {
        val rnd = Random(12)
        val th = CalSynth.capture(ReferenceSource.TH232, 9000.0, 100.0, rnd)
        val found = PeakAssigner.find(th, ReferenceSource.TH232, ReferenceSource.TH232.lines, old, CalSynth.resolution)
        for (p in found.filter { it.fit != null }) {
            val truth = true0.channel(p.line.energyKeV)!!
            assertThat(abs(p.channel!! - truth)).isLessThan(5 * p.channelSigma!! + 0.1)
        }
        assertThat(found.count { it.fit != null }).isAtLeast(3)
    }

    @Test fun `no peaks are invented in a source-free spectrum and weak lines are not preselected`() {
        val rnd = Random(13)
        val bg = CalSynth.sample(CalSynth.expected(emptyMap(), 40.0), rnd)
        val found = PeakAssigner.find(bg, ReferenceSource.CS137, ReferenceSource.CS137.lines, old, CalSynth.resolution)
        assertThat(found.filter { it.enabled }).isEmpty()
    }

    @Test fun `manual adjustment seeds a fit near the tapped channel and keeps a fallback sigma`() {
        val rnd = Random(14)
        val cs = CalSynth.capture(ReferenceSource.CS137, 8000.0, 150.0, rnd)
        val truth = true0.channel(661.7)!!
        val p = PeakAssigner.refit(cs, ReferenceSource.CS137, ReferenceSource.CS137.lines.first(), truth + 4, old, CalSynth.resolution)
        assertThat(p.manual).isTrue()
        assertThat(p.enabled).isTrue()
        assertThat(p.channel!!).isWithin(1.0).of(truth)
        val flat = DoubleArray(1024)
        val q = PeakAssigner.refit(flat, null, ReferenceSource.CS137.lines.first(), 200.0, old, CalSynth.resolution)
        assertThat(q.channel).isEqualTo(200.0)
        assertThat(q.channelSigma!!).isGreaterThan(1.0)
    }

    @Test fun `k40 drift check reads the offset of a shifted axis`() {
        val rnd = Random(15)
        val bg = CalSynth.sample(CalSynth.expected(mapOf(1460.8 to 2500.0), 60.0), rnd)
        val ok = DriftCheck.measure(bg, true0, CalSynth.resolution)!!
        assertThat(abs(ok.offsetKeV)).isLessThan(6.0)
        assertThat(ok.drifted).isFalse()
        val shifted = EnergyCalibration(true0.a0, true0.a1 * 1.03, true0.a2)
        val d = DriftCheck.measure(bg, shifted, CalSynth.resolution)!!
        assertThat(d.offsetKeV).isGreaterThan(30.0)
        assertThat(d.drifted).isTrue()
        assertThat(DriftCheck.measure(CalSynth.sample(DoubleArray(1024) { 20.0 }, rnd), true0, CalSynth.resolution)).isNull()
    }

    @Test fun `combined lines keep one entry per energy`() {
        val lines = ReferenceSource.combinedLines(listOf(ReferenceSource.K40, ReferenceSource.BACKGROUND))
        assertThat(lines.count { it.energyKeV == 1460.8 }).isEqualTo(1)
        assertThat(lines.map { it.energyKeV }).isInOrder()
    }
}
