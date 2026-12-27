package app.fieldtick.sessions.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import app.fieldtick.model.profile.ElevationProfiles
import app.fieldtick.model.profile.ProfileInput
import app.fieldtick.sessions.chart.ProfileAxis
import app.fieldtick.sessions.model.ElevationProfileUi
import app.fieldtick.sessions.ui.chart.ElevationProfileChart
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ElevationProfileChartTest {
    @get:Rule val rule = createComposeRule()

    private val ui: ElevationProfileUi = run {
        val inputs = List(300) { i ->
            val frac = i / 299.0
            ProfileInput(
                5_000_000L + i * 1_000L, frac * 2_000.0, 50.0 + frac * 0.02, 12.0,
                altitudeM = 300.0 + 60.0 * frac, pressureHpa = null, doseRateMicroSvH = if (i == 200) 1.8 else 0.12,
            )
        }
        val p = ElevationProfiles.build(inputs)!!
        ElevationProfileUi(p, p.points.map { 0xFF2E7D5B.toInt() })
    }

    private fun show(onSelected: (SessionChartSelection?) -> Unit, initial: SessionChartSelection? = null) {
        rule.setContent {
            var selection by remember { mutableStateOf(initial) }
            ShotFrame {
                Box(Modifier.fillMaxSize()) {
                    ElevationProfileChart(ui, ProfileAxis.DISTANCE, selection, { selection = it; onSelected(it) })
                }
            }
        }
    }

    @Test fun summaryDescribesTotalsAndPeak() {
        show({})
        val cd = rule.onNode(hasContentDescription("profile", substring = true)).fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.ContentDescription)!!.joinToString()
        assertThat(cd).contains("Ascent")
        assertThat(cd).contains("Peak dose rate")
    }

    @Test fun tapSelectsAndSecondTapClears() {
        var last: SessionChartSelection? = null
        show({ last = it })
        val chart = rule.onNode(hasContentDescription("profile", substring = true))
        chart.performTouchInput { click(center) }
        rule.waitForIdle()
        assertThat(last).isNotNull()
        assertThat(last!!.timeMs).isIn(ui.profile.startMs..ui.profile.endMs)
        chart.performTouchInput { click(center) }
        rule.waitForIdle()
        assertThat(last).isNull()
    }

    @Test fun accessibilityActionsStepThroughSegments() {
        val times = ArrayList<Long>()
        show({ it?.let { s -> times += s.timeMs } })
        val chart = rule.onNode(hasContentDescription("profile", substring = true))
        // Fetch the actions afresh each time: the lambdas are rebuilt with the selection they step from.
        fun act(label: String) {
            val a = chart.fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions)!!.first { it.label == label }
            rule.runOnIdle { a.action() }
            rule.waitForIdle()
        }
        assertThat(chart.fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions)!!.none { it.label == "Reset zoom" }).isTrue()
        act("Next segment"); act("Next segment"); act("Next segment")
        assertThat(times).isInStrictOrder()
        assertThat(times).hasSize(3)
        act("Previous segment")
        assertThat(times.last()).isLessThan(times[2])
        // The cursor is exposed as the state description for TalkBack.
        val state = chart.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)
        assertThat(state).contains("elevation")
    }

    @Test fun selectionFromOutsideIsShownAsStateDescription() {
        show({}, initial = SessionChartSelection(ui.profile.startMs + 100_000L, 0.1, 0.1))
        val chart = rule.onNode(hasContentDescription("profile", substring = true))
        assertThat(chart.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)).isNotNull()
    }

}
