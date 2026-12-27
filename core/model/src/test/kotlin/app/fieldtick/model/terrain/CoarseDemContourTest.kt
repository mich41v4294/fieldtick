package app.fieldtick.model.terrain

import app.fieldtick.model.coverage.SweepMode
import app.fieldtick.model.coverage.SweepResult
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.hypot
import kotlin.math.max

/**
 * A coarse (30 m) world DEM over a small dump: the slope of the smoothed surface hovers around the steep/flat threshold, which
 * used to chop every contour into dozens of fragments. The plan must stay a few long lines.
 */
class CoarseDemContourTest {
    private val spacing = 4.0

    /** A 14 m high heap of 130 m diameter (about 6 degrees mean slope) on a gentle regional tilt, with 0.4 m of DEM noise. */
    private fun heap(cell: Double) = SynthDem.grid(220.0, 220.0, cell) { x, y ->
        val ix = Math.floorDiv((x / cell).toInt(), 1)
        val iy = (y / cell).toInt()
        max(0.0, 14.0 * (1 - hypot(x - 20.0, y + 10.0) / 85.0)) + 0.01 * x + 1.2 * kotlin.math.sin(x / 19.0) * kotlin.math.cos(y / 23.0) + 0.4 * SynthDem.noise(ix, iy)
    }

    private fun plan(cell: Double): app.fieldtick.model.coverage.SweepPlan {
        val info = SynthDem.info.copy(resolutionM = cell, kind = TerrainKind.COARSE)
        val r = TerrainSweepPlanner.plan(SweepRequest(SynthDem.rect(125.0, 125.0), spacing, SweepMode.FOLLOW_CONTOURS), heap(cell), info)
        return (r as? SweepResult.Ok)?.plan ?: error("no plan: $r")
    }

    @Test fun aCoarseDemGivesFewLongLinesNotFragments() {
        val p = plan(30.0)
        val short = p.lines.count { it.lengthM < 2 * spacing }
        println("COARSE30 lines=${p.lines.size} total=${p.totalLengthM.toInt()} m median=${p.lines.map { it.lengthM }.sorted()[p.lines.size / 2].toInt()} m")
        assertThat(short).isEqualTo(0)
        // 250 m x 250 m at 4 m spacing is 62 straight lines of 250 m: the contour plan is the same order, not hundreds of pieces.
        assertThat(p.lines.size).isAtMost(90)
        assertThat(p.lines.map { it.lengthM }.sorted()[p.lines.size / 2]).isAtLeast(100.0)
    }

    @Test fun aFineDemStillGivesItsRings() {
        val p = plan(1.0)
        println("FINE1 lines=${p.lines.size} closed=${p.lines.count { it.closed }}")
        assertThat(p.lines.count { it.closed }).isAtLeast(5)
    }

    /** A slope of 5 degrees (the steep/flat threshold) with a ripple that pushes the local slope above and below it. */
    @Test fun slopeHoveringAtTheThresholdDoesNotChopTheContoursUp() {
        val t = Math.tan(Math.toRadians(5.0))
        val dem = SynthDem.grid(60.0, 45.0, 1.0) { x, y -> t * y + 0.12 * kotlin.math.sin(x / 2.0) * kotlin.math.sin(y / 2.5) }
        val r = TerrainSweepPlanner.plan(SweepRequest(SynthDem.rect(50.0, 35.0), spacing, SweepMode.FOLLOW_CONTOURS), dem, SynthDem.info)
        val p = (r as SweepResult.Ok).plan
        println("THRESHOLD lines=${p.lines.size} median=${p.lines.map { it.lengthM }.sorted()[p.lines.size / 2].toInt()} m total=${p.totalLengthM.toInt()} m")
        // Level lines across a 70 m x 100 m rectangle: about one per 4 m of rise (6 m rise: 2-3 lines) plus straight lines on the flat part.
        assertThat(p.lines.count { it.lengthM < 2 * spacing }).isEqualTo(0)
        assertThat(p.lines.size).isAtMost(30)
    }
}
