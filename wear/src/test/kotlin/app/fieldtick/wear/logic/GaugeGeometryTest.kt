package app.fieldtick.wear.logic

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GaugeGeometryTest {
    @Test fun arcsLeaveTheTopForTheClockAndTheBottomForThePager() {
        val (l, r) = GaugeGeometry.arcs
        assertThat(l.start).isEqualTo(GaugeGeometry.START)
        // Top gap centred on 12 o'clock (270°).
        assertThat(l.start + l.sweep).isEqualTo(270f - GaugeGeometry.CLOCK_HALF_GAP)
        assertThat(r.start).isEqualTo(270f + GaugeGeometry.CLOCK_HALF_GAP)
        assertThat(r.start + r.sweep).isEqualTo(GaugeGeometry.END)
        // Bottom gap centred on 6 o'clock (90° / 450°).
        assertThat((GaugeGeometry.START + GaugeGeometry.END - 360f) / 2f).isEqualTo(90f)
        assertThat(GaugeGeometry.totalSweep).isEqualTo(l.sweep + r.sweep)
    }

    @Test fun fillSpillsIntoTheSecondArc() {
        assertThat(GaugeGeometry.filled(0f)).isEmpty()
        val half = GaugeGeometry.filled(0.5f)
        assertThat(half).hasSize(1)
        assertThat(half[0].sweep).isWithin(1e-3f).of(GaugeGeometry.totalSweep / 2)
        val most = GaugeGeometry.filled(0.75f)
        assertThat(most).hasSize(2)
        assertThat(most.sumOf { it.sweep.toDouble() }.toFloat()).isWithin(1e-3f).of(GaugeGeometry.totalSweep * 0.75f)
        assertThat(GaugeGeometry.filled(5f).sumOf { it.sweep.toDouble() }.toFloat()).isWithin(1e-3f).of(GaugeGeometry.totalSweep)
    }

    @Test fun anglesFollowTheArcs() {
        assertThat(GaugeGeometry.angleAt(0f)).isEqualTo(GaugeGeometry.START)
        assertThat(GaugeGeometry.angleAt(1f)).isEqualTo(GaugeGeometry.END)
        // Just past half: on the right arc, after the clock gap.
        assertThat(GaugeGeometry.angleAt(0.51f)).isGreaterThan(270f + GaugeGeometry.CLOCK_HALF_GAP)
    }
}
