package app.fieldtick.audiopulse

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * Sound-card pulse-height analysis on synthetic Cs-137 + K-40 spectra: CR-RC preamp pulses
 * (FWHM ≈ 73 µs, the ≈ 100 µs pulses of GS-PRO / Theremino front ends), negative polarity, a NaI-like
 * 7.5 % intrinsic resolution at 662 keV, through a codec model (anti-alias filter, 20 Hz coupling,
 * noise, 16 bit). Peak positions, linearity and resolution per sample rate and height estimator.
 */
class PulseHeightTest {
    private val keVFullScale = 2_500.0

    private fun pha(fs: Int, estimator: HeightEstimator) = AudioPulseConfig.defaults(InputMode.PULSE_HEIGHT_SPECTRUM)
        .copy(pha = PhaSettings(channels = 1024, estimator = estimator))

    private class Result(val fs: Int, val est: HeightEstimator, val spectrum: PhaSpectrum, val p662: SpectrumPeak, val p1461: SpectrumPeak, val polarity: Polarity)

    private fun measure(fs: Int, seconds: Double, rate: Double = 300.0): List<Result> {
        val model = GammaSpectrumModel(listOf(GammaSpectrumModel.CS137, GammaSpectrumModel.K40), resolution662 = 0.075)
        val s = SyntheticSignal(fs, 2024L + fs, Codec(noiseRms = 2e-4))
        s.add(PulseTrain(rate, ShapedPulse(30e-6), sign = -1, amplitudes = { r -> model.sample(r) / keVFullScale }))
        val procs = HeightEstimator.entries.map { AudioPulseProcessor(fs, pha(fs, it)) {} }
        val buf = FloatArray(fs / 100)
        repeat((seconds * 100).toInt()) {
            s.fill(buf)
            procs.forEach { p -> p.process(buf, buf.size) }
        }
        return procs.map { p ->
            val sp = p.spectrum()!!
            val e662 = 661.7 / keVFullScale * 1024
            val e1461 = 1460.8 / keVFullScale * 1024
            Result(fs, p.config.pha.estimator, sp, PeakFinder.refine(sp.counts, e662, 60)!!, PeakFinder.refine(sp.counts, e1461, 45)!!, p.polarity)
        }
    }

    @Test
    fun cs137AndK40PeaksAtEachSampleRate() {
        println("fs_kHz  estimator  ch662   ch1461  ratio_err%  c0_keV  FWHM662%  FWHM1461%  pileups  binned")
        val all = listOf(48_000 to 60.0, 96_000 to 40.0, 192_000 to 30.0).flatMap { (fs, secs) -> measure(fs, secs) }
        for (r in all) {
            val cal = EnergyCalibration.linear(CalibrationPeak(r.p662.centroid, 661.7), CalibrationPeak(r.p1461.centroid, 1460.8))
            val ratio = r.p1461.centroid / r.p662.centroid
            val ratioErr = pct(ratio, 1460.8 / 661.7)
            val fwhm662 = r.p662.fwhm * cal.coefficients[1] / 661.7 * 100
            val fwhm1461 = r.p1461.fwhm * cal.coefficients[1] / 1460.8 * 100
            println("%6d %10s %6.1f %8.1f %11.2f %7.1f %9.2f %10.2f %8d %7d".format(
                r.fs / 1000, r.est, r.p662.centroid, r.p1461.centroid, ratioErr, cal.coefficients[0], fwhm662, fwhm1461, r.spectrum.pileUps, r.spectrum.accepted,
            ))
            assertThat(r.polarity).isEqualTo(Polarity.NEGATIVE)
            assertWithMessage("${r.fs} ${r.est}: linearity").that(kotlin.math.abs(ratioErr)).isLessThan(2.0)
            assertWithMessage("${r.fs} ${r.est}: zero offset").that(kotlin.math.abs(cal.coefficients[0])).isLessThan(40.0)
            // Intrinsic 7.5 %: the chain may add a little, never halve it or blow it up.
            assertWithMessage("${r.fs} ${r.est}: FWHM at 662").that(fwhm662).isIn(com.google.common.collect.Range.closed(6.5, if (r.fs >= 96_000 || r.est == HeightEstimator.AREA) 9.5 else 14.0))
        }
    }

    @Test
    fun pileUpIsRejectedAtHighRates() {
        val fs = 96_000
        val low = measure(fs, 10.0, rate = 200.0).first { it.est == HeightEstimator.AREA }
        val high = measure(fs, 10.0, rate = 3_000.0).first { it.est == HeightEstimator.AREA }
        val fracLow = low.spectrum.pileUps.toDouble() / (low.spectrum.pileUps + low.spectrum.accepted)
        val fracHigh = high.spectrum.pileUps.toDouble() / (high.spectrum.pileUps + high.spectrum.accepted)
        println("pile-up rejected: 200 cps %.1f %%, 3000 cps %.1f %%; 662 keV centroid %.1f vs %.1f".format(fracLow * 100, fracHigh * 100, low.p662.centroid, high.p662.centroid))
        assertThat(fracHigh).isGreaterThan(fracLow)
        // Baseline restoration + pile-up rejection keep the peak in place despite the AC-coupling shift.
        assertThat(high.p662.centroid).isWithin(low.p662.centroid * 0.02).of(low.p662.centroid)
    }

    @Test
    fun calibrationFits() {
        val lin = EnergyCalibration.linear(CalibrationPeak(270.0, 661.7), CalibrationPeak(600.0, 1460.8))
        assertThat(lin.energyKeV(270.0)).isWithin(1e-9).of(661.7)
        assertThat(lin.channelOf(1460.8)).isWithin(1e-6).of(600.0)
        val q = EnergyCalibration.quadraticThroughOrigin(CalibrationPeak(270.0, 661.7), CalibrationPeak(600.0, 1460.8))
        assertThat(q.energyKeV(0.0)).isEqualTo(0.0)
        assertThat(q.energyKeV(600.0)).isWithin(1e-6).of(1460.8)
        val f = EnergyCalibration.fit(listOf(CalibrationPeak(30.0, 32.0), CalibrationPeak(270.0, 661.7), CalibrationPeak(600.0, 1460.8)))
        assertThat(f.coefficients).hasSize(3)
        assertThat(f.energyKeV(270.0)).isWithin(1e-6).of(661.7)
    }
}
