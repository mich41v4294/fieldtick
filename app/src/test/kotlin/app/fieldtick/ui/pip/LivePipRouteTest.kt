package app.fieldtick.ui.pip

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.FieldTickApp
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.alarms.AlarmKind
import app.fieldtick.engine.AlarmInfo
import app.fieldtick.engine.AlarmItem
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.AlarmLevel
import app.fieldtick.ui.live.LiveFixtures
import app.fieldtick.ui.shell.TestGraph
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What the picture-in-picture window shows ([LivePipRoute]) against the live survey state: it follows new readings and
 * alarms while it is shown, says the value to TalkBack, and offers nothing to tap or focus (the system owns taps on the
 * window: expand or close).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w240dp-h180dp-xxhdpi")
class LivePipRouteTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val app: FieldTickApp = ApplicationProvider.getApplicationContext()

    @After fun tearDown() {
        app.graphOverride = null
    }

    private fun graph(state: SurveyState): TestGraph = TestGraph(app, state).also { app.graphOverride = it }

    private fun survey(cps: Double, level: AlarmLevel): SurveyState {
        val s = LiveFixtures.simulatorSurvey(cps = cps, now = System.currentTimeMillis())
        val alarms = if (level == AlarmLevel.NONE) AlarmInfo() else AlarmInfo(
            level,
            listOf(AlarmItem(AlarmKind.RELATIVE, level, "Relative", acknowledged = false, sinceElapsedMs = LiveFixtures.NOW_ELAPSED - 1_000)),
        )
        return s.copy(alarms = alarms)
    }

    private fun show() {
        compose.setContent { FieldTickTheme(colorScheme = FieldTickPalettes.light) { LivePipRoute() } }
        compose.waitForIdle()
    }

    /** The merged description of the value row ("0.41 µSv/h, elevated | rising": value, unit, level, trend). */
    private fun valueDescription(): String {
        val unit = SemanticsMatcher("describes a dose rate") { n ->
            n.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.any { it.contains("Sv/h") }
        }
        val nodes = compose.onAllNodes(unit).fetchSemanticsNodes()
        assertThat(nodes).hasSize(1)
        return nodes.single().config[SemanticsProperties.ContentDescription].joinToString(" | ")
    }

    @Test fun `shows the live value with an accessible description`() {
        graph(survey(cps = 62.0, level = AlarmLevel.NOTICE))
        show()
        compose.onNodeWithTag("live_pip").assertExists()
        val d = valueDescription()
        // 62 cps on the fixture's 150 cps per µSv/h: the value, its unit and the level in words.
        assertThat(d).contains("0.41")
        assertThat(d).contains("Sv/h")
        assertThat(d).contains("elevated")
    }

    @Test fun `follows new readings and alarms while shown`() {
        val g = graph(survey(cps = 62.0, level = AlarmLevel.NOTICE))
        show()
        val before = valueDescription()
        compose.runOnIdle { g.surveyState.value = survey(cps = 1_500.0, level = AlarmLevel.DANGER) }
        compose.waitUntil(5_000) { runCatching { valueDescription() != before }.getOrDefault(false) }
        val after = valueDescription()
        assertThat(after).contains("very high")
        assertThat(after).isNotEqualTo(before)
        // And back to calm.
        compose.runOnIdle { g.surveyState.value = survey(cps = 18.0, level = AlarmLevel.NONE) }
        compose.waitUntil(5_000) { runCatching { valueDescription().contains("normal") }.getOrDefault(false) }
    }

    @Test fun `a lost connection replaces the value with the link state`() {
        val g = graph(survey(cps = 62.0, level = AlarmLevel.NONE))
        show()
        valueDescription()
        compose.runOnIdle { g.surveyState.value = SurveyState() }
        compose.waitUntil(5_000) {
            compose.onAllNodes(SemanticsMatcher("describes a dose rate") { n ->
                n.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.any { it.contains("Sv/h") }
            }).fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("live_pip").assertExists()
    }

    @Test fun `nothing in the window can be tapped, focused or scrolled`() {
        graph(survey(cps = 62.0, level = AlarmLevel.WARNING))
        show()
        compose.onAllNodes(hasClickAction(), useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Focused), useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodes(hasScrollAction(), useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText), useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodesWithTag("live_pip").assertCountEquals(1)
    }

    @Test fun `the chart and the battery are described too`() {
        graph(survey(cps = 62.0, level = AlarmLevel.NONE))
        show()
        // The battery (82 % in the fixture) and the chart carry their own descriptions.
        compose.onAllNodes(hasContentDescription("82", substring = true)).fetchSemanticsNodes().let { assertThat(it).isNotEmpty() }
        val described = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription)).fetchSemanticsNodes()
        assertThat(described.size).isAtLeast(3)
    }
}
