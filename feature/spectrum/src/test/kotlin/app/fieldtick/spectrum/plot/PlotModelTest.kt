package app.fieldtick.spectrum.plot

import app.fieldtick.signal.spectrum.EnergyCalibration
import app.fieldtick.signal.spectrum.SpectrumData
import app.fieldtick.spectrum.YUnit
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.abs
import kotlin.math.log10

class PlotModelTest {
    private val cal = EnergyCalibration(0.0, 3.0, 0.0)
    private fun flat(counts: Double, live: Double, c: EnergyCalibration = cal, n: Int = 1024) =
        SpectrumData(DoubleArray(n) { counts }, DoubleArray(n) { counts }, live, c)

    @Test fun mainInCountsIsIdentity() {
        val s = SpectrumData(DoubleArray(1024) { it.toDouble() }, DoubleArray(1024) { it.toDouble() }, 100.0, cal)
        val m = PlotModel.build(s, null, null, YUnit.COUNTS, subtract = false, smooth = false)
        assertThat(m.main.size).isEqualTo(1024)
        assertThat(m.main.values[500]).isEqualTo(500f)
        assertThat(m.main.energies[500]).isEqualTo(1500f)
        assertThat(m.subtracted).isFalse()
        assertThat(m.domainMinKeV).isEqualTo(PlotModel.MIN_ENERGY_KEV)
        assertThat(m.domainMaxKeV).isEqualTo(3069.0)
    }

    @Test fun cpsPerKeVDividesByLiveTimeAndBinWidth() {
        val m = PlotModel.build(flat(60.0, 10.0), null, null, YUnit.CPS_PER_KEV, subtract = false, smooth = false)
        // 60 counts / 10 s / 3 keV = 2 cps/keV
        assertThat(m.main.values[300].toDouble()).isWithin(1e-6).of(2.0)
        assertThat(m.logFloor).isWithin(1e-9).of(0.5 / (10.0 * 3.0))
    }

    @Test fun backgroundOverlayIsLiveTimeNormalised() {
        val rock = flat(10.0, 300.0)
        val bg = flat(120.0, 3600.0) // same rate per second as 10 counts / 300 s
        val m = PlotModel.build(rock, bg, null, YUnit.COUNTS, subtract = false, smooth = false)
        // Smoothing a flat spectrum changes nothing; overlay is scaled by 300/3600.
        assertThat(m.background!!.values[400].toDouble()).isWithin(1e-4).of(10.0)
    }

    @Test fun overlayWithDifferentCalibrationMapsByEnergy() {
        val rock = flat(30.0, 100.0) // 0.1 cps/keV
        // Snapshot recorded with 2 keV/ch, 0.1 cps/keV → 20 counts/ch over 100 s.
        val snap = flat(20.0, 100.0, EnergyCalibration(0.0, 2.0, 0.0))
        val m = PlotModel.build(rock, null, snap, YUnit.COUNTS, subtract = false, smooth = false)
        val c = m.compare!!
        val i = c.nearestIndex(900f)
        assertThat(c.energies[i]).isEqualTo(900f)
        // In the rock's counts/channel (3 keV/ch) the same density is 30 counts.
        assertThat(c.values[i].toDouble()).isWithin(1e-4).of(30.0)
    }

    @Test fun subtractionHidesBackgroundOverlayAndKeepsSigma() {
        val rock = flat(50.0, 100.0)
        val bg = flat(200.0, 1000.0)
        val m = PlotModel.build(rock, bg, null, YUnit.COUNTS, subtract = true, smooth = false)
        assertThat(m.subtracted).isTrue()
        assertThat(m.background).isNull()
        assertThat(m.main.values[100].toDouble()).isWithin(1e-6).of(30.0)
        // σ² = 50 + 0.1² · 200
        assertThat(m.rawSigma[100]).isWithin(1e-9).of(kotlin.math.sqrt(52.0))
    }

    @Test fun subtractionUnavailableForMismatchedChannels() {
        val rock = flat(50.0, 100.0)
        val bg = flat(200.0, 1000.0, n = 512)
        val m = PlotModel.build(rock, bg, null, YUnit.COUNTS, subtract = true, smooth = false)
        assertThat(m.subtracted).isFalse()
        assertThat(m.background).isNotNull()
    }

    @Test fun logValuesClipAtFloor() {
        val s = SpectrumData(DoubleArray(1024) { if (it % 2 == 0) 0.0 else 100.0 }, DoubleArray(1024) { 1.0 }, 10.0, cal)
        val m = PlotModel.build(s, null, null, YUnit.COUNTS, subtract = false, smooth = false)
        assertThat(m.main.logValues[10].toDouble()).isWithin(1e-6).of(log10(0.5))
        assertThat(m.main.logValues[11].toDouble()).isWithin(1e-6).of(2.0)
    }

    @Test fun quadraticCalibrationKeepsIncreasingEnergies() {
        // Turns over at ch ≈ 750: only the increasing branch is kept.
        val bent = EnergyCalibration(0.0, 3.0, -0.002)
        val m = PlotModel.build(flat(5.0, 10.0, bent), null, null, YUnit.COUNTS, subtract = false, smooth = false)
        val e = m.main.energies
        for (i in 1 until m.main.size) assertThat(e[i]).isGreaterThan(e[i - 1])
        assertThat(m.main.size).isLessThan(1024)
    }

    @Test fun smoothingKeepsPeakArea() {
        val counts = DoubleArray(1024) { 10.0 }.also { for (i in 195..205) it[i] += 100.0 * kotlin.math.exp(-0.5 * ((i - 200) / 2.0).let { z -> z * z }) }
        val s = SpectrumData(counts, counts.copyOf(), 10.0, cal)
        val raw = PlotModel.build(s, null, null, YUnit.COUNTS, false, smooth = false).main.values
        val sm = PlotModel.build(s, null, null, YUnit.COUNTS, false, smooth = true).main.values
        val a = (150..250).sumOf { raw[it].toDouble() }
        val b = (150..250).sumOf { sm[it].toDouble() }
        assertThat(abs(a - b) / a).isLessThan(0.01)
        assertThat(sm[200]).isLessThan(raw[200])
    }

    @Test fun lineIndexSearch() {
        val l = PlotLine(floatArrayOf(10f, 20f, 30f, 40f), FloatArray(4), FloatArray(4))
        assertThat(l.lowerIndex(5f)).isEqualTo(0)
        assertThat(l.lowerIndex(20f)).isEqualTo(1)
        assertThat(l.lowerIndex(21f)).isEqualTo(2)
        assertThat(l.lowerIndex(99f)).isEqualTo(4)
        assertThat(l.nearestIndex(24f)).isEqualTo(1)
        assertThat(l.nearestIndex(26f)).isEqualTo(2)
        assertThat(l.nearestIndex(-5f)).isEqualTo(0)
        assertThat(l.nearestIndex(99f)).isEqualTo(3)
        assertThat(PlotLine(FloatArray(0), FloatArray(0), FloatArray(0)).nearestIndex(1f)).isEqualTo(-1)
    }
}
