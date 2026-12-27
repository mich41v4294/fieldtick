package app.fieldtick.ui.onboarding

import app.fieldtick.R
import app.fieldtick.audio.TtsInventory
import app.fieldtick.audio.speech.EngineVoices
import app.fieldtick.audio.speech.KnownEngine
import app.fieldtick.audio.speech.SpeechLanguage
import app.fieldtick.audio.speech.StoreAvailability
import app.fieldtick.audio.speech.VoiceSupport
import app.fieldtick.engine.SurveyState
import app.fieldtick.engine.WatchInfo
import app.fieldtick.model.AppSettings
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.settings.SetupItem
import app.fieldtick.settings.SetupStatus
import app.fieldtick.settings.TtsEngineOption
import app.fieldtick.settings.TtsGuidanceUi
import app.fieldtick.settings.TtsInstallOptionUi
import app.fieldtick.settings.TtsStore
import app.fieldtick.settings.TtsVoiceLanguage
import app.fieldtick.ui.device.FakeSurveyCommands
import app.fieldtick.ui.device.FakeText
import app.fieldtick.ui.device.fakeText
import app.fieldtick.ui.diagnostics.UiPrefsAccess
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

class SetupChecksTest {
    private val allGood = SetupSnapshot(
        sdkInt = 37, bluetoothGranted = true, bluetoothOn = true, notificationPermission = true, notificationsEnabled = true,
        alarmChannelEnabled = true, fineLocation = true, coarseLocation = true, locationEnabled = true,
        ignoringBatteryOptimisations = true, canPostPromoted = true, watchNodes = 1, watchReachable = true,
        ttsGuidance = TtsGuidanceUi.Ready(TtsVoiceLanguage.CS, "RHVoice"),
    )

    private fun check(s: SetupSnapshot, item: SetupItem) = SetupChecks.compute(s).single { it.item == item }

    @Test fun `one row per item in declaration order`() {
        assertThat(SetupChecks.compute(allGood).map { it.item }).containsExactlyElementsIn(SetupItem.entries).inOrder()
    }

    @Test fun `everything granted is OK except the uncheckable watch full-screen setting`() {
        val rows = SetupChecks.compute(allGood)
        assertThat(rows.filter { it.status != SetupStatus.OK }.map { it.item }).containsExactly(SetupItem.WATCH_FULL_SCREEN_ALARMS)
        assertThat(check(allGood, SetupItem.WATCH_FULL_SCREEN_ALARMS).status).isEqualTo(SetupStatus.UNKNOWN)
        assertThat(SetupChecks.toUiState(rows, FakeText).pending).isEqualTo(0)
    }

    @Test fun bluetooth() {
        assertThat(check(allGood.copy(bluetoothGranted = false), SetupItem.BLUETOOTH))
            .isEqualTo(SetupCheck(SetupItem.BLUETOOTH, SetupStatus.NEEDS_ACTION, R.string.ft_setup_detail_bt_missing))
        assertThat(check(allGood.copy(bluetoothOn = false), SetupItem.BLUETOOTH).detail).isEqualTo(R.string.ft_setup_detail_bt_off)
        assertThat(check(allGood.copy(bluetoothOn = false), SetupItem.BLUETOOTH).status).isEqualTo(SetupStatus.NEEDS_ACTION)
    }

    @Test fun notifications() {
        assertThat(check(allGood.copy(notificationPermission = false), SetupItem.NOTIFICATIONS).status).isEqualTo(SetupStatus.NEEDS_ACTION)
        assertThat(check(allGood.copy(notificationsEnabled = false), SetupItem.NOTIFICATIONS).detail).isEqualTo(R.string.ft_setup_detail_notif_disabled)
        assertThat(check(allGood.copy(alarmChannelEnabled = false), SetupItem.NOTIFICATIONS).detail).isEqualTo(R.string.ft_setup_detail_notif_alarm_channel)
    }

