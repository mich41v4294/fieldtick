package app.fieldtick.live

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.expressiveLightColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.HeroValue
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Behaviour and accessibility of the Live screen: callbacks, labels, live regions, motion. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w400dp-h1600dp-xxhdpi")
class LiveInteractionTest {
    @get:Rule val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private val actions = LiveActions(
        onToggleHero = { calls += "hero" },
        onToggleMute = { calls += "mute" },
        onAnnounce = { calls += "announce" },
        onMarkFind = { calls += "find" },
        onSetBackground = { calls += "bg" },
        onCancelBackground = { calls += "bgCancel" },
        onAcknowledgeAlarms = { calls += "ack" },
        onStopRecording = { calls += "stopRec" },
        onStopSurvey = { calls += "stopSurvey" },
        onLocatorBeep = { calls += "locator" },
        onNavigateToDetector = { calls += "navigate" },
        onConnect = { calls += "connect" },
        onChartRangeChange = { calls += "range:$it" },
        onChartLogScaleChange = { calls += "log:$it" },
        onSaveRockAsFind = { calls += "save" },
        onDiscardRockResult = { calls += "discard" },
        onStopRockMeasurement = { calls += "rockStop" },
        onFixAlarmNotifications = { calls += "fixNotifications" },
        onOpenStatus = { calls += "status" },
    )

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    private fun show(state: LiveUiState, autoAdvance: Boolean = true) {
        compose.mainClock.autoAdvance = autoAdvance
        compose.setContent {
            MaterialExpressiveTheme(colorScheme = expressiveLightColorScheme()) {
                Surface(Modifier.fillMaxSize()) { LiveScreen(state, actions) }
            }
        }
    }

    @Test fun blockedAlarmNotificationsWarnAndOfferAFix() {
        show(LiveSamples.calm().copy(alarmNotificationsBlocked = true))
        compose.onNodeWithText("Alarm notifications are blocked").assertExists()
        compose.onNodeWithText("Fix").performClick()
        assertThat(calls).containsExactly("fixNotifications")
    }

    @Test fun noNotificationWarningByDefault() {
        show(LiveSamples.calm())
        compose.onNodeWithText("Alarm notifications are blocked").assertDoesNotExist()
    }

    private fun res() = RuntimeEnvironment.getApplication().resources

    @Test fun heroIsAPoliteLiveRegionAndToggles() {
        show(LiveSamples.notice(res()))
        val hero = compose.onNode(hasContentDescription("microsieverts per hour", substring = true))
        hero.assert(hasContentDescription("0.49 microsieverts per hour, elevated, 4.1 times background"))
        hero.assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        hero.performClick()
        assertThat(calls).containsExactly("hero")
    }

    /** Counting noise must not make TalkBack talk; a real change (> 20 %) or a level change must. */
    @Test fun heroLiveRegionHasHysteresis() {
        val base = LiveSamples.calm()
        fun at(usvh: Double, level: AlarmLevel = AlarmLevel.NONE) =
            base.copy(level = level, reading = base.reading!!.copy(doseRateMicroSvH = usvh, ratio = null, wallMs = base.nowWallMs))
        var state by mutableStateOf(at(0.121))
        compose.setContent {
            MaterialExpressiveTheme(colorScheme = expressiveLightColorScheme()) { LiveScreen(state, actions) }
        }
        val desc = { compose.onNode(hasContentDescription("per hour", substring = true)).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single() }
        assertThat(desc()).isEqualTo("0.12 microsieverts per hour, normal")
        state = at(0.138); compose.waitForIdle()
        assertThat(desc()).isEqualTo("0.12 microsieverts per hour, normal") // +14 %: noise, stays
        state = at(0.104); compose.waitForIdle()
        assertThat(desc()).isEqualTo("0.12 microsieverts per hour, normal") // −14 %: stays
        state = at(0.16); compose.waitForIdle()
        assertThat(desc()).isEqualTo("0.16 microsieverts per hour, normal") // +32 %: re-announce
        state = at(0.17, AlarmLevel.NOTICE); compose.waitForIdle()
        assertThat(desc()).isEqualTo("0.17 microsieverts per hour, elevated") // level change: always
    }

    /** Glove mode: every clickable target is at least 64 × 64 dp, even at 360 dp width. */
    @Test @Config(qualifiers = "w360dp-h1800dp-xxhdpi")
    fun gloveModeTargetsAreAtLeast64dp() {
        show(LiveSamples.notice(res(), app.fieldtick.model.DisplayConfig(gloveMode = true)))
        val minPx = with(compose.density) { 64.dp.toPx() } - 0.5f
        val small = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().filter {
            it.touchBoundsInRoot.width < minPx || it.touchBoundsInRoot.height < minPx
        }.map { (it.config.getOrNull(SemanticsProperties.ContentDescription) ?: it.config.getOrNull(SemanticsProperties.Text)).toString() + " " + it.touchBoundsInRoot }
        assertThat(small).isEmpty()
    }

