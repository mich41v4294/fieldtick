package app.fieldtick.spectrum.plot

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.abs

class PlotMathTest {

    @Test fun niceSteps() {
        assertThat(PlotMath.niceStep(0.7)).isEqualTo(1.0)
        assertThat(PlotMath.niceStep(1.0)).isEqualTo(1.0)
        assertThat(PlotMath.niceStep(1.3)).isEqualTo(2.0)
        assertThat(PlotMath.niceStep(2.2)).isEqualTo(2.5)
        assertThat(PlotMath.niceStep(380.0)).isEqualTo(500.0)
        assertThat(PlotMath.niceStep(600.0)).isEqualTo(1000.0)
        assertThat(PlotMath.niceStep(0.003)).isWithin(1e-12).of(0.005)
        assertThat(PlotMath.niceStep(-1.0)).isEqualTo(1.0)
        assertThat(PlotMath.niceStep(Double.NaN)).isEqualTo(1.0)
    }

    @Test fun linearTicksCoverRangeWithNiceMajors() {
        val t = PlotMath.linearTicks(20.0, 3030.0, 7)
        val majors = t.filter { it.major }.map { it.value }
        assertThat(majors).containsExactly(500.0, 1000.0, 1500.0, 2000.0, 2500.0, 3000.0).inOrder()
        assertThat(t.all { it.value in 20.0..3030.0 }).isTrue()
        // Minor ticks halfway.
        assertThat(t.filter { !it.major }.map { it.value }).contains(250.0)
    }

    @Test fun linearTicksIncludeZeroAndNegatives() {
        val majors = PlotMath.linearTicks(-600.0, 980.0, 5).filter { it.major }.map { it.value }
        assertThat(majors).contains(0.0)
        assertThat(majors.first()).isLessThan(0.0)
        // No "-0.0" artefacts.
        assertThat(majors.none { it == 0.0 && 1 / it < 0 }).isTrue()
    }

    @Test fun linearTicksDegenerate() {
        assertThat(PlotMath.linearTicks(5.0, 5.0)).isEmpty()
        assertThat(PlotMath.linearTicks(Double.NaN, 1.0)).isEmpty()
    }

    @Test fun logTicksDecadesAndMinors() {
        val t = PlotMath.logTicks(0.5, 2.0e4)
        val majors = t.filter { it.major }.map { it.value }
        assertThat(majors).containsExactly(1.0, 10.0, 100.0, 1000.0, 10000.0).inOrder()
        assertThat(t.map { it.value }).containsAtLeast(0.5, 2.0, 5.0, 20000.0)
        assertThat(t.all { it.value >= 0.5 * (1 - 1e-9) && it.value <= 2e4 * (1 + 1e-9) }).isTrue()
    }

    @Test fun logTicksThinOutManyDecades() {
        val majors = PlotMath.logTicks(1e-3, 1e7, maxMajor = 4).filter { it.major }.map { it.value }
        assertThat(majors.size).isAtMost(4)
        assertThat(majors).contains(1e-3)
    }

    @Test fun logTicksPromoteWithinOneDecade() {
        val majors = PlotMath.logTicks(1.5, 12.0).filter { it.major }.map { it.value }
        assertThat(majors).containsAtLeast(2.0, 5.0, 10.0)
    }

    @Test fun logTicksRejectNonPositive() {
        assertThat(PlotMath.logTicks(0.0, 10.0)).isEmpty()
        assertThat(PlotMath.logTicks(-1.0, 10.0)).isEmpty()
    }

    @Test fun mapAndUnmapRoundTrip() {
        val px = PlotMath.lerpMap(1460.8, 20.0, 3030.0, 40f, 1040f)
        assertThat(abs(PlotMath.unmap(px, 20.0, 3030.0, 40f, 1040f) - 1460.8)).isLessThan(0.01)
        // Inverted y axis (bottom → top).
        assertThat(PlotMath.lerpMap(0.0, 0.0, 10.0, 500f, 100f)).isEqualTo(500f)
        assertThat(PlotMath.lerpMap(10.0, 0.0, 10.0, 500f, 100f)).isEqualTo(100f)
        assertThat(PlotMath.lerpMap(3.0, 2.0, 2.0, 7f, 9f)).isEqualTo(7f)
    }

    @Test fun yTransformClipsAtFloor() {
        assertThat(PlotMath.yTransform(100.0, true, 0.5)).isWithin(1e-12).of(2.0)
        assertThat(PlotMath.yTransform(0.0, true, 0.5)).isWithin(1e-12).of(kotlin.math.log10(0.5))
        assertThat(PlotMath.yTransform(-40.0, true, 0.5)).isWithin(1e-12).of(kotlin.math.log10(0.5))
        assertThat(PlotMath.yTransform(-40.0, false, 0.5)).isEqualTo(-40.0)
    }