    @Test fun `location is only recommended`() {
        val none = check(allGood.copy(fineLocation = false, coarseLocation = false), SetupItem.LOCATION)
        assertThat(none.status).isEqualTo(SetupStatus.RECOMMENDED)
        assertThat(none.detail).isEqualTo(R.string.ft_setup_detail_loc_missing)
        assertThat(check(allGood.copy(fineLocation = false), SetupItem.LOCATION).detail).isEqualTo(R.string.ft_setup_detail_loc_coarse)
        assertThat(check(allGood.copy(locationEnabled = false), SetupItem.LOCATION).detail).isEqualTo(R.string.ft_setup_detail_loc_off)
    }

    @Test fun battery() {
        assertThat(check(allGood.copy(ignoringBatteryOptimisations = false), SetupItem.BATTERY_OPTIMISATION).status).isEqualTo(SetupStatus.RECOMMENDED)
    }

    @Test fun `live updates need API 36`() {
        val old = check(allGood.copy(sdkInt = 35, canPostPromoted = null), SetupItem.LIVE_UPDATES)
        assertThat(old.status).isEqualTo(SetupStatus.UNKNOWN)
        assertThat(old.detail).isEqualTo(R.string.ft_setup_detail_live_unsupported)
        assertThat(check(allGood.copy(canPostPromoted = false), SetupItem.LIVE_UPDATES).status).isEqualTo(SetupStatus.RECOMMENDED)
        assertThat(check(allGood.copy(notificationsEnabled = false), SetupItem.LIVE_UPDATES).status).isEqualTo(SetupStatus.RECOMMENDED)
    }

    @Test fun watch() {
        assertThat(check(allGood.copy(watchReachable = false, watchNodes = 0), SetupItem.WATCH_APP).detail).isEqualTo(R.string.ft_setup_detail_watch_none)
        assertThat(check(allGood.copy(watchReachable = false), SetupItem.WATCH_APP).detail).isEqualTo(R.string.ft_setup_detail_watch_unreachable)
        assertThat(check(allGood.copy(watchReachable = false, watchPingAnswered = true), SetupItem.WATCH_APP).status).isEqualTo(SetupStatus.OK)
    }

    @Test fun tts() {
        val download = TtsGuidanceUi.Download(TtsVoiceLanguage.CS, "Speech Services by Google", KnownEngine.GOOGLE.packageName)
        val switch = TtsGuidanceUi.SwitchEngine(
            TtsVoiceLanguage.CS, TtsEngineOption(KnownEngine.RHVOICE.packageName, "RHVoice"),
            candidateReady = true, currentLabel = "GrapheneOS Speech Services", currentCanDownload = false,
        )
        val install = TtsGuidanceUi.InstallEngine(
            TtsVoiceLanguage.SK, listOf("GrapheneOS Speech Services"),
            listOf(TtsInstallOptionUi(KnownEngine.GOOGLE.packageName, "Speech Services by Google", TtsStore.PLAY)),
        )
        assertThat(check(allGood.copy(ttsGuidance = download), SetupItem.TTS_LANGUAGE).status).isEqualTo(SetupStatus.RECOMMENDED)
        assertThat(check(allGood.copy(ttsGuidance = switch), SetupItem.TTS_LANGUAGE).status).isEqualTo(SetupStatus.RECOMMENDED)
        assertThat(check(allGood.copy(ttsGuidance = install), SetupItem.TTS_LANGUAGE).status).isEqualTo(SetupStatus.RECOMMENDED)
        assertThat(check(allGood.copy(ttsGuidance = TtsGuidanceUi.Unknown(TtsVoiceLanguage.CS)), SetupItem.TTS_LANGUAGE).status).isEqualTo(SetupStatus.UNKNOWN)
        assertThat(check(allGood.copy(ttsGuidance = TtsGuidanceUi.Checking), SetupItem.TTS_LANGUAGE).status).isEqualTo(SetupStatus.UNKNOWN)
        assertThat(check(allGood.copy(ttsGuidance = download), SetupItem.TTS_LANGUAGE).tts).isEqualTo(download)
    }

