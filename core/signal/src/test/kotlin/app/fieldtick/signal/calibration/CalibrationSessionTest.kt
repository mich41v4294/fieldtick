package app.fieldtick.signal.calibration

import app.fieldtick.signal.spectrum.EnergyCalibration
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class CalibrationSessionTest {
    private val true0 = CalSynth.TRUE
    private val old = EnergyCalibration(-3.0, 2.95 * 1.05, 0.0)

    /** A detector that keeps accumulating: each [advance] adds counts for [seconds] of the current source mix. */
    private class SimDetector(val rnd: Random, background: DoubleArray) {
        var counts = LongArray(CalSynth.CHANNELS)
        var durationS = 0.0
        var perSecond: DoubleArray = background
        fun advance(seconds: Double) {
            for (i in counts.indices) counts[i] += CalSynth.poisson(perSecond[i] * seconds, rnd)
            durationS += seconds
        }
        fun reset() { counts = LongArray(CalSynth.CHANNELS); durationS = 0.0 }
        fun reading() = SpectrumReading(counts.copyOf(), durationS)
    }

    private fun rate(source: ReferenceSource, areaPerSecond: Double): DoubleArray =
        CalSynth.expected(source.lines.associate { it.energyKeV to areaPerSecond }, 0.3)

    private fun newSession(maxDegree: Int = 2) = CalibrationSession(CalSynth.CHANNELS, old, CalSynth.resolution, maxDegree)

    @Test fun `a capture is the difference to its start, so earlier accumulation does not count`() {
        val det = SimDetector(Random(1), CalSynth.expected(emptyMap(), 0.3))
        det.advance(600.0) // earlier background accumulation
        val session = newSession()
        session.startCapture(ReferenceSource.CS137, det.reading())
        det.perSecond = rate(ReferenceSource.CS137, 6.0)
        var last: CaptureProgress? = null
        repeat(6) { det.advance(10.0); last = session.update(det.reading()) }
        val p = last!!
        assertThat(p.elapsedS).isWithin(1e-9).of(60.0)
        assertThat(p.windowCounts).isGreaterThan(200L)
        // ~360 net counts in the peak, far less than what the 600 s of background alone put in the whole spectrum.
        assertThat(p.totalCounts).isLessThan(det.counts.sum())
        assertThat(p.anchorSignificance).isNotNull()
    }

    @Test fun `a channel count change during a capture is reported and leaves the capture untouched`() {
        val det = SimDetector(Random(11), rate(ReferenceSource.CS137, 5.0))
        val session = newSession()
        session.startCapture(ReferenceSource.CS137, det.reading())
        repeat(3) { det.advance(10.0); session.update(det.reading()) }
        val before = session.update(det.reading())!!
        assertThat(before.channelsChangedTo).isNull()
        // The detector is switched to 256 channels: the read cannot be compared with the capture.
        val changed = session.update(SpectrumReading(LongArray(256) { 1000L }, det.durationS + 10.0))!!
        assertThat(changed.channelsChangedTo).isEqualTo(256)
        assertThat(changed.totalCounts).isEqualTo(before.totalCounts)
        assertThat(changed.elapsedS).isWithin(1e-9).of(before.elapsedS)
        // Back at the old size the capture continues where it was.
        det.advance(10.0)
        val after = session.update(det.reading())!!
        assertThat(after.channelsChangedTo).isNull()
        assertThat(after.totalCounts).isAtLeast(before.totalCounts)
    }

    @Test fun `progress reaches ready as the peak builds up`() {
        val det = SimDetector(Random(2), rate(ReferenceSource.CS137, 5.0))
        val session = newSession()
        session.startCapture(ReferenceSource.CS137, det.reading())
        val fractions = ArrayList<Double>()
        var ready = false
        repeat(60) { det.advance(10.0); session.update(det.reading())!!.let { fractions += it.fraction; if (it.ready) ready = true } }
        assertThat(ready).isTrue()
        assertThat(fractions.first()).isLessThan(fractions.last())
    }

    @Test fun `a detector reset during a capture keeps the counts gathered so far and never produces negative counts`() {
        val det = SimDetector(Random(3), rate(ReferenceSource.CS137, 5.0))
        val session = newSession()
        det.advance(30.0)
        session.startCapture(ReferenceSource.CS137, det.reading())
        det.advance(60.0)
        assertThat(session.update(det.reading())!!.restarted).isFalse()
        det.reset()
        det.advance(20.0)
        val p = session.update(det.reading())!!
        assertThat(p.restarted).isTrue()
        // 60 s before the reset are kept; the reset spectrum started from zero, so its 20 s count too.
        assertThat(p.elapsedS).isWithin(1e-9).of(80.0)
        det.advance(100.0)
        val q = session.update(det.reading())!!
        assertThat(q.restarted).isTrue() // stays visible for the rest of the capture
        assertThat(q.elapsedS).isWithin(1e-9).of(180.0)
        val peaks = session.finishCapture()
        assertThat(peaks.single().channel).isWithin(1.5).of(true0.channel(661.7)!!)
        assertThat(session.capture(ReferenceSource.CS137)!!.counts.all { it >= 0.0 }).isTrue()
    }

    @Test fun `several sources run one after the other and give the true calibration`() {
        val det = SimDetector(Random(4), CalSynth.expected(emptyMap(), 0.3))
        val session = newSession()
        for ((source, area) in listOf(ReferenceSource.TH232 to 4.0, ReferenceSource.RA226 to 4.0, ReferenceSource.CS137 to 5.0, ReferenceSource.K40 to 2.0)) {
            det.perSecond = rate(source, area)
            session.startCapture(source, det.reading())
            det.advance(1500.0)
            session.update(det.reading())
            session.finishCapture()
        }
        assertThat(session.captured).containsExactly(ReferenceSource.TH232, ReferenceSource.RA226, ReferenceSource.CS137, ReferenceSource.K40)
        assertThat(session.capturing).isNull()
        val fit = session.fit(session.suggestedDegree())!!
        assertThat(session.suggestedDegree()).isEqualTo(FitDegree.QUADRATIC)
        for (ch in listOf(100.0, 300.0, 600.0, 790.0)) {
            assertThat(abs(fit.calibration.energyKeV(ch) - true0.energyKeV(ch))).isLessThan(2.5)
        }
        assertWithMessage("${fit.warnings}").that(fit.good).isTrue()
    }

    @Test fun `a user can switch a peak off, place one by hand and undo the edit`() {
        val session = newSession()
        val rnd = Random(5)
        session.addCapture(ReferenceSource.TH232, CalSynth.capture(ReferenceSource.TH232, 9000.0, 100.0, rnd), 1000.0)
        session.addCapture(ReferenceSource.CS137, CalSynth.capture(ReferenceSource.CS137, 9000.0, 100.0, rnd), 1000.0)
        val before = session.points.size
        assertThat(before).isAtLeast(3) // 238.6, 583.2, 2614.5 (+ 661.7); Ac-228 911.2 is crowded by 969 keV at CsI resolution
        session.setEnabled(661.7, false)
        assertThat(session.points).hasSize(before - 1)
        session.setEnabled(661.7, true)
        assertThat(session.points).hasSize(before)
        val truth = true0.channel(661.7)!!
        val placed = session.place(661.7, truth + 5)!!
        assertThat(placed.manual).isTrue()
        assertThat(session.peaks.first { it.line.energyKeV == 661.7 }.manual).isTrue()
        assertThat(session.points.first { it.energyKeV == 661.7 }.channel).isWithin(1.0).of(truth)
        session.resetPeak(661.7)
        assertThat(session.peaks.first { it.line.energyKeV == 661.7 }.manual).isFalse()
        assertThat(session.place(1234.5, 400.0)).isNull() // not a line of any captured source
    }

    @Test fun `the quadratic option is held back when peaks are few or close together, and on linear detectors`() {
        val rnd = Random(6)
        val cs = newSession()
        cs.addCapture(ReferenceSource.CS137, CalSynth.capture(ReferenceSource.CS137, 9000.0, 100.0, rnd), 1000.0)
        assertThat(cs.suggestedDegree()).isEqualTo(FitDegree.LINEAR)
        // One peak corrects only the gain of the current calibration; the quadratic option stays off.
        assertThat(cs.fit(FitDegree.LINEAR)!!.kept).isEqualTo(FitKept.GAIN_ONLY)
        assertThat(cs.quadraticPossible()).isFalse()
        val linearOnly = newSession(maxDegree = 1)
        linearOnly.addCapture(ReferenceSource.TH232, CalSynth.capture(ReferenceSource.TH232, 9000.0, 100.0, rnd), 1000.0)
        linearOnly.addCapture(ReferenceSource.CS137, CalSynth.capture(ReferenceSource.CS137, 9000.0, 100.0, rnd), 1000.0)
        assertThat(linearOnly.suggestedDegree()).isEqualTo(FitDegree.LINEAR)
        assertThat(linearOnly.fit(FitDegree.QUADRATIC)!!.degree).isEqualTo(FitDegree.LINEAR)
    }

    @Test fun `discarding a capture removes its peaks and a wrong channel count is rejected`() {
        val session = newSession()
        session.addCapture(ReferenceSource.CS137, CalSynth.capture(ReferenceSource.CS137, 9000.0, 100.0, Random(7)), 100.0)
        assertThat(session.peaks).isNotEmpty()
        session.discard(ReferenceSource.CS137)
        assertThat(session.peaks).isEmpty()
        val r = runCatching { session.startCapture(ReferenceSource.CS137, SpectrumReading(LongArray(512), 1.0)) }
        assertThat(r.isFailure).isTrue()
        assertThat(session.update(SpectrumReading(LongArray(CalSynth.CHANNELS), 1.0))).isNull()
    }

    @Test fun `a new capture of a source drops the user's edits made on the previous one`() {
        val session = newSession()
        session.addCapture(ReferenceSource.CS137, CalSynth.capture(ReferenceSource.CS137, 9000.0, 100.0, Random(8)), 100.0)
        session.place(661.7, true0.channel(661.7)!! + 30)
        session.setEnabled(661.7, false)
        assertThat(session.peaks.single().manual).isTrue()
        session.addCapture(ReferenceSource.CS137, CalSynth.capture(ReferenceSource.CS137, 9000.0, 100.0, Random(9)), 100.0)
        val p = session.peaks.single()
        assertThat(p.manual).isFalse()
        assertThat(p.enabled).isTrue()
        assertThat(p.channel!!).isWithin(1.5).of(true0.channel(661.7)!!)
        session.place(661.7, true0.channel(661.7)!! + 30)
        session.discard(ReferenceSource.CS137)
        session.addCapture(ReferenceSource.CS137, CalSynth.capture(ReferenceSource.CS137, 9000.0, 100.0, Random(10)), 100.0)
        assertThat(session.peaks.single().manual).isFalse()
    }

    @Test fun `a read whose counts drop without the time going back restarts the segment from that read`() {
        val det = SimDetector(Random(11), rate(ReferenceSource.CS137, 5.0))
        val session = newSession()
        det.advance(30.0)
        session.startCapture(ReferenceSource.CS137, det.reading())
        det.advance(60.0)
        session.update(det.reading())
        val glitch = det.reading().let { r -> SpectrumReading(r.counts.copyOf().also { it[500] = 0 }, r.durationS + 1) }
        val p = session.update(glitch)!!
        assertThat(p.restarted).isTrue()
        assertThat(p.elapsedS).isWithin(1e-9).of(60.0)
        det.advance(40.0)
        val q = session.update(SpectrumReading(det.counts.copyOf().also { it[500] = 0 }, det.durationS + 1))!!
        assertThat(q.elapsedS).isWithin(1e-9).of(100.0)
        assertThat(session.finishCapture().single().channel!!).isWithin(1.5).of(true0.channel(661.7)!!)
    }

    @Test fun `a snapshot restores captures, edits and a running capture without counting anything twice`() {
        val det = SimDetector(Random(21), CalSynth.expected(emptyMap(), 0.3))
        val a = newSession()
        det.perSecond = rate(ReferenceSource.TH232, 4.0)
        a.startCapture(ReferenceSource.TH232, det.reading()); det.advance(1500.0); a.update(det.reading()); a.finishCapture()
        a.setEnabled(238.6, false)
        a.place(583.2, true0.channel(583.2)!! + 2)
        det.perSecond = rate(ReferenceSource.CS137, 5.0)
        a.startCapture(ReferenceSource.CS137, det.reading())
        det.advance(300.0)
        val mid = a.update(det.reading())!!

        val b = newSession()
        assertThat(b.restore(a.snapshot())).isTrue()
        assertThat(b.captured).containsExactly(ReferenceSource.TH232)
        assertThat(b.capturing).isEqualTo(ReferenceSource.CS137)
        assertThat(b.peaks.map { Triple(it.line.energyKeV, it.enabled, it.manual) }).isEqualTo(a.peaks.map { Triple(it.line.energyKeV, it.enabled, it.manual) })
        assertThat(b.progress()!!.totalCounts).isEqualTo(mid.totalCounts)
        // Both continue from the same detector read: the restored one gathers exactly what the original does.
        det.advance(300.0)
        val pa = a.update(det.reading())!!
        val pb = b.update(det.reading())!!
        assertThat(pb.totalCounts).isEqualTo(pa.totalCounts)
        assertThat(pb.elapsedS).isWithin(1e-9).of(pa.elapsedS)
        // A snapshot of another size is refused and changes nothing.
        val small = CalibrationSession(256, old, CalSynth.resolution)
        assertThat(small.restore(a.snapshot())).isFalse()
        assertThat(small.captured).isEmpty()
    }
}