    @Test fun cpsHeroDescribesCounts() {
        show(LiveSamples.calm(app.fieldtick.model.DisplayConfig(hero = HeroValue.CPS)))
        compose.onNode(hasContentDescription("19 counts per second", substring = true)).assertExists()
    }

    /** The icon-only Stop survey FAB asks for confirmation before it disconnects, separate from Stop session. */
    @Test fun stopSurveyIsSeparateFromStoppingRecordingAndConfirms() {
        show(LiveSamples.calm().copy(surveying = true))
        compose.onNodeWithContentDescription("Disconnect and stop survey").performClick()
        assertThat(calls).isEmpty()
        compose.onNodeWithText("Stop survey?").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        assertThat(calls).isEmpty()
        compose.onNodeWithContentDescription("Disconnect and stop survey").performClick()
        compose.onNodeWithText("Stop survey").performClick()
        assertThat(calls).containsExactly("stopSurvey")
    }

    @Test fun stopSurveyButtonOnlyDuringASurvey() {
        show(LiveSamples.calm())
        compose.onNodeWithContentDescription("Disconnect and stop survey").assertDoesNotExist()
    }

    /**
     * While a survey runs the Stop survey FAB sits on the same line as the toolbar, to the right
     * of "Mark find", with the same size, fully on screen.
     */
    @Test fun stopSurveySitsRightOfMarkFindWithTheSameSize() {
        show(LiveSamples.calm().copy(surveying = true))
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val stop = compose.onNodeWithContentDescription("Disconnect and stop survey").fetchSemanticsNode().boundsInRoot
        val fab = compose.onNodeWithContentDescription("Mark find").fetchSemanticsNode().boundsInRoot
        val tol = with(compose.density) { 2.dp.toPx() }
        assertThat(stop.left).isAtLeast(fab.right)
        assertThat(stop.right).isAtMost(root.right)
        assertThat(stop.width).isWithin(tol).of(fab.width)
        assertThat(stop.height).isWithin(tol).of(fab.height)
        assertThat(stop.center.y).isWithin(tol).of(fab.center.y)
        // Recording controls stay in the session card.
        compose.onNodeWithContentDescription("Recording options").assertExists()
    }

    /** Short landscape: Stop survey sits directly below the "Mark find" FAB of the vertical toolbar. */
    @Test @Config(qualifiers = "w800dp-h400dp-land-xxhdpi")
    fun stopSurveyIsBelowMarkFindInShortLandscape() {
        show(LiveSamples.calm().copy(surveying = true))
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val stopNode = compose.onNodeWithContentDescription("Disconnect and stop survey")
        val stop = stopNode.fetchSemanticsNode().boundsInRoot
        val fab = compose.onNodeWithContentDescription("Mark find").fetchSemanticsNode().boundsInRoot
        val tol = with(compose.density) { 2.dp.toPx() }
        assertThat(stop.bottom).isAtMost(root.bottom)
        assertThat(stop.top).isAtLeast(fab.bottom)
        assertThat(stop.top - fab.bottom).isAtMost(with(compose.density) { 32.dp.toPx() })
        assertThat(stop.width).isWithin(tol).of(fab.width)
        assertThat(stop.center.x).isWithin(tol).of(fab.center.x)
    }

    @Test fun announceAndBackgroundNeedAConnectedDetector() {
        show(LiveSamples.calm().copy(
            surveying = true,
            link = LinkUiState(state = app.fieldtick.model.LinkState.RECONNECTING),
        ))
        compose.onNodeWithContentDescription("Announce reading").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Set background").assertIsNotEnabled()
    }

    @Test fun stopSurveyRemainsAvailableWhileDetectorIsReconnecting() {
        show(LiveSamples.calm().copy(
            surveying = true,
            link = LinkUiState(state = app.fieldtick.model.LinkState.RECONNECTING),
        ))
        compose.onNodeWithContentDescription("Recording options").assertExists()
    }

    @Test fun toolbarActionsHaveLabelsAndFire() {
        show(LiveSamples.calm())
        compose.onNodeWithContentDescription("Mute").performClick()
        compose.onNodeWithContentDescription("Announce reading").performClick()
        compose.onNodeWithContentDescription("Set background").performClick()
        compose.onNodeWithContentDescription("Mark find").performClick()
        assertThat(calls).containsExactly("mute", "announce", "bg", "find").inOrder()
    }

    @Test fun detectorPillOpensDeviceSettings() {
        show(LiveSamples.calm())
        compose.onNodeWithContentDescription("Detector RC-110 · 001234").performClick()
        assertThat(calls).containsExactly("status")
    }

    @Test fun muteIsAToggleWithState() {
        show(LiveSamples.calm().let { it.copy(audio = it.audio.copy(muted = true)) })
        compose.onNodeWithContentDescription("Mute").assertIsOn()
        // The sound chip names the sound profile first, then where the sound goes ("Audio muted").
        compose.onNode(hasContentDescription("Audio muted", substring = true)).assertExists()
    }