    @Test fun zoomKeepsFocusFixed() {
        val (a, b) = PlotMath.zoomWindow(0.0, 3000.0, 4.0, 600.0, 0.0, 3000.0, 25.0)
        assertThat(b - a).isWithin(1e-9).of(750.0)
        // Focus stays at the same relative position (20 %).
        assertThat((600.0 - a) / (b - a)).isWithin(1e-9).of(0.2)
    }

    @Test fun zoomClampsToDomainAndMinSpan() {
        val (a, b) = PlotMath.zoomWindow(0.0, 100.0, 1000.0, 50.0, 0.0, 3000.0, 25.0)
        assertThat(b - a).isWithin(1e-9).of(25.0)
        val (c, d) = PlotMath.zoomWindow(1000.0, 1100.0, 0.001, 1050.0, 0.0, 3000.0, 25.0)
        assertThat(c).isEqualTo(0.0)
        assertThat(d).isEqualTo(3000.0)
        val (e, f) = PlotMath.zoomWindow(2900.0, 3000.0, 0.5, 2990.0, 0.0, 3000.0, 25.0)
        assertThat(f).isEqualTo(3000.0)
        assertThat(f - e).isWithin(1e-9).of(200.0)
    }

    @Test fun clampWindowShifts() {
        assertThat(PlotMath.clampWindow(-50.0, 150.0, 0.0, 3000.0)).isEqualTo(0.0 to 200.0)
        assertThat(PlotMath.clampWindow(2950.0, 3150.0, 0.0, 3000.0)).isEqualTo(2800.0 to 3000.0)
        assertThat(PlotMath.clampWindow(-10.0, 5000.0, 0.0, 3000.0)).isEqualTo(0.0 to 3000.0)
    }

    @Test fun movingAveragePreservesFlatAndArea() {
        val flat = DoubleArray(50) { 7.0 }
        assertThat(PlotMath.movingAverage(flat, 3).all { abs(it - 7.0) < 1e-12 }).isTrue()
        val spike = DoubleArray(21).also { it[10] = 9.0 }
        val sm = PlotMath.movingAverage(spike, 1)
        assertThat(sm[9]).isWithin(1e-12).of(3.0)
        assertThat(sm[10]).isWithin(1e-12).of(3.0)
        assertThat(sm[11]).isWithin(1e-12).of(3.0)
        assertThat(sm.sum()).isWithin(1e-9).of(9.0)
        // half = 0 is a copy, not the same array.
        val copy = PlotMath.movingAverage(spike, 0)
        assertThat(copy).isEqualTo(spike)
        assertThat(copy).isNotSameInstanceAs(spike)
    }

    @Test fun adaptiveWindowShrinksSymmetricallyAtEdges() {
        // A linear ramp stays exactly linear under a symmetric window, including at the edges.
        val ramp = DoubleArray(30) { it.toDouble() }
        val sm = PlotMath.adaptiveMovingAverage(ramp, IntArray(30) { 5 })
        for (i in ramp.indices) assertThat(sm[i]).isWithin(1e-9).of(ramp[i])
    }

    @Test fun resolutionHalfWidthsAtLeastOne() {
        val hw = PlotMath.resolutionHalfWidths(10, 0.5) { it * 4.0 }
        assertThat(hw[0]).isEqualTo(1)
        assertThat(hw[9]).isEqualTo(9) // 0.5 · 36 / 2
    }

    @Test fun energyLabels() {
        assertThat(PlotMath.energyLabel(1500.0, 500.0)).isEqualTo("1500")
        assertThat(PlotMath.energyLabel(661.66, 10.0)).isEqualTo("662")
        assertThat(PlotMath.energyLabel(59.54, 0.5)).isEqualTo("59.5")
    }

    @Test fun compactNumbers() {
        assertThat(PlotMath.compactNumber(0.0)).isEqualTo("0")
        assertThat(PlotMath.compactNumber(0.5)).isEqualTo("0.5")
        assertThat(PlotMath.compactNumber(0.002)).isEqualTo("0.002")
        assertThat(PlotMath.compactNumber(0.025)).isEqualTo("0.025")
        assertThat(PlotMath.compactNumber(2.5)).isEqualTo("2.5")
        assertThat(PlotMath.compactNumber(12.0)).isEqualTo("12")
        assertThat(PlotMath.compactNumber(950.0)).isEqualTo("950")
        assertThat(PlotMath.compactNumber(1000.0)).isEqualTo("1k")
        assertThat(PlotMath.compactNumber(1500.0)).isEqualTo("1.5k")
        assertThat(PlotMath.compactNumber(15000.0)).isEqualTo("15k")
        assertThat(PlotMath.compactNumber(2.5e6)).isEqualTo("2.5M")
        assertThat(PlotMath.compactNumber(-2500.0)).isEqualTo("\u22122.5k")
    }

    @Test fun countLabels() {
        assertThat(PlotMath.countsLabel(487.0)).isEqualTo("487")
        assertThat(PlotMath.countsLabel(9876.0)).isEqualTo("9\u202F876")
        assertThat(PlotMath.countsLabel(71_800.0)).isEqualTo("71.8 k")
        assertThat(PlotMath.countsLabel(913_456.0)).isEqualTo("913.5 k")
        assertThat(PlotMath.countsLabel(1_234_567.0)).isEqualTo("1.23 M")
    }
}

