package app.fieldtick.designsystem

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import app.fieldtick.model.DisplayConfig
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FtChartStyleTest {
    @get:Rule val rule = createComposeRule()

    private var normal: FtChartStyle? = null
    private var sunny: FtChartStyle? = null

    private fun compose() {
        rule.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false)) {
                normal = rememberFtChartStyle(sunlight = false)
                sunny = rememberFtChartStyle(sunlight = true)
            }
        }
        rule.waitForIdle()
    }

    @Test fun `the grid is quieter than the data and louder in sunlight`() {
        compose()
        val normal = normal!!
        val sun = sunny!!
        assertThat(normal.grid.alpha).isWithin(0.005f).of(FtChartAlpha.grid)
        assertThat(normal.gridMinor.alpha).isWithin(0.005f).of(FtChartAlpha.gridMinor)
        assertThat(sun.grid.alpha).isWithin(0.005f).of(FtChartAlpha.gridSunlight)
        assertThat(sun.bandAlpha).isGreaterThan(normal.bandAlpha)
        assertThat(sun.lineWidth).isGreaterThan(normal.lineWidth)
    }

    @Test fun `axis text uses tabular digits in the axis colour`() {
        compose()
        val style = normal!!
        assertThat(style.axisText.fontFeatureSettings).isEqualTo("tnum")
        assertThat(style.axisText.color).isEqualTo(style.axis)
        assertThat(style.cursor.alpha).isWithin(0.005f).of(FtChartAlpha.cursor)
    }

    @Test fun `band fills keep the colour and take the band alpha`() {
        compose()
        val style = normal!!
        val filled = style.band(style.line)
        assertThat(filled.alpha).isWithin(0.005f).of(style.bandAlpha)
        assertThat(filled.red).isEqualTo(style.line.red)
    }

    @Test fun `strokes are dp and ordered`() {
        assertThat(FtChartStroke.hairline).isEqualTo(1.dp)
        assertThat(FtChartStroke.hairline).isLessThan(FtChartStroke.guide)
        assertThat(FtChartStroke.guide).isLessThan(FtChartStroke.line)
        assertThat(FtChartStroke.line).isLessThan(FtChartStroke.lineSunlight)
        assertThat(FtChartStroke.marker).isLessThan(FtChartStroke.markerSelected)
    }
}
