package app.fieldtick.spectrum.plot

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SpectrumPlotStateTest {
    @Test fun domainInitialisesWindow() {
        val s = SpectrumPlotState()
        assertThat(s.isZoomed).isFalse()
        s.updateDomain(20.0, 3000.0)
        assertThat(s.windowMinKeV).isEqualTo(20.0)
        assertThat(s.windowMaxKeV).isEqualTo(3000.0)
        assertThat(s.zoomFactor).isWithin(1e-9).of(1.0)
    }

    @Test fun initialWindowIsClampedIntoDomain() {
        val s = SpectrumPlotState(450.0..850.0, 662.0)
        s.updateDomain(20.0, 3000.0)
        assertThat(s.windowMinKeV).isEqualTo(450.0)
        assertThat(s.isZoomed).isTrue()
        assertThat(s.cursorKeV).isEqualTo(662.0)
        val t = SpectrumPlotState(2900.0..3300.0)
        t.updateDomain(20.0, 3000.0)
        assertThat(t.windowMaxKeV).isEqualTo(3000.0)
        assertThat(t.windowMaxKeV - t.windowMinKeV).isWithin(1e-9).of(400.0)
    }

    @Test fun zoomPanReset() {
        val s = SpectrumPlotState()
        s.updateDomain(0.0, 3000.0)
        s.zoomBy(2.0, 1500.0)
        assertThat(s.windowMinKeV).isWithin(1e-9).of(750.0)
        assertThat(s.windowMaxKeV).isWithin(1e-9).of(2250.0)
        assertThat(s.zoomFactor).isWithin(1e-9).of(2.0)
        s.panBy(10_000.0)
        assertThat(s.windowMaxKeV).isEqualTo(3000.0)
        s.zoomBy(1e6, 2900.0)
        assertThat(s.windowMaxKeV - s.windowMinKeV).isWithin(1e-9).of(SpectrumPlotState.MIN_SPAN_KEV)
        s.resetZoom()
        assertThat(s.isZoomed).isFalse()
    }

    @Test fun showRangeAndIgnoredInputs() {
        val s = SpectrumPlotState()
        s.updateDomain(0.0, 3000.0)
        s.showRange(600.0, 610.0)
        assertThat(s.windowMaxKeV - s.windowMinKeV).isWithin(1e-9).of(SpectrumPlotState.MIN_SPAN_KEV)
        val before = s.windowMinKeV
        s.zoomBy(Double.NaN, 100.0)
        s.zoomBy(-1.0, 100.0)
        s.showRange(10.0, 5.0)
        s.updateDomain(5.0, 5.0)
        assertThat(s.windowMinKeV).isEqualTo(before)
    }

    @Test fun domainChangeKeepsZoom() {
        val s = SpectrumPlotState()
        s.updateDomain(20.0, 3000.0)
        s.showRange(500.0, 800.0)
        s.updateDomain(20.0, 3010.0) // recalibrated
        assertThat(s.windowMinKeV).isEqualTo(500.0)
        assertThat(s.windowMaxKeV).isEqualTo(800.0)
    }
}
