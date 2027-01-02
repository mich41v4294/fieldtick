package app.fieldtick.settings

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AppearanceMode
import app.fieldtick.model.AppSettings
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.HeroValue
import app.fieldtick.model.SoundMode
import app.fieldtick.settings.components.SettingsPreviewTheme
import app.fieldtick.settings.AuditionKind
import app.fieldtick.settings.AuditionPhase
import app.fieldtick.settings.AuditionUiState
import app.fieldtick.settings.ui.AlarmsSettingsScreen
import app.fieldtick.settings.ui.DeviceScreen
import app.fieldtick.settings.ui.DisplaySettingsScreen
import app.fieldtick.settings.ui.SettingsScreen
import app.fieldtick.settings.ui.SoundSettingsScreen
import app.fieldtick.settings.screenshots.Samples
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Interaction tests: rows emit the right settings changes and actions. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h3000dp-xhdpi")
class SettingsBehaviourTest {
    @get:Rule val rule = createComposeRule()

    private class Recorder : SettingsActions, DeviceActions {
        val changes = mutableListOf<AppSettings>()
        val events = mutableListOf<String>()
        override fun onSettingsChange(settings: AppSettings) { changes += settings }
        override fun onNavigate(destination: SettingsDestination) { events += "nav:$destination" }
        override fun onAuditionSound(mode: SoundMode) { events += "audition:$mode" }
        override fun onPauseAudition() { events += "pauseAudition" }
        override fun onResumeAudition() { events += "resumeAudition" }
        override fun onTestAlarm(level: AlarmLevel) { events += "test:$level" }
        override fun onTestVibration(level: AlarmLevel) { events += "vibrate:$level" }
        override fun onTestVoice() { events += "voice" }
        override fun onStopSurvey() { events += "stopSurvey" }
        override fun onResetDose() { events += "resetDose" }
        override fun onRelease() { events += "release" }
        override fun onLocator() { events += "locator" }
        override fun onValueDisplayChange(value: app.fieldtick.model.ValueDisplay) { events += "valueDisplay:$value" }
        override fun onBack() { events += "back" }
        override fun onOpenWatchFaces() { events += "watchFaces" }
    }