class LabelPlacerTest {

    @Test fun nonOverlappingLabelsStayInFirstRow() {
        val p = LabelPlacer(4)
        p.add(0f, 0f, 50f, 10f, 1f)
        p.add(60f, 0f, 50f, 10f, 1f)
        p.place(maxRows = 3, rowStep = 12f, gap = 2f, minX = 0f, maxX = 200f)
        assertThat(p.row[0]).isEqualTo(0)
        assertThat(p.row[1]).isEqualTo(0)
    }

    @Test fun overlapsStackByPriorityThenDrop() {
        val p = LabelPlacer(2) // also exercises growth
        val low = p.add(10f, 0f, 50f, 10f, 1f)
        val high = p.add(0f, 0f, 50f, 10f, 5f)
        val mid = p.add(20f, 0f, 50f, 10f, 3f)
        val dropped = p.add(5f, 0f, 50f, 10f, 0.5f)
        p.place(maxRows = 3, rowStep = 12f, gap = 2f, minX = 0f, maxX = 200f)
        assertThat(p.row[high]).isEqualTo(0)
        assertThat(p.row[mid]).isEqualTo(1)
        assertThat(p.row[low]).isEqualTo(2)
        assertThat(p.row[dropped]).isEqualTo(-1)
        assertThat(p.placedTop(low, 12f)).isEqualTo(24f)
    }

    @Test fun upwardRowsAndBounds() {
        val p = LabelPlacer(4)
        val a = p.add(10f, 100f, 40f, 10f, 2f)
        val b = p.add(20f, 100f, 40f, 10f, 1f)
        val outside = p.add(190f, 100f, 40f, 10f, 9f)
        p.place(maxRows = 2, rowStep = -12f, gap = 1f, minX = 0f, maxX = 200f)
        assertThat(p.row[a]).isEqualTo(0)
        assertThat(p.row[b]).isEqualTo(1)
        assertThat(p.placedTop(b, -12f)).isEqualTo(88f)
        assertThat(p.row[outside]).isEqualTo(-1)
    }

    @Test fun labelsAtTheTopOfThePlotAreDroppedNotStackedOnEachOther() {
        // Two tall peaks: both preferred tops are clamped to the plot top (0). The second row would be above it.
        val p = LabelPlacer(4)
        val a = p.add(10f, 0f, 40f, 10f, 2f)
        val b = p.add(30f, 0f, 40f, 10f, 1f)
        p.place(maxRows = 2, rowStep = -12f, gap = 2f, minX = 0f, maxX = 200f, minTop = 0f)
        assertThat(p.row[a]).isEqualTo(0)
        assertThat(p.row[b]).isEqualTo(-1)
        // With room above, the lower-priority label is offset instead.
        val q = LabelPlacer(4)
        q.add(10f, 50f, 40f, 10f, 2f)
        val moved = q.add(30f, 50f, 40f, 10f, 1f)
        q.place(maxRows = 2, rowStep = -12f, gap = 2f, minX = 0f, maxX = 200f, minTop = 0f)
        assertThat(q.row[moved]).isEqualTo(1)
        assertThat(q.placedTop(moved, -12f)).isEqualTo(38f)
    }

    @Test fun cursorEnergyIsOneFormatForTooltipAndReadout() {
        assertThat(PlotMath.cursorEnergy(239.0)).isEqualTo("239.0")
        assertThat(PlotMath.cursorEnergy(239.5)).isEqualTo("239.5")
        assertThat(PlotMath.cursorEnergy(-12.34)).isEqualTo("\u221212.3")
        assertThat(PlotMath.cursorEnergy(-0.01)).isEqualTo("0.0")
        assertThat(PlotMath.cursorEnergy(0.0)).isEqualTo("0.0")
        assertThat(PlotMath.compactNumber(-0.0)).isEqualTo("0")
    }

    @Test fun resetReusesBuffers() {
        val p = LabelPlacer(2)
        p.add(0f, 0f, 10f, 10f, 1f)
        p.reset()
        assertThat(p.count).isEqualTo(0)
        p.add(0f, 0f, 10f, 10f, 1f)
        p.place(1, 10f, 0f, 0f, 100f)
        assertThat(p.row[0]).isEqualTo(0)
    }

    @Test fun adjacentRowsDoNotCollideEvenWithLargeGap() {
        // Rows 12 px apart with 10 px labels: a 6 px horizontal gap must not block the next row.
        val p = LabelPlacer(4)
        val a = p.add(0f, 0f, 50f, 10f, 3f)
        val b = p.add(10f, 0f, 50f, 10f, 2f)
        val c = p.add(20f, 0f, 50f, 10f, 1f)
        p.place(maxRows = 3, rowStep = 12f, gap = 6f, minX = 0f, maxX = 200f)
        assertThat(listOf(p.row[a], p.row[b], p.row[c])).containsExactly(0, 1, 2).inOrder()
    }
}
