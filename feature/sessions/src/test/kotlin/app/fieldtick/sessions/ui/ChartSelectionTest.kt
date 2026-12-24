package app.fieldtick.sessions.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performTouchInput
import app.fieldtick.sessions.fixtures.FakeData
import app.fieldtick.sessions.ui.chart.DoseRateChart
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChartSelectionTest {
    @get:Rule val rule = createComposeRule()

    @Test fun tapPublishesAccessibleSelectionAndSecondTapClearsIt() {
        var selection: SessionChartSelection? = null
        rule.setContent {
            ShotFrame {
                Box(Modifier.fillMaxSize()) {
                    DoseRateChart(points = FakeData.chart, onScrubChange = { selection = it })
                }
            }
        }
        val chart = rule.onNode(hasContentDescription("Dose-rate chart", substring = true))
        chart.performTouchInput { click(center) }
        rule.waitForIdle()
        assertThat(selection).isNotNull()
        assertThat(selection!!.timeMs).isGreaterThan(0)
        chart.assert(hasContentDescription("avg", substring = true))

        chart.performTouchInput { click(center) }
        rule.waitForIdle()
        assertThat(selection).isNull()
    }
}
