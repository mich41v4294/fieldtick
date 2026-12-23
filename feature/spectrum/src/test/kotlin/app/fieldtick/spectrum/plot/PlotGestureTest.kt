package app.fieldtick.spectrum.plot

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.click
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.unit.dp
import app.fieldtick.signal.spectrum.EnergyResolution
import app.fieldtick.signal.spectrum.Series
import app.fieldtick.spectrum.SpectrumColors
import app.fieldtick.spectrum.SyntheticSpectra
import app.fieldtick.spectrum.TestTheme
import app.fieldtick.spectrum.TestThemed
import app.fieldtick.spectrum.YUnit
import androidx.compose.material3.MaterialTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Exercises the real pointer handling inside a vertically scrolling parent (as on the screen). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // the plot maps touches to energy with the last drawn geometry
@Config(qualifiers = "w412dp-h900dp-xhdpi")
class PlotGestureTest {
    @get:Rule val rule = createComposeRule()

    private val state = SpectrumPlotState()

    private fun setUp() {
        val data = SyntheticSpectra.uraninite()
        val res = EnergyResolution()
        val content = PlotContent(
            model = PlotModel.build(data, null, null, YUnit.COUNTS, subtract = false, smooth = false),
            log = true,
            markers = markerLinesFor(setOf(Series.U238), res),
            peaks = emptyList(),
            showPeaks = true,
            rois = null,
            showRois = false,
            showBackground = false,
            showCompare = false,
            resolution = res,
        )
        rule.setContent {
            TestThemed(TestTheme.LIGHT) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    SpectrumPlot(content, state, SpectrumColors.from(MaterialTheme.colorScheme, false), Modifier.fillMaxWidth().height(320.dp).testTag("plot"))
                    Spacer(Modifier.height(1500.dp))
                }
            }
        }
        rule.waitForIdle()
        // Robolectric only draws on demand; the plot maps touches with the geometry of the last frame,
        // which on a device always exists before the first touch.
        rule.onNodeWithTag("plot").captureToImage()
    }

    @Test fun pinchZoomsTheEnergyAxis() {
        setUp()
        assertThat(state.isZoomed).isFalse()
        rule.onNodeWithTag("plot").performTouchInput {
            pinch(
                start0 = center + Offset(-40f, 0f), end0 = center + Offset(-300f, 0f),
                start1 = center + Offset(40f, 0f), end1 = center + Offset(300f, 0f),
            )
        }
        rule.waitForIdle()
        assertThat(state.zoomFactor).isGreaterThan(2.0)
    }

    @Test fun horizontalDragScrubsCrosshair() {
        setUp()
        rule.onNodeWithTag("plot").performTouchInput {
            swipe(Offset(width * 0.3f, height * 0.5f), Offset(width * 0.6f, height * 0.5f), durationMillis = 300)
        }
        rule.waitForIdle()
        val cur = state.cursorKeV
        assertThat(cur).isNotNull()
        assertThat(cur!!).isGreaterThan(state.windowMinKeV + (state.windowMaxKeV - state.windowMinKeV) * 0.4)
    }

    @Test fun tapPlacesCrosshairAndDoubleTapResets() {
        setUp()
        state.showRange(500.0, 800.0)
        rule.onNodeWithTag("plot").performTouchInput { click(center) }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(500)
        assertThat(state.cursorKeV).isNotNull()
        rule.onNodeWithTag("plot").performTouchInput { doubleClick(center) }
        rule.waitForIdle()
        assertThat(state.isZoomed).isFalse()
        assertThat(state.cursorKeV).isNull()
    }

    @Test fun verticalDragIsLeftToTheParentScroll() {
        setUp()
        rule.onNodeWithTag("plot").performTouchInput {
            swipe(Offset(width * 0.5f, height * 0.8f), Offset(width * 0.5f, height * 0.1f), durationMillis = 200)
        }
        rule.waitForIdle()
        assertThat(state.cursorKeV).isNull()
        assertThat(state.isZoomed).isFalse()
    }
}
