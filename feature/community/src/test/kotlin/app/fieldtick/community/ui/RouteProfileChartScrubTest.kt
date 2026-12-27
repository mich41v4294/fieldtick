package app.fieldtick.community.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.fieldtick.community.data.CommunityColors
import app.fieldtick.community.data.RouteSample
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The dose-along-route chart is scrubbed like the session dose-rate chart: tap places the marker
 * (tap again clears), a horizontal drag moves it, and the scrubbed sample is published for the map.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class RouteProfileChartScrubTest {
    @get:Rule val rule = createComposeRule()

    private val samples = listOf(
        RouteSample(50.0, 14.0, 0.1, null),
        RouteSample(50.001, 14.001, 0.5, null),
        RouteSample(50.002, 14.002, 0.2, null),
    )

    private fun chart() = rule.onNode(hasContentDescription("Dose rate along the route chart", substring = true))

    @Test
    fun tapPublishesTheNearestSampleAndSecondTapClearsIt() {
        var hit: RouteScrubHit? = null
        rule.setContent {
            MaterialTheme {
                RouteProfileChart(samples, CommunityColors(), Modifier.size(300.dp, 100.dp), onScrubChange = { hit = it })
            }
        }
        chart().performTouchInput { click(center) }
        rule.waitForIdle()
        assertThat(hit).isNotNull()
        assertThat(hit!!.index).isEqualTo(1) // the middle of three samples
        assertThat(hit!!.sample.microSvH).isEqualTo(0.5)
        chart().assert(hasContentDescription("at sample 2 of 3", substring = true))

        chart().performTouchInput { click(center) }
        rule.waitForIdle()
        assertThat(hit).isNull()
    }

    @Test
    fun horizontalDragMovesTheScrubbedSample() {
        val hits = ArrayList<RouteScrubHit?>()
        rule.setContent {
            MaterialTheme {
                RouteProfileChart(samples, CommunityColors(), Modifier.size(300.dp, 100.dp), onScrubChange = { hits += it })
            }
        }
        chart().performTouchInput {
            down(Offset(10f, 50f))
            moveBy(Offset(270f, 0f))
            up()
        }
        rule.waitForIdle()
        assertThat(hits.last()).isNotNull()
        assertThat(hits.last()!!.index).isEqualTo(2) // dragged to the right end
        // The scrub survives the drag end (it is only cleared by a second tap or a cancelled drag).
        assertThat(hits.last()!!.sample).isEqualTo(samples[2])
    }

    @Test
    fun tooFewSamplesPublishNoScrub() {
        var hit: RouteScrubHit? = null
        rule.setContent {
            MaterialTheme {
                RouteProfileChart(samples.take(1), CommunityColors(), Modifier.size(300.dp, 100.dp), onScrubChange = { hit = it })
            }
        }
        rule.waitForIdle()
        assertThat(hit).isNull()
    }
}