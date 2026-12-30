package app.fieldtick.spectrum.plot

import app.fieldtick.model.chart.Axis
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** The linear tick generator before it moved onto `Axis.linearTicks`, kept as the reference: placement must not change. */
class PlotMathTicksCharacterizationTest {
    private fun reference(min: Double, max: Double, targetMajor: Int): List<Tick> {
        if (!(max > min) || !min.isFinite() || !max.isFinite()) return emptyList()
        val step = Axis.niceStep((max - min) / targetMajor.coerceAtLeast(1))
        val minor = step / 2
        val out = ArrayList<Tick>()
        var i = ceil(min / minor - 1e-9).toLong()
        val last = floor(max / minor + 1e-9).toLong()
        while (i <= last && out.size < 400) {
            val v = i * minor
            val isMajor = abs(v / step - (v / step).roundToInt()) < 1e-6
            out += Tick(if (abs(v) < minor * 1e-9) 0.0 else v, isMajor)
            i++
        }
        return out
    }

    @Test fun placementMatchesTheReferenceOverManyWindows() {
        val starts = listOf(-2500.0, -600.0, -37.5, -1.0, 0.0, 0.3, 1.0, 20.0, 59.9, 250.0, 1024.0, 3000.0, 1e5)
        val spans = listOf(0.01, 0.4, 3.0, 7.5, 50.0, 333.0, 1024.0, 3010.0, 16384.0, 2.5e6)
        for (s in starts) for (w in spans) for (n in listOf(3, 5, 7, 12)) {
            assertThat(PlotMath.linearTicks(s, s + w, n)).isEqualTo(reference(s, s + w, n))
        }
    }

    @Test fun aWindowEdgeExactlyOnATickKeepsIt() {
        for (n in listOf(4, 5, 8)) assertThat(PlotMath.linearTicks(0.0, 1000.0, n)).isEqualTo(reference(0.0, 1000.0, n))
        assertThat(PlotMath.linearTicks(500.0, 1500.0, 5).first().value).isEqualTo(500.0)
    }
}
