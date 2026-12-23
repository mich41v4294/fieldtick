package app.fieldtick.engine

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DetectorProfile
import app.fieldtick.model.Sample
import app.fieldtick.protocol.Spectrum
import app.fieldtick.signal.SignalProcessor
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HistoryBufferTest {
    @Test
    fun bucketsPerSecondAndCapsLength() {
        val p = SignalProcessor(DetectorProfile("RC-110", "x", 77.0))
        val h = HistoryBuffer(bucketMs = 1_000, maxBuckets = 10)
        for (i in 0 until 60) {
            val s = p.onSample(Sample(1_000L + i * 500, 0L + i * 500, 20.0 + i, 5.0, 0.3, 5.0))!!
            h.add(s, if (i == 3) AlarmLevel.WARNING else AlarmLevel.NONE)
        }
        val pts = h.points()
        assertThat(pts.size).isAtMost(10)
        assertThat(pts.zipWithNext().all { (a, b) -> b.elapsedMs > a.elapsedMs }).isTrue()
        // Two samples per bucket: mean of the pair, max of the pair.
        val last = pts.last()
        assertThat(last.maxCps).isEqualTo(79.0)
        assertThat(last.cps).isEqualTo(78.5)
        h.clear()
        assertThat(h.points()).isEmpty()
    }

    @Test
    fun worstAlarmLevelPerBucket() {
        val p = SignalProcessor(DetectorProfile("RC-110", "x", 77.0))
        val h = HistoryBuffer()
        h.add(p.onSample(Sample(1_000, 0, 20.0, 5.0, 0.3, 5.0))!!, AlarmLevel.NONE)
        h.add(p.onSample(Sample(1_400, 400, 20.0, 5.0, 0.3, 5.0))!!, AlarmLevel.DANGER)
        h.add(p.onSample(Sample(1_800, 800, 20.0, 5.0, 0.3, 5.0))!!, AlarmLevel.NONE)
        assertThat(h.points().single().alarm).isEqualTo(AlarmLevel.DANGER)
    }

    @Test
    fun spectrumDiffCoversOnlyTheMeasurement() {
        val start = Spectrum(100, 0.0, 3.0, 0.0, longArrayOf(10, 20, 30), false)
        val end = Spectrum(160, 0.0, 3.0, 0.0, longArrayOf(15, 50, 31), false)
        val d = SurveyEngine.spectrumDiff(end, start)
        assertThat(d.durationS).isEqualTo(60)
        assertThat(d.counts.toList()).containsExactly(5L, 30L, 1L).inOrder()
        // Reset in between (counts went down): the full end spectrum is used.
        val reset = Spectrum(20, 0.0, 3.0, 0.0, longArrayOf(1, 2, 3), false)
        assertThat(SurveyEngine.spectrumDiff(reset, start)).isEqualTo(reset)
        assertThat(SurveyEngine.spectrumDiff(end, null)).isEqualTo(end)
    }
}
