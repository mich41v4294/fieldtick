package app.fieldtick.spectrum

import app.fieldtick.signal.spectrum.EnergyCalibration
import app.fieldtick.spectrum.plot.CursorSteps
import app.fieldtick.spectrum.plot.SpectrumPlotState
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CursorStepsTest {
    private val peaks = listOf(661.7, 238.6, 1460.8)
    private val cal = EnergyCalibration(0.0, 3.0, 0.0)

    @Test fun `peak steps forward and backward and stops at the ends`() {
        assertThat(CursorSteps.peak(peaks, 300.0, true)).isEqualTo(661.7)
        assertThat(CursorSteps.peak(peaks, 661.7, true)).isEqualTo(1460.8)
        assertThat(CursorSteps.peak(peaks, 1460.8, true)).isNull()
        assertThat(CursorSteps.peak(peaks, 661.7, false)).isEqualTo(238.6)
        assertThat(CursorSteps.peak(peaks, 238.6, false)).isNull()
        assertThat(CursorSteps.peak(emptyList(), 100.0, true)).isNull()
    }

    @Test fun `without a cursor the first or last peak of the window is chosen`() {
        assertThat(CursorSteps.peak(peaks, null, true, 500.0, 1500.0)).isEqualTo(661.7)
        assertThat(CursorSteps.peak(peaks, null, false, 500.0, 1500.0)).isEqualTo(1460.8)
        assertThat(CursorSteps.peak(peaks, null, true, 2000.0, 2500.0)).isEqualTo(238.6) // none in view: any peak
    }

    @Test fun `channel stepping moves one channel and is clamped`() {
        assertThat(CursorSteps.channel(cal, 1024, 300.0, 1, 0.0, 3000.0)).isWithin(1e-9).of(303.0)
        assertThat(CursorSteps.channel(cal, 1024, 300.0, -1, 0.0, 3000.0)).isWithin(1e-9).of(297.0)
        assertThat(CursorSteps.channel(cal, 1024, 0.0, -1, 0.0, 3000.0)).isWithin(1e-9).of(0.0)
        assertThat(CursorSteps.channel(cal, 1024, 3069.0, 5, 0.0, 3000.0)).isWithin(1e-9).of(3069.0)
        // No cursor yet: starts from the middle of the window.
        assertThat(CursorSteps.channel(cal, 1024, null, 1, 0.0, 600.0)).isWithin(1e-9).of(303.0)
    }

    @Test fun `zoom buttons change the window and reset restores it`() {
        val s = SpectrumPlotState()
        s.updateDomain(20.0, 3000.0)
        s.zoomBy(2.0, 1500.0)
        assertThat(s.zoomFactor).isWithin(1e-6).of(2.0)
        s.zoomBy(0.5, 1500.0)
        assertThat(s.isZoomed).isFalse()
        s.zoomBy(4.0, 1500.0)
        s.resetZoom()
        assertThat(s.zoomFactor).isWithin(1e-9).of(1.0)
    }
}