    @Test fun setBackgroundDisabledWhileCapturingOrDisconnected() {
        show(LiveSamples.backgroundCapture())
        compose.onNodeWithContentDescription("Set background").assertIsNotEnabled()
        compose.onNodeWithText("Cancel").performClick()
        assertThat(calls).containsExactly("bgCancel")
    }

    @Test fun alarmAcknowledge() {
        show(LiveSamples.danger(res()))
        compose.onNodeWithText("Dose rate above warning level", substring = true).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive),
        )
        compose.onNodeWithText("Acknowledge").performClick()
        assertThat(calls).containsExactly("ack")
    }

    @Test fun connectionLostShowsNoDataAndFindCard() {
        show(LiveSamples.connectionLost(res()))
        compose.onNodeWithContentDescription("NO DATA, Connection lost").assertExists()
        // The stale value is never shown as the big number.
        compose.onNode(hasText("0.13")).assertDoesNotExist()
        compose.onNodeWithText("Locator beep").assertIsNotEnabled()
        compose.onNodeWithText("Navigate").performScrollTo().assertIsEnabled().performClick()
        assertThat(calls).containsExactly("navigate")
    }

    @Test fun reconnectingAllowsLocatorBeep() {
        show(LiveSamples.reconnecting())
        compose.onNodeWithText("Locator beep").performScrollTo().performClick()
        assertThat(calls).containsExactly("locator")
    }

    @Test fun chartControls() {
        show(LiveSamples.calm())
        compose.onNodeWithText("30\u00A0min").performScrollTo().performClick()
        compose.onNodeWithText("Log").performScrollTo().performClick()
        assertThat(calls).containsExactly("range:MIN_30", "log:true").inOrder()
        compose.onNode(hasContentDescription("Chart of Dose rate", substring = true)).assertExists()
    }

    @Test fun chartRangesAreASelectableRadioGroup() {
        show(LiveSamples.calm())
        compose.onNodeWithTag("live_chart_ranges").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.SelectableGroup, Unit),
        )
        compose.onNodeWithText("5\u00A0min")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        compose.onNodeWithText("30\u00A0min")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
    }

    @Test fun disconnectedOffersConnect() {
        show(LiveSamples.disconnected())
        compose.onNodeWithText("Connect detector").performClick()
        assertThat(calls).containsExactly("connect")
    }

    @Test fun recordingStop() {
        show(LiveSamples.calm())
        compose.onNodeWithText("Stop session").performScrollTo().performClick()
        assertThat(calls).isEmpty()
        compose.onAllNodesWithText("Stop session").onLast().performClick()
        assertThat(calls).containsExactly("stopRec")
    }

    @Test fun rockResultSaveAndDiscard() {
        show(LiveSamples.rockResult(res()))
        compose.onNodeWithText("Save as find").performClick()
        compose.onNodeWithText("Discard").performClick()
        assertThat(calls).containsExactly("save", "discard").inOrder()
    }

    @Test fun rockMeasuringStop() {
        show(LiveSamples.rockMeasuring().copy(recording = RecordingUiState()))
        compose.onNodeWithText("Stop").performClick()
        assertThat(calls).contains("rockStop")
    }

    @Test fun staleReadingIsNeverShownAsLiveEvenIfLinkSaysConnected() {
        val s = LiveSamples.calm()
        show(s.copy(nowWallMs = s.nowWallMs + 8_000))
        compose.onNodeWithContentDescription("NO DATA, Connection lost").assertExists()
        compose.onNode(hasText("19.4")).assertDoesNotExist() // cps tile shows a dash
    }

    @Test fun nonFiniteErrorsDoNotCrash() {
        val s = LiveSamples.calm()
        show(s.copy(reading = s.reading!!.copy(cpsErrPct = Double.NaN, doseRateErrPct = Double.POSITIVE_INFINITY, ratio = Double.NaN, sigma = Double.NEGATIVE_INFINITY)))
        compose.onNodeWithText("±?", useUnmergedTree = true).assertExists()
    }

    /**
     * "Remove animations": the danger hero must not keep an infinite halo pulse (WCAG 2.2.2/2.3.1) — with the clock
     * auto-advancing the composition goes idle, which an infinite transition would prevent.
     */
    @Test fun reducedMotionLeavesNoInfiniteAnimationRunning() {
        show(LiveSamples.danger(res()).copy(reduceMotion = true))
        compose.waitForIdle()
        compose.onNodeWithText("15.2", useUnmergedTree = true).assertExists()
    }

    /** With full motion (breathing, halo pulse, wavy indicators) the screen still composes and settles a frame. */
    @Test fun fullMotionDoesNotHang() {
        show(LiveSamples.danger(res()).copy(reduceMotion = false), autoAdvance = false)
        compose.mainClock.advanceTimeBy(5_000)
        compose.onNodeWithText("15.2", useUnmergedTree = true).assertExists()
    }
}
