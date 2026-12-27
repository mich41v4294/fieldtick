package app.fieldtick.model.terrain

import app.fieldtick.model.coverage.SweepMode
import app.fieldtick.model.coverage.SweepPlanCodec
import app.fieldtick.model.coverage.SweepResult
import com.google.common.truth.Truth.assertThat
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import org.junit.Test

/** A dump that looks like a real one (elongated, a bench, rough surface), for size and speed of the contour plan. */
class RealisticHeapTest {
    private fun dump(x: Double, y: Double): Double {
        // Distance to the crest segment (-100..100, 0).
        val dx = max(abs(x) - 100.0, 0.0)
        val d = hypot(dx, y)
        var h = min(18.0, max(0.0, (75.0 - d) * 0.58))
        // A bench: a 6 m wide flat step half way up the flank.
        if (h in 7.0..9.0) h = 8.0 - 0.0 * h
        else if (h > 9.0) h -= 1.0
        return h + 0.3 * SynthDem.noise(x.toInt(), y.toInt()) + 0.4 * Math.sin(x / 7.0) * Math.cos(y / 5.0)
    }

    @Test fun planSizeAndTimeOnARealisticDump() {
        val dem = SynthDem.grid(210.0, 120.0, 1.0, ::dump)
        val poly = SynthDem.rect(190.0, 100.0)
        val t0 = System.nanoTime()
        val r = TerrainSweepPlanner.plan(SweepRequest(poly, 3.0, SweepMode.FOLLOW_CONTOURS), dem, SynthDem.info) as SweepResult.Ok
        val ms = (System.nanoTime() - t0) / 1_000_000
        val p = r.plan
        // A 380 x 200 m dump with a bench and a rough surface: hundreds of lines, still inside the group's parameter budget
        // (3 900 bytes with the other keys). Much bigger dumps do not fit and the sweep then cannot be shared (see the report).
        val enc = SweepPlanCodec.encode(p, poly.outer.first(), 3_700)
        assertThat(enc).isNotNull()
        assertThat(enc!!.text.length).isLessThan(3_700)
        assertThat(enc.plan.lines).hasSize(p.lines.size)
        assertThat(ms).isLessThan(8_000) // planning, a phone is several times slower than this machine: still seconds
        assertThat(p.lines.size).isAtLeast(100)
        assertThat(p.mode).isEqualTo(SweepMode.FOLLOW_CONTOURS)
    }
}