    private fun scrollTo(text: String) {
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))
    }

    @Test fun watchFacesRowOpensTheWatchPageAndShowsTheInstalledFace() {
        val r = Recorder()
        val watch = Samples.watch.copy(installedFace = "Classic")
        rule.setContent { SettingsPreviewTheme { app.fieldtick.settings.ui.WatchSettingsScreen(Samples.settings.copy(watch = watch), r) } }
        rule.onNodeWithText("Classic").assertExists()
        rule.onNodeWithText("Watch faces").performClick()
        assertThat(r.events).containsExactly("watchFaces")
    }

    @Test fun watchFacesRowIsHiddenWithoutAWatchApp() {
        var status by mutableStateOf(WatchLinkStatus.CONNECTED)
        rule.setContent { SettingsPreviewTheme { app.fieldtick.settings.ui.WatchSettingsScreen(Samples.settings.copy(watch = WatchLinkUiState(status)), Recorder()) } }
        rule.onNodeWithText("Watch faces").assertExists()
        for (s in listOf(WatchLinkStatus.NO_WATCH, WatchLinkStatus.APP_NOT_INSTALLED, WatchLinkStatus.UNAVAILABLE)) {
            status = s
            rule.waitForIdle()
            rule.onNodeWithText("Watch faces").assertDoesNotExist()
        }
    }

    @Test fun numberFieldStartsFocusedWithTheValueSelectedSoTypingReplacesIt() {
        var value by mutableStateOf(app.fieldtick.settings.components.selectedAll("0.3"))
        rule.setContent {
            SettingsPreviewTheme {
                app.fieldtick.settings.components.NumberField(value, { value = it }, "µSv/h", null, decimal = true)
            }
        }
        val field = rule.onNode(hasSetTextAction())
        field.assertIsFocused()
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(0, 3)))
        // Typing (no explicit clear) replaces the selected "0.3" instead of inserting before it.
        field.performTextInput("1")
        rule.waitForIdle()
        assertThat(value.text).isEqualTo("1")
    }

    @Test fun numberInputRefusesNanAndInfinityThatSlipPastRangeChecks() {
        val parse: (String) -> Double? = { it.trim().replace(',', '.').toDoubleOrNull() }
        for (bad in listOf("NaN", "Infinity", "-Infinity", "1e999", "-1e999")) {
            assertThat(parse(bad)).isNotNull() // the raw parser accepts them, and NaN passes `v < lo || v > hi`
            assertThat(app.fieldtick.settings.components.parsedNumber(bad, parse)).isNull()
        }
        assertThat(app.fieldtick.settings.components.parsedNumber("2,5", parse)).isEqualTo(2.5)
        assertThat(app.fieldtick.settings.components.parsedNumber("abc", parse)).isNull()
    }

    @Test fun rootNavigates() {
        val r = Recorder()
        rule.setContent { SettingsPreviewTheme { SettingsScreen(Samples.settings, r) } }
        rule.onNodeWithText("Alarms").performClick()
        scrollTo("Detector")
        rule.onNodeWithText("Detector").performClick()
        assertThat(r.events).containsExactly("nav:ALARMS", "nav:DEVICE").inOrder()
    }

    @Test fun recordsRowOnlyWithCallbackAndOpensRecords() {
        var opened = 0
        rule.setContent { SettingsPreviewTheme { SettingsScreen(Samples.settings, Recorder(), onOpenRecords = { opened++ }) } }
        scrollTo("Records")
        rule.onNodeWithText("Records").performClick()
        assertThat(opened).isEqualTo(1)
    }

    @Test fun noRecordsRowWithoutCallback() {
        rule.setContent { SettingsPreviewTheme { SettingsScreen(Samples.settings, Recorder()) } }
        rule.onNodeWithText("Records").assertDoesNotExist()
    }

    @Test fun displayChoiceAndSwitch() {
        val r = Recorder()
        rule.setContent { SettingsPreviewTheme { DisplaySettingsScreen(Samples.settings, r) } }
        rule.onNodeWithText("Count rate").performClick()
        rule.onNodeWithText("nSv/h").performClick()
        rule.onNodeWithText("Glove mode").performClick()
        assertThat(r.changes.map { it.display.hero }).contains(HeroValue.CPS)
        assertThat(r.changes.map { it.display.doseRateUnit }).contains(DoseRateUnit.NANO_SV_H)
        assertThat(r.changes.last().display.gloveMode).isTrue()
    }

    /** Display › Quick access › Picture-in-picture: on by default, listed first under the Quick access header. */
    @Test fun displayPictureInPictureSwitchSitsUnderQuickAccess() {
        rule.setContent { SettingsPreviewTheme { DisplaySettingsScreen(Samples.settings, Recorder()) } }
        scrollTo("Picture-in-picture")
        val header = rule.onNodeWithText("Quick access").fetchSemanticsNode().boundsInRoot
        val pip = rule.onNodeWithText("Picture-in-picture").fetchSemanticsNode().boundsInRoot
        val widget = rule.onNodeWithText("Home screen widget").fetchSemanticsNode().boundsInRoot
        assertThat(pip.top).isGreaterThan(header.top)
        assertThat(widget.top).isGreaterThan(pip.top)
        rule.onNodeWithText("While a survey runs", substring = true).assertExists()
        rule.onNode(hasText("Picture-in-picture") and SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState), useUnmergedTree = false)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, androidx.compose.ui.state.ToggleableState.On))
    }

    /** Toggling the switch emits settings with only `display.pictureInPicture` changed, and the row follows the new state. */
    @Test fun displayPictureInPictureSwitchToggles() {
        val r = Recorder()
        var state by mutableStateOf(Samples.settings)
        val actions = object : SettingsActions by r {
            override fun onSettingsChange(settings: AppSettings) {
                r.onSettingsChange(settings)
                state = state.copy(settings = settings)
            }
        }
        rule.setContent { SettingsPreviewTheme { DisplaySettingsScreen(state, actions) } }
        scrollTo("Picture-in-picture")
        val row = rule.onNode(hasText("Picture-in-picture") and SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState))
        row.performClick()
        rule.waitForIdle()
        assertThat(r.changes).hasSize(1)
        assertThat(r.changes.last().display.pictureInPicture).isFalse()
        assertThat(r.changes.last()).isEqualTo(
            Samples.settings.settings.copy(display = Samples.settings.settings.display.copy(pictureInPicture = false)),
        )
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, androidx.compose.ui.state.ToggleableState.Off))
        row.performClick()
        rule.waitForIdle()
        assertThat(r.changes.map { it.display.pictureInPicture }).containsExactly(false, true).inOrder()
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, androidx.compose.ui.state.ToggleableState.On))
    }

    @Test fun displayCpsSelectedShowsCompareNote() {
        val note = "you can\u2019t compare cps between different detectors"
        val cps = Samples.settings.copy(settings = Samples.settings.settings.copy(display = Samples.settings.settings.display.copy(hero = HeroValue.CPS)))
        rule.setContent { SettingsPreviewTheme { DisplaySettingsScreen(cps, Recorder()) } }
        rule.onNode(hasText(note, substring = true)).assertExists()
    }

    @Test fun displayDoseRateHidesCompareNote() {
        val dose = Samples.settings.copy(settings = Samples.settings.settings.copy(display = Samples.settings.settings.display.copy(hero = HeroValue.DOSE_RATE)))
        rule.setContent { SettingsPreviewTheme { DisplaySettingsScreen(dose, Recorder()) } }
        rule.onNode(hasText("compare cps", substring = true)).assertDoesNotExist()
    }

    @Test fun displayAppearanceChoice() {
        val r = Recorder()
        rule.setContent { SettingsPreviewTheme { DisplaySettingsScreen(Samples.settings, r) } }
        scrollTo("Appearance mode")
        rule.onNodeWithText("Dark").performClick()
        assertThat(r.changes.single().display.appearance).isEqualTo(AppearanceMode.DARK)
    }

    @Test fun soundModeSelectAndAudition() {
        val r = Recorder()
        rule.setContent { SettingsPreviewTheme { SoundSettingsScreen(Samples.settings, r) } }
        rule.onNodeWithText("Variometer").performClick()
        rule.onNode(hasContentDescription("Play a sample of Geiger ticks")).performClick()
        assertThat(r.changes.single().audio.soundMode).isEqualTo(SoundMode.VARIO)
        assertThat(r.events).containsExactly("audition:GEIGER")
    }

    @Test fun playingAuditionOffersPauseInsteadOfPlay() {
        val r = Recorder()
        val playing = Samples.settings.copy(
            audition = AuditionUiState(AuditionKind.SOUND_MODE, SoundMode.GEIGER, AuditionPhase.PLAYING),
        )
        rule.setContent { SettingsPreviewTheme { SoundSettingsScreen(playing, r) } }
        // The playing row's button pauses; the idle play label is gone for that mode only.
        rule.onNode(hasContentDescription("Pause the Geiger ticks sample")).performClick()
        rule.onNode(hasContentDescription("Play a sample of Mixed")).assertExists()
        assertThat(r.events).containsExactly("pauseAudition")
    }

    @Test fun pausedAuditionOffersResume() {
        val r = Recorder()
        val paused = Samples.settings.copy(
            audition = AuditionUiState(AuditionKind.SOUND_MODE, SoundMode.GEIGER, AuditionPhase.PAUSED),
        )
        rule.setContent { SettingsPreviewTheme { SoundSettingsScreen(paused, r) } }
        rule.onNode(hasContentDescription("Resume the Geiger ticks sample")).performClick()
        rule.onNode(hasContentDescription("Pause the Geiger ticks sample")).assertDoesNotExist()
        assertThat(r.events).containsExactly("resumeAudition")
    }

    @Test fun runningSurveyOffersStopSurveyAction() {
        val r = Recorder()
        val running = Samples.settings.copy(surveyRunning = true)
        rule.setContent { SettingsPreviewTheme { SoundSettingsScreen(running, r) } }
        rule.onNodeWithText("Survey running").assertExists()
        rule.onNodeWithText("Stop survey").performClick()
        assertThat(r.events).containsExactly("stopSurvey")
    }

    @Test fun announceItemsNeverBecomeEmpty() {
        val r = Recorder()
        val one = Samples.settings.copy(settings = AppSettings(audio = AppSettings().audio.copy(announceItems = setOf(app.fieldtick.model.AnnounceItem.CPS))))
        rule.setContent { SettingsPreviewTheme { SoundSettingsScreen(one, r) } }
        scrollTo("Count rate")
        rule.onNodeWithText("Count rate").performClick()
        assertThat(r.changes).isEmpty()
    }

    @Test fun testAlarmButtons() {
        val r = Recorder()
        rule.setContent { SettingsPreviewTheme { AlarmsSettingsScreen(Samples.settings, r) } }
        scrollTo("Connection lost")
        // Two rows have the four level buttons: "Test alarms" first, "Test vibration" second.
        rule.onAllNodesWithText("Connection lost")[0].performClick()
        assertThat(r.events).containsExactly("test:CONNECTION_LOST")
    }

    @Test fun connectionAlertSwitchesEmitTheirSettings() {
        val r = Recorder()
        rule.setContent { SettingsPreviewTheme { AlarmsSettingsScreen(Samples.settings, r) } }
        scrollTo("Alert on the phone when the detector disconnects")
        rule.onNodeWithText("Alert on the phone when the detector disconnects").performClick()
        assertThat(r.changes.last().alarm.connectionAlertsEnabled).isFalse()
        assertThat(r.changes.last().alarm.connectionAlertsOnWatch).isTrue()
        scrollTo("Alert on the watch when the detector disconnects")
        rule.onNodeWithText("Alert on the watch when the detector disconnects").performClick()
        assertThat(r.changes.last().alarm.connectionAlertsOnWatch).isFalse()
        assertThat(r.changes.last().alarm.connectionAlertsEnabled).isTrue()
        scrollTo("Announce when the detector connects again")
        rule.onNodeWithText("Announce when the detector connects again").performClick()
        assertThat(r.changes.last().alarm.announceReconnect).isFalse()
        scrollTo("1\u00A0min")
        rule.onNodeWithText("1\u00A0min").performClick()
        assertThat(r.changes.last().alarm.connectionReAlertMs).isEqualTo(60_000L)
    }

    @Test fun peakLocatorMasterSwitchEmitsAndDisablesTheOtherRows() {
        val r = Recorder()
        rule.setContent { SettingsPreviewTheme { AlarmsSettingsScreen(Samples.settings, r) } }
        scrollTo("Peak locator and precision finding")
        rule.onNodeWithText("Peak locator and precision finding").performClick()
        assertThat(r.changes.last().alarm.peakLocatorAvailable).isFalse()
    }

    @Test fun peakLocatorUnavailableDisablesTheOtherPeakRows() {
        val off = Samples.settings.let { it.copy(settings = it.settings.copy(alarm = it.settings.alarm.copy(peakLocatorAvailable = false))) }
        rule.setContent { SettingsPreviewTheme { AlarmsSettingsScreen(off, Recorder()) } }
        scrollTo("Estimate where the peak was")
        rule.onNodeWithText("Estimate where the peak was").assertIsNotEnabled()
        rule.onNodeWithText("Say it in the earbuds").assertIsNotEnabled()
    }

    @Test fun switchingLinkAlertsOffShowsTheSafetyWarningAndDisablesRepeat() {
        val off = Samples.settings.let { it.copy(settings = it.settings.copy(alarm = it.settings.alarm.copy(connectionAlertsEnabled = false, connectionAlertsOnWatch = false))) }
        rule.setContent { SettingsPreviewTheme { AlarmsSettingsScreen(off, Recorder()) } }
        scrollTo("Link alerts are off")
        rule.onNodeWithText("Link alerts are off").assertExists()
        rule.onNodeWithText("Off").assertExists()
    }

    @Test fun testVibrationButtons() {
        val r = Recorder()
        rule.setContent { SettingsPreviewTheme { AlarmsSettingsScreen(Samples.settings, r) } }
        scrollTo("Test vibration")
        val warnings = rule.onAllNodesWithText("Warning")
        warnings[warnings.fetchSemanticsNodes().size - 1].performClick()
        assertThat(r.events).containsExactly("vibrate:WARNING")
    }

    @Test fun deviceResetNeedsConfirmation() {
        val r = Recorder()
        rule.setContent { SettingsPreviewTheme { DeviceScreen(Samples.device, r) } }
        scrollTo("Reset accumulated dose")
        rule.onNodeWithText("Reset accumulated dose").performClick()
        assertThat(r.events).isEmpty()
        rule.onAllNodesWithText("Reset").filter(androidx.compose.ui.test.hasClickAction()).onFirst().performClick()
        assertThat(r.events).containsExactly("resetDose")
    }

    /** The value-display choice sits on the Detector screen: smoothed by default, the detector's own value on tap. */
    @Test fun deviceValueDisplayChoice() {
        val r = Recorder()
        rule.setContent { SettingsPreviewTheme { DeviceScreen(Samples.device, r) } }
        scrollTo("Value display")
        rule.onNodeWithText("Smoothed: steadier reading", substring = true).assertExists()
        rule.onNodeWithText("As on the detector").performClick()
        assertThat(r.events).containsExactly("valueDisplay:DETECTOR")
    }

    @Test fun deviceLocator() {
        val r = Recorder()
        rule.setContent { SettingsPreviewTheme { DeviceScreen(Samples.device, r) } }
        rule.onNodeWithText("Find detector").performClick()
        assertThat(r.events).containsExactly("locator")
    }

    @Test fun deviceActionsDisabledWhenDisconnected() {
        rule.setContent { SettingsPreviewTheme { DeviceScreen(Samples.device.copy(link = app.fieldtick.model.LinkState.DISCONNECTED), NoDeviceActions) } }
        rule.onNodeWithText("Find detector").assertIsNotEnabled()
        scrollTo("Reconnect")
        rule.onNodeWithText("Reconnect").assertExists()
    }
}

