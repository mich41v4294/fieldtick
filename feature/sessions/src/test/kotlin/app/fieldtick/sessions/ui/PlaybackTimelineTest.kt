package app.fieldtick.sessions.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import app.fieldtick.sessions.fixtures.FakeData
import app.fieldtick.sessions.fixtures.FakeMap
import app.fieldtick.sessions.fixtures.FakePlayback
import app.fieldtick.sessions.playback.PlaybackData
import app.fieldtick.sessions.playback.PlaybackIndex
import app.fieldtick.sessions.playback.PlaybackSpeed
import app.fieldtick.sessions.playback.SessionPlayback
import app.fieldtick.sessions.playback.rememberSessionPlayback
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h2600dp-xhdpi")
class PlaybackTimelineTest {
    @get:Rule val rule = createComposeRule()
    private val actions = object : SessionDetailActions {}

    private fun show(state: app.fieldtick.sessions.model.SessionDetailUiState = FakePlayback.state(), dark: Boolean = false, fontScale: Float = 1f) {
        rule.setContent {
            ShotFrame(dark = dark, fontScale = fontScale) { SessionDetailScreen(state, actions, mapSlot = { FakeMap(it) }) }
        }
        rule.waitForIdle()
    }

    private fun setProgress(fraction: Float, label: String = "Timeline position") {
        rule.onNodeWithContentDescription(label).performSemanticsAction(SemanticsActions.SetProgress) { it(fraction) }
        rule.waitForIdle()
    }

