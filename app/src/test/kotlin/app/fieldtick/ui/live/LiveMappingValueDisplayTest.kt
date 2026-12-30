package app.fieldtick.ui.live

import app.fieldtick.engine.LiveReading
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.AppSettings
import app.fieldtick.model.ValueDisplay
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The hero's value and its ± come from the same source and metric, in both display modes. */
class LiveMappingValueDisplayTest {
    /** A RadiaCode-like reading: count-rate error 4.3 %, dose-rate error 15 %, smoothed values with smaller errors. */
    private fun reading(): LiveReading = LiveFixtures.reading(cps = 40.0).copy(
        cps = 40.0, cpsErrPct = 4.3, doseRateMicroSvH = 0.30, doseRateErrPct = 15.0,
        smoothedCps = 38.0, smoothedCpsErrPct = 2.0, smoothedDoseRateMicroSvH = 0.28, smoothedDoseRateErrPct = 7.0,
        ratio = 2.0, smoothedRatio = 1.9,
    )

    private fun map(mode: ValueDisplay) = LiveMapping.map(
        LiveFixtures.simulatorSurvey().copy(reading = reading()),
        LiveExtras(
            nowWallMs = LiveFixtures.NOW, nowElapsedMs = LiveFixtures.NOW_ELAPSED,
            settings = AppSettings(display = DisplayConfig(valueDisplay = mode)),
        ),
        LiveFixtures.Strings,
    ).reading!!

    @Test fun doseHeroGetsTheDoseRateErrorNotTheCountRateError() {
        val r = map(ValueDisplay.DETECTOR)
        assertThat(r.doseRateErrPct).isEqualTo(15.0)
        assertThat(r.cpsErrPct).isEqualTo(4.3)
        assertThat(r.doseRateErrPct).isNotEqualTo(r.cpsErrPct)
    }

    @Test fun detectorModeShowsTheRawValuesWithTheDeviceErrors() {
        val r = map(ValueDisplay.DETECTOR)
        assertThat(r.cps).isEqualTo(40.0)
        assertThat(r.doseRateMicroSvH).isEqualTo(0.30)
        assertThat(r.ratio).isEqualTo(2.0)
    }

    @Test fun smoothedModeIsTheDefaultAndShowsTheSmoothedValuesWithTheirOwnErrors() {
        assertThat(DisplayConfig().valueDisplay).isEqualTo(ValueDisplay.SMOOTHED)
        val r = map(ValueDisplay.SMOOTHED)
        assertThat(r.cps).isEqualTo(38.0)
        assertThat(r.cpsErrPct).isEqualTo(2.0)
        assertThat(r.doseRateMicroSvH).isEqualTo(0.28)
        assertThat(r.doseRateErrPct).isEqualTo(7.0)
        assertThat(r.ratio).isEqualTo(1.9)
    }
}
