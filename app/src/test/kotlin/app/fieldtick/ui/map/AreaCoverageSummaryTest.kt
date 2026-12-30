package app.fieldtick.ui.map

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.test.junit4.createComposeRule
import app.fieldtick.model.coverage.AreaCoverageResult
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The area panel's buttons must not move when the measured percent arrives: for a large area that takes seconds, and a layout
 * shift under the finger cancelled the first tap on "Plan a sweep".
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w400dp-h800dp-xhdpi")
class AreaCoverageSummaryTest {
    @get:Rule val rule = createComposeRule()

    @Test fun theSummaryKeepsItsHeightWhenTheResultArrives() {
        var cov by mutableStateOf<AreaCoverageResult?>(null)
        val heights = mutableListOf<Int>()
        rule.setContent {
            MaterialTheme {
                Column(Modifier.onSizeChanged { heights += it.height }) { AreaCoverageSummary(cov) }
            }
        }
        rule.waitForIdle()
        val measuring = heights.last()
        cov = AreaCoverageResult(coveredCells = 40, totalCells = 100, sampled = true, cellSizeM = 5.0)
        rule.waitForIdle()
        assertThat(heights.last()).isEqualTo(measuring)
    }
}