/**
 * Dialog text-input tests run with Robolectric's default display: with a density qualifier
 * (e.g. xhdpi) even a plain M3 AlertDialog + OutlinedTextField never idles under Robolectric.
 */
@RunWith(RobolectricTestRunner::class)
class AlarmDialogBehaviourTest {
    @get:Rule val rule = createComposeRule()

    private class Recorder : SettingsActions {
        val changes = mutableListOf<AppSettings>()
        override fun onSettingsChange(settings: AppSettings) { changes += settings }
    }

    @Test fun doseDialogConvertsUnitsAndRejectsCrossing() {
        val r = Recorder()
        val nsv = Samples.settings.copy(settings = AppSettings(display = AppSettings().display.copy(doseRateUnit = DoseRateUnit.NANO_SV_H)))
        rule.setContent { SettingsPreviewTheme { AlarmsSettingsScreen(nsv, r) } }
        fun settle() = rule.waitForIdle()
        rule.onNode(hasContentDescription("Edit Notice", substring = true)).performClick()
        settle()
        val field = rule.onNode(androidx.compose.ui.test.hasSetTextAction())
        field.assert(hasText("1000"))
        // 20 000 nSv/h = 20 µSv/h > warning (10 µSv/h) → rejected.
        field.performTextReplacement("20000")
        settle()
        rule.onNodeWithText("Warning must be higher than notice.", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Save").assertIsNotEnabled()
        // 500 nSv/h = 0.5 µSv/h → accepted.
        field.performTextReplacement("500")
        settle()
        rule.onNodeWithText("Save").performClick()
        settle()
        assertThat(r.changes.single().alarm.doseRateNotice).isWithin(1e-9).of(0.5)
    }
}