    @Test fun `ui state carries localised details, tts guidance and the pending count`() {
        val download = TtsGuidanceUi.Download(TtsVoiceLanguage.CS, "Speech Services by Google", KnownEngine.GOOGLE.packageName)
        val ui = SetupChecks.toUiState(
            SetupChecks.compute(allGood.copy(bluetoothGranted = false, ignoringBatteryOptimisations = false, ttsGuidance = download)),
            FakeText,
        )
        // Only the missing Bluetooth permission needs action; battery optimisation is a recommendation now (the app no longer
        // asks for the exemption permission) and so is the TTS voice.
        assertThat(ui.pending).isEqualTo(1)
        assertThat(ui.items.first { it.item == SetupItem.BLUETOOTH }.detail).isEqualTo(fakeText(R.string.ft_setup_detail_bt_missing))
        assertThat(ui.items.first { it.item == SetupItem.TTS_LANGUAGE }.tts).isEqualTo(download)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class PermissionsViewModelTest {
    private val main = UnconfinedTestDispatcher()
    @Before fun setUp() = Dispatchers.setMain(main)
    @After fun tearDown() = Dispatchers.resetMain()

    private val googleReady = EngineVoices(
        KnownEngine.GOOGLE.packageName, "Speech Services by Google",
        mapOf(SpeechLanguage.EN to VoiceSupport.READY, SpeechLanguage.CS to VoiceSupport.READY, SpeechLanguage.SK to VoiceSupport.READY),
    )

    private class FakeProbe(
        var snap: SetupSnapshot,
        var ttsResult: TtsInventory? = TtsInventory(
            listOf(EngineVoices(KnownEngine.GOOGLE.packageName, "Speech Services by Google", mapOf(SpeechLanguage.EN to VoiceSupport.READY, SpeechLanguage.CS to VoiceSupport.READY, SpeechLanguage.SK to VoiceSupport.READY))),
            KnownEngine.GOOGLE.packageName,
        ),
        var storeAvailability: StoreAvailability = StoreAvailability(play = true, fdroid = true),
    ) : SetupProbe {
        var probes = 0
        var ttsProbes = 0
        var lastExpectedEngine: String? = null
        override suspend fun snapshot(): SetupSnapshot { probes++; return snap }
        override suspend fun tts(expectedEngine: String?): TtsInventory? {
            ttsProbes++
            lastExpectedEngine = expectedEngine
            return ttsResult
        }
        override fun stores(): StoreAvailability = storeAvailability
    }

    private class FakePrefs : UiPrefsAccess {
        val flow = MutableStateFlow(UiPrefs())
        override val prefs: Flow<UiPrefs> get() = flow
        override suspend fun update(transform: (UiPrefs) -> UiPrefs) = flow.update(transform)
    }

    @Test fun `refresh re-reads the system and the watch row follows the survey state`() = runTest(main) {
        val survey = MutableStateFlow(SurveyState())
        val probe = FakeProbe(SetupSnapshot(sdkInt = 37, bluetoothGranted = false))
        val commands = FakeSurveyCommands()
        val prefs = FakePrefs()
        val vm = PermissionsViewModel(survey, commands, probe, prefs, FakeText, io = main)
        backgroundScope.launch { vm.state.collect { } }
        vm.refresh()
        advanceUntilIdle()
        fun status(item: SetupItem) = vm.state.value.items.first { it.item == item }.status
        assertThat(status(SetupItem.BLUETOOTH)).isEqualTo(SetupStatus.NEEDS_ACTION)
        assertThat(status(SetupItem.TTS_LANGUAGE)).isEqualTo(SetupStatus.OK)
        assertThat(status(SetupItem.WATCH_APP)).isEqualTo(SetupStatus.RECOMMENDED)

        probe.snap = probe.snap.copy(bluetoothGranted = true, bluetoothOn = true)
        vm.refresh()
        advanceUntilIdle()
        assertThat(status(SetupItem.BLUETOOTH)).isEqualTo(SetupStatus.OK)

        survey.value = SurveyState(watch = WatchInfo(nodes = listOf("watch"), reachable = true))
        assertThat(status(SetupItem.WATCH_APP)).isEqualTo(SetupStatus.OK)
    }

    @Test fun `ping fix marks the watch answered and safety acceptance persists`() = runTest(main) {
        val prefs = FakePrefs()
        val vm = PermissionsViewModel(MutableStateFlow(SurveyState(watch = WatchInfo(nodes = listOf("w")))), FakeSurveyCommands(), FakeProbe(SetupSnapshot(sdkInt = 37)), prefs, FakeText, io = main)
        backgroundScope.launch { vm.state.collect { } }
        vm.refresh()
        vm.pingWatch()
        advanceUntilIdle()
        assertThat(vm.state.value.items.first { it.item == SetupItem.WATCH_APP }.status).isEqualTo(SetupStatus.OK)
        assertThat(vm.safetyAccepted.value).isFalse()
        vm.acceptSafety()
        advanceUntilIdle()
        assertThat(prefs.flow.value.safetyAccepted).isTrue()
        assertThat(vm.safetyAccepted.value).isTrue()
    }

    @Test fun `tts guidance matches Settings Sound and updates on resume and engine switch`() = runTest(main) {
        val graphene = EngineVoices(
            "app.grapheneos.speechservices", "GrapheneOS Speech Services",
            mapOf(SpeechLanguage.EN to VoiceSupport.READY, SpeechLanguage.CS to VoiceSupport.NOT_SUPPORTED, SpeechLanguage.SK to VoiceSupport.NOT_SUPPORTED),
        )
        val settingsFlow = MutableStateFlow(AppSettings(audio = AppSettings().audio.copy(ttsLanguageTag = "cs-CZ")))
        val probe = FakeProbe(
            SetupSnapshot(sdkInt = 37),
            ttsResult = TtsInventory(listOf(graphene), graphene.packageName),
            storeAvailability = StoreAvailability(play = false, fdroid = true),
        )
        val prefs = FakePrefs()
        val vm = PermissionsViewModel(MutableStateFlow(SurveyState()), FakeSurveyCommands(), probe, prefs, FakeText, settingsFlow, io = main)
        backgroundScope.launch { vm.state.collect { } }
        vm.refresh()
        advanceUntilIdle()
        val ttsItem = vm.state.value.items.first { it.item == SetupItem.TTS_LANGUAGE }
        assertThat(ttsItem.status).isEqualTo(SetupStatus.RECOMMENDED)
        assertThat(ttsItem.tts).isEqualTo(
            TtsGuidanceUi.InstallEngine(
                TtsVoiceLanguage.CS,
                listOf("GrapheneOS Speech Services"),
                listOf(
                    TtsInstallOptionUi(KnownEngine.RHVOICE.packageName, "RHVoice", TtsStore.F_DROID),
                    TtsInstallOptionUi(KnownEngine.ESPEAK_NG.packageName, "eSpeak NG", TtsStore.F_DROID),
                ),
            ),
        )

        // User installs Google TTS (with Czech voice) and resumes: checklist offers one-tap switch.
        probe.ttsResult = TtsInventory(listOf(graphene, googleReady), graphene.packageName)
        vm.refresh()
        advanceUntilIdle()
        val switchGuidance = vm.state.value.items.first { it.item == SetupItem.TTS_LANGUAGE }.tts as TtsGuidanceUi.SwitchEngine
        assertThat(switchGuidance.candidate.packageName).isEqualTo(KnownEngine.GOOGLE.packageName)

        // User taps "Use Speech Services by Google": persisted to UiPrefs and re-probed with expectedEngine.
        probe.ttsResult = TtsInventory(listOf(graphene, googleReady), KnownEngine.GOOGLE.packageName)
        vm.selectTtsEngine(KnownEngine.GOOGLE.packageName)
        advanceUntilIdle()
        assertThat(prefs.flow.value.ttsEngine).isEqualTo(KnownEngine.GOOGLE.packageName)
        assertThat(probe.lastExpectedEngine).isEqualTo(KnownEngine.GOOGLE.packageName)
        assertThat(vm.state.value.items.first { it.item == SetupItem.TTS_LANGUAGE }.status).isEqualTo(SetupStatus.OK)
        assertThat(vm.state.value.items.first { it.item == SetupItem.TTS_LANGUAGE }.tts)
            .isEqualTo(TtsGuidanceUi.Ready(TtsVoiceLanguage.CS, "Speech Services by Google"))
    }
}