    /** What a screen reader gets: the polite live region, once the cursor has settled. */
    private fun spokenReadout(): String {
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        val live = SemanticsMatcher("polite live region") { it.config.getOrNull(SemanticsProperties.LiveRegion) == LiveRegionMode.Polite }
        return rule.onAllNodes(live).fetchSemanticsNodes().mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull() }
            .firstOrNull { it.contains("Dose rate") } ?: ""
    }

    /** Renders the screen to build/playback-shots/<name>.png (plain bitmap capture: nothing tracked is written). */
    private fun shot(name: String) {
        val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
        val file = java.io.File("build/playback-shots/$name.png").also { it.parentFile!!.mkdirs() }
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }


    // ---- renders (build/outputs/roborazzi/playback_*.png) -------------------------------------

    @Test fun render_light_compact() { show(); setProgress(0.62f); shot("playback_light") }

    /** Item UX-R3-1: 110 alarm events at font 1.3: count badges must neither overlap nor leave the track. */
    @Test fun render_many_ticks_font13() {
        val many = (0 until 110).map { i ->
            app.fieldtick.sessions.model.TimelineEvent(
                100L + i, FakeData.jachymovStart + i * 90_000L, app.fieldtick.sessions.model.TimelineKind.ALARM,
                app.fieldtick.model.AlarmLevel.WARNING, doseRate = 1.0,
            )
        }
        show(FakePlayback.state().copy(events = many), dark = true, fontScale = 1.3f)
        shot("playback_many_ticks_font13")
    }

    @Test fun render_dark_compact() { show(dark = true); setProgress(0.62f); shot("playback_dark") }

    @Config(qualifiers = "cs-rCZ-w360dp-h2900dp-xhdpi")
    @Test fun render_cs_font13() { show(fontScale = 1.3f); setProgress(0.35f, "Poloha na časové ose"); shot("playback_cs_font13") }

    @Config(qualifiers = "w1100dp-h760dp-xhdpi")
    @Test fun render_expanded() { show(); setProgress(0.62f); shot("playback_expanded") }

    @Test fun render_no_cursor_yet() { show(); shot("playback_no_cursor") }

    @Test fun render_no_altitude() { show(FakePlayback.state(FakePlayback.trackWithoutAltitude)); setProgress(0.2f); shot("playback_no_altitude") }

    // ---- behaviour ----------------------------------------------------------------------------

    @Test fun scrubbingShowsReadoutWithNotRecordedElevationWhenThereIsNone() {
        show(FakePlayback.state(FakePlayback.trackWithoutAltitude))
        rule.onNodeWithText("Drag the chart or the slider", substring = true).assertExists()
        setProgress(0.4f)
        rule.onNodeWithText("not recorded").assertExists()
        rule.onNodeWithText("From start").assertExists()
    }

    @Test fun readoutIsAPoliteLiveRegionAnnouncedOnlyOnceTheCursorSettles() {
        show()
        rule.mainClock.autoAdvance = false
        rule.onNodeWithContentDescription("Timeline position").performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        rule.mainClock.advanceTimeBy(100)
        // Still within the quiet period: nothing to announce yet.
        val live = SemanticsMatcher("polite live region") { it.config.getOrNull(SemanticsProperties.LiveRegion) == LiveRegionMode.Polite }
        assertThat(rule.onAllNodes(live).fetchSemanticsNodes().none { it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { d -> d.contains("Dose rate") } == true }).isTrue()
        rule.mainClock.advanceTimeBy(900)
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        val settled = rule.onAllNodes(live).fetchSemanticsNodes().single { it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { d -> d.contains("Dose rate") } == true }
        assertThat(settled.config[SemanticsProperties.ContentDescription].first()).contains("From start")
    }

    @Test fun eventButtonsJumpBetweenFindsAndAlarmsAndTheSliderHasTheSameActions() {
        show()
        rule.onNodeWithContentDescription("Next event").performClick()
        rule.waitForIdle()
        // The first alarm of the fixture walk is at 10:40.
        assertThat(spokenReadout()).startsWith("10:40")
        rule.onNodeWithContentDescription("Next event").performClick()
        rule.waitForIdle()
        assertThat(spokenReadout()).startsWith("10:42")
        rule.onNodeWithContentDescription("Previous event").performClick()
        rule.waitForIdle()
        assertThat(spokenReadout()).startsWith("10:40")
        rule.onNodeWithContentDescription("Timeline position").assert(
            SemanticsMatcher("has next/previous event actions") {
                val labels = it.config.getOrNull(SemanticsActions.CustomActions).orEmpty().map { a -> a.label }
                "Next event" in labels && "Previous event" in labels
            },
        )
    }

    @Test fun playAdvancesTheCursorAtTheChosenSpeedAndPauseStopsIt() {
        show()
        // The frame loop never goes idle while playing: step the clock by hand instead of letting waitForIdle run the walk to its end.
        rule.mainClock.autoAdvance = false
        rule.onNodeWithText("Play").performClick()
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("Pause").assertExists()
        // At 10x, 4.5 s of real time is 45 s of the walk: the readout is somewhere inside the first minute.
        rule.mainClock.advanceTimeBy(4_000)
        rule.onNodeWithText("Pause").performClick()
        rule.mainClock.advanceTimeBy(100)
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        rule.onNodeWithText("Play").assertIsEnabled()
        // 4.5 s at 10x from the start: 9:12 plus 45 s.
        assertThat(spokenReadout()).startsWith("9:12")
    }

    @Test fun cursorSurvivesRotationAndProcessDeath() {
        val restore = StateRestorationTester(rule)
        var playback: SessionPlayback? = null
        restore.setContent {
            val data = PlaybackData(PlaybackIndex.of(FakePlayback.track, FakeData.chart), emptyList(), FakeData.jachymovStart, FakeData.jachymovEnd)
            playback = rememberSessionPlayback(1L, data)
        }
        rule.runOnIdle { playback!!.seek(FakeData.jachymovStart + 3_600_000); playback!!.chooseSpeed(PlaybackSpeed.X60) }
        restore.emulateSavedInstanceStateRestore()
        rule.runOnIdle {
            assertThat(playback!!.cursorMs).isEqualTo(FakeData.jachymovStart + 3_600_000)
            assertThat(playback!!.speed).isEqualTo(PlaybackSpeed.X60)
            assertThat(playback!!.playing).isFalse()
        }
    }

    @Test fun tappingTheChartMovesTheCursorAndTheReadout() {
        show()
        rule.onNodeWithContentDescription("Dose-rate chart", substring = true).performTouchInput { click(center) }
        rule.waitForIdle()
        rule.onNodeWithText("From start").assertExists()
        rule.onNodeWithContentDescription("Dose-rate chart", substring = true).assert(hasContentDescription("avg", substring = true))
    }
}
