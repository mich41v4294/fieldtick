package app.fieldtick.ui.live

import app.fieldtick.alarms.AlarmKind
import app.fieldtick.engine.AlarmInfo
import app.fieldtick.engine.AlarmItem
import app.fieldtick.engine.BackgroundInfo
import app.fieldtick.engine.RockInfo
import app.fieldtick.engine.SurveyPhase
import app.fieldtick.engine.SurveyState
import app.fieldtick.live.BackgroundPhase
import app.fieldtick.live.ChartRange
import app.fieldtick.live.LiveUiState
import app.fieldtick.live.LiveVisuals
import app.fieldtick.live.LiveVisuals.HeroMode
import app.fieldtick.live.RockPhase
import app.fieldtick.live.WatchLinkUi
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AppSettings
import app.fieldtick.model.HeroValue
import app.fieldtick.model.LinkState
import app.fieldtick.model.TransportKind
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.signal.BackgroundSource
import app.fieldtick.signal.RockPhase as SignalRockPhase
import app.fieldtick.signal.RockResult
import app.fieldtick.ui.live.LiveFixtures.NOW
import app.fieldtick.ui.live.LiveFixtures.NOW_ELAPSED
import app.fieldtick.ui.shell.FakeCommands
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val survey = MutableStateFlow(LiveFixtures.simulatorSurvey())
    private val settings = MutableStateFlow(AppSettings())
    private val prefs = MutableStateFlow(UiPrefs(onboardingDone = true))
    private val ticks = MutableStateFlow(NOW)
    private var elapsed = NOW_ELAPSED
    private val commands = FakeCommands()
    private val discarded = mutableListOf<Long?>()
    private val discardedFinds = mutableListOf<Long?>()
    private var notificationsBlocked = false

    /** Finds stored per session (the database), as the Live recording counter must show them. */
    private val storedFinds = MutableStateFlow(1)

    private val records = object : LiveRecords {
        override fun observeSessionFindCount(sessionId: Long) = if (sessionId == 7L) storedFinds else null
        override suspend fun rockRank(rockId: Long) = 2 to 14
        override suspend fun discardRock(rockId: Long?, findId: Long?, spectrumId: Long?, startedAtWallMs: Long) {
            discarded += rockId
            discardedFinds += findId
        }
        override fun onRecordingStopped() = Unit
    }

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun vm() = LiveViewModel(
        survey = survey,
        commands = commands,
        settings = settings,
        updateSettings = { t -> settings.update(t) },
        prefs = prefs,
        updatePrefs = { t -> prefs.update(t) },
        records = records,
        strings = LiveFixtures.Strings,
        ticks = ticks,
        elapsedNow = { elapsed },
        alarmNotificationsBlocked = { notificationsBlocked },
    )

    /** Collects the state for the duration of [block] (stateIn is WhileSubscribed). */
    private fun TestScope.observe(vm: LiveViewModel, block: () -> Unit) {
        val job = launch { vm.state.collect {} }
        advanceUntilIdle()
        block()
        job.cancel()
    }

    private fun TestScope.current(vm: LiveViewModel): LiveUiState {
        advanceUntilIdle()
        return vm.state.value
    }

    @Test
    fun `a frozen reading is shown as NO DATA after 5 s even if the engine stops emitting`() = runTest(dispatcher) {
        val vm = vm()
        observe(vm) {
            elapsed = NOW_ELAPSED + 1_000
            ticks.value = NOW + 1_000
            val fresh = current(vm)
            assertThat(fresh.link.state).isEqualTo(LinkState.CONNECTED)
            assertThat(LiveVisuals.heroMode(fresh)).isEqualTo(HeroMode.VALUE)

            // The engine is frozen: SurveyState never changes again, only the clock ticks.
            elapsed = NOW_ELAPSED + 6_000
            ticks.value = NOW + 6_000
            val frozen = current(vm)
            assertThat(frozen.link.state).isEqualTo(LinkState.CONNECTED)
            assertThat(frozen.nowWallMs - frozen.reading!!.wallMs).isGreaterThan(5_000)
            assertThat(LiveVisuals.heroMode(frozen)).isEqualTo(HeroMode.NO_DATA)
            // …and the find-my-detector card appears (data flowed before, now it stopped).
            assertThat(frozen.findDetector).isNotNull()
            assertThat(frozen.findDetector!!.lastLat).isEqualTo(LiveFixtures.fix.lat)
        }
    }

    @Test
    fun `a wall-clock jump backwards does not make a frozen reading fresh`() = runTest(dispatcher) {
        val vm = vm()
        observe(vm) {
            // 6 s pass on the monotonic clock while the wall clock is set back by a minute.
            elapsed = NOW_ELAPSED + 6_000
            ticks.value = NOW - 54_000
            assertThat(LiveVisuals.heroMode(current(vm))).isEqualTo(HeroMode.NO_DATA)
        }
    }

    @Test
    fun `stale limit never exceeds 5 s even with a longer no-data warning`() = runTest(dispatcher) {
        settings.value = AppSettings().let { it.copy(alarm = it.alarm.copy(noDataWarnMs = 12_000)) }
        val vm = vm()
        observe(vm) {
            elapsed = NOW_ELAPSED + 5_600
            ticks.value = NOW + 5_600
            assertThat(current(vm).staleAfterMs).isEqualTo(5_000)
            assertThat(LiveVisuals.heroMode(current(vm))).isEqualTo(HeroMode.NO_DATA)
        }
    }

    @Test
    fun `the find counter follows the stored finds and survives a restarted engine`() = runTest(dispatcher) {
        val vm = vm()
        observe(vm) {
            storedFinds.value = 4
            assertThat(current(vm).recording.findsCount).isEqualTo(4)
            // The process was killed: the engine restarted with a zero counter, the database still holds the finds.
            survey.update { it.copy(finds = app.fieldtick.engine.FindsInfo(count = 0)) }
            assertThat(current(vm).recording.findsCount).isEqualTo(4)
            // A find undone elsewhere (Records) is reflected too.
            storedFinds.value = 3
            assertThat(current(vm).recording.findsCount).isEqualTo(3)
        }
    }

    @Test
    fun `maps a running simulator survey`() = runTest(dispatcher) {
        val vm = vm()
        observe(vm) {
            val s = current(vm)
            assertThat(s.link.simulator).isTrue()
            assertThat(s.link.deviceName).isEqualTo("RC-110-000042")
            assertThat(s.reading!!.cps).isWithin(1e-9).of(62.0)
            assertThat(s.reading!!.ratio).isWithin(1e-6).of(62.0 / 18.0)
            assertThat(s.level).isEqualTo(AlarmLevel.NOTICE)
            assertThat(s.alarms.active.single().id).isEqualTo(AlarmKind.RELATIVE.name)
            assertThat(s.alarms.active.single().sinceWallMs).isEqualTo(NOW - 12_000)
            assertThat(s.background.phase).isEqualTo(BackgroundPhase.SET)
            assertThat(s.recording.active).isTrue()
            assertThat(s.recording.durationMs).isEqualTo(47 * 60_000L)
            // The recording's counter comes from the stored finds, not from the engine's in-memory count (3).
            assertThat(s.recording.findsCount).isEqualTo(1)
            assertThat(s.watch).isEqualTo(WatchLinkUi.CONNECTED)
            assertThat(s.chart.history).hasSize(600)
            assertThat(s.chart.doseRateThresholds.map { it.value }).containsExactly(1.0, 10.0, 100.0).inOrder()
            assertThat(s.chart.ratioThresholds.map { it.value }).containsExactly(3.0, 10.0).inOrder()
            assertThat(s.findDetector).isNull()
            assertThat(s.detector.batteryPct).isEqualTo(82)
        }
    }

    @Test
    fun `disconnecting the simulator survey falls back to the standard disconnected look`() = runTest(dispatcher) {
        // A simulator survey the engine just stopped keeps its target, device and chart history in
        // SurveyState (the Detector and Settings screens still read them to offer the released
        // detector); only the phase and the link change. The Live screen must not leak any of it.
        val vm = vm()
        observe(vm) {
            val running = current(vm)
            assertThat(running.link.simulator).isTrue()
            assertThat(running.chart.history).isNotEmpty()

            // Disconnect: the survey ends (stop from Live, the notification or the simulator switch).
            survey.update {
                it.copy(
                    phase = SurveyPhase.IDLE,
                    link = it.link.copy(state = LinkState.DISCONNECTED, dataAgeMs = null, readingStale = false),
                )
            }
            val stopped = current(vm)
            assertThat(stopped.surveying).isFalse()
            assertThat(LiveVisuals.heroMode(stopped)).isEqualTo(HeroMode.DISCONNECTED)
            assertThat(stopped.link.simulator).isFalse()
            assertThat(stopped.link.deviceName).isNull()
            assertThat(stopped.link.deviceShortName).isNull()
            assertThat(stopped.link.transport).isNull()
            assertThat(stopped.reading).isNull()
            assertThat(stopped.chart.history).isEmpty()
            assertThat(stopped.background.phase).isEqualTo(BackgroundPhase.NOT_SET)

            // Reconnect: the survey runs again and the simulator UI comes back; stopping again cleans up again.
            repeat(2) {
                survey.update {
                    it.copy(phase = SurveyPhase.RUNNING, link = it.link.copy(state = LinkState.CONNECTED, dataAgeMs = 400, transport = TransportKind.SIMULATOR))
                }
                val again = current(vm)
                assertThat(again.link.simulator).isTrue()
                assertThat(again.link.transport).isEqualTo(TransportKind.SIMULATOR)
                assertThat(again.chart.history).isNotEmpty()
                survey.update { it.copy(phase = SurveyPhase.IDLE, link = it.link.copy(state = LinkState.DISCONNECTED, dataAgeMs = null)) }
                val reStopped = current(vm)
                assertThat(reStopped.link.simulator).isFalse()
                assertThat(reStopped.link.transport).isNull()
                assertThat(reStopped.chart.history).isEmpty()
            }
        }
    }

    @Test
    fun `alarm ids stay stable when the level escalates`() = runTest(dispatcher) {
        val vm = vm()
        observe(vm) {
            val first = current(vm).alarms.active.single().id
            survey.update {
                it.copy(alarms = AlarmInfo(AlarmLevel.WARNING, listOf(AlarmItem(AlarmKind.RELATIVE, AlarmLevel.WARNING, "x", true, NOW_ELAPSED))))
            }
            val second = current(vm).alarms
            assertThat(second.active.single().id).isEqualTo(first)
            assertThat(second.acknowledged).isTrue()
        }
    }

    @Test
    fun `idle survey is disconnected with no reading or alarms`() = runTest(dispatcher) {
        survey.value = SurveyState()
        val vm = vm()
        observe(vm) {
            val s = current(vm)
            assertThat(s.link.state).isEqualTo(LinkState.DISCONNECTED)
            assertThat(s.reading).isNull()
            assertThat(s.alarms.active).isEmpty()
            assertThat(LiveVisuals.heroMode(s)).isEqualTo(HeroMode.DISCONNECTED)
        }
    }

    @Test
    fun `background capture shows progress`() = runTest(dispatcher) {
        survey.update { it.copy(background = BackgroundInfo(captureProgress = 0.4f, captureMeanCps = 19.0)) }
        val vm = vm()
        observe(vm) {
            val b = current(vm).background
            assertThat(b.phase).isEqualTo(BackgroundPhase.CAPTURING)
            assertThat(b.progress).isWithin(1e-6f).of(0.4f)
            assertThat(b.cps).isEqualTo(19.0)
        }
    }

    @Test
    fun `no paired watch is neutral, a paired unreachable one is a problem`() = runTest(dispatcher) {
        val vm = vm()
        observe(vm) {
            survey.update { it.copy(watch = app.fieldtick.engine.WatchInfo(nodes = emptyList(), reachable = false, lastError = "no nodes")) }
            assertThat(current(vm).watch).isEqualTo(WatchLinkUi.NONE)
            survey.update { it.copy(watch = app.fieldtick.engine.WatchInfo(nodes = listOf("watch"), reachable = false)) }
            assertThat(current(vm).watch).isEqualTo(WatchLinkUi.PROBLEM)
            // An expected watch lost mid-survey (gone from the node list) must stay red, never "No watch".
            survey.update {
                it.copy(
                    watch = app.fieldtick.engine.WatchInfo(nodes = emptyList(), reachable = false),
                    health = app.fieldtick.engine.HealthInfo(watch = app.fieldtick.engine.WatchProblem.NOT_CONNECTED),
                )
            }
            assertThat(current(vm).watch).isEqualTo(WatchLinkUi.PROBLEM)
        }
    }

    @Test
    fun `unsteady background offers a recapture until kept`() = runTest(dispatcher) {
        val bg = BackgroundInfo(source = BackgroundSource.CAPTURED, cps = 20.0, doseRateMicroSvH = 0.26, capturedAtWallMs = NOW - 5_000, unsteady = true)
        survey.update { it.copy(background = bg) }
        val vm = vm()
        observe(vm) {
            assertThat(current(vm).background.phase).isEqualTo(BackgroundPhase.SET)
            assertThat(current(vm).background.unsteady).isTrue()
            vm.actions({}, {}, {}).onDismissBackgroundWarning()
            assertThat(current(vm).background.unsteady).isFalse()
            // A new (again unsteady) capture asks again.
            survey.update { it.copy(background = bg.copy(capturedAtWallMs = NOW)) }
            assertThat(current(vm).background.unsteady).isTrue()
        }
    }

    @Test
    fun `stop survey ends the survey through the engine`() = runTest(dispatcher) {
        val vm = vm()
        val a = vm.actions({}, {}, {})
        a.onStopSurvey()
        advanceUntilIdle()
        assertThat(commands.calls).contains("stop")
    }

    @Test
    fun `actions reach the engine and settings`() = runTest(dispatcher) {
        val vm = vm()
        val a = vm.actions(onConnect = { commands.calls += "connect" }, onOpenDevice = {}, onNavigateToDetector = {})
        a.onToggleMute(); a.onAnnounce(); a.onSetBackground(); a.onAcknowledgeAlarms(); a.onStartRecording(); a.onLocatorBeep(); a.onConnect()
        a.onMarkFind()
        a.onToggleHero()
        a.onChartRangeChange(ChartRange.MIN_30)
        a.onChartLogScaleChange(true)
        advanceUntilIdle()
        assertThat(commands.calls).containsAtLeast("toggleMute", "announce", "captureBackground", "ack", "startRecording", "locator", "connect", "markFind")
        assertThat(settings.value.display.hero).isEqualTo(HeroValue.CPS)
        assertThat(prefs.value.chartRange).isEqualTo("MIN_30")
        assertThat(prefs.value.chartLog).isTrue()
        observe(vm) {
            assertThat(current(vm).chart.range).isEqualTo(ChartRange.MIN_30)
            assertThat(current(vm).chart.logScale).isTrue()
        }
    }

    @Test
    fun `sound profile picker lists the visible profiles and picking one is saved in the settings`() = runTest(dispatcher) {
        val vm = vm()
        val a = vm.actions({}, {}, {})
        observe(vm) {
            assertThat(current(vm).audio.profileId).isEqualTo(app.fieldtick.model.SoundProfileIds.TICKS_VOICE)
            assertThat(current(vm).audio.profiles.map { it.id }).containsExactlyElementsIn(app.fieldtick.model.SoundProfileIds.builtIn).inOrder()
        }
        a.onSelectSoundProfile(app.fieldtick.model.SoundProfileIds.SILENT)
        advanceUntilIdle()
        assertThat(settings.value.audio.soundProfile).isEqualTo(app.fieldtick.model.SoundProfileIds.SILENT)
        // The sound settings themselves are untouched: a profile is an overlay.
        assertThat(settings.value.audio.soundMode).isEqualTo(app.fieldtick.model.AudioConfig().soundMode)
        observe(vm) { assertThat(current(vm).audio.profileId).isEqualTo(app.fieldtick.model.SoundProfileIds.SILENT) }
    }

    @Test
    fun `rock result sheet shows rank, then closes on save and deletes on discard`() = runTest(dispatcher) {
        val result = rockResult()
        survey.update { it.copy(rock = RockInfo(running = false, phase = SignalRockPhase.SETTLED, progress = 1f, result = result, savedRockId = 5, savedFindId = 9)) }
        val vm = vm()
        val a = vm.actions({}, {}, {})
        observe(vm) {
            val rock = current(vm).rock!!
            assertThat(rock.phase).isEqualTo(RockPhase.RESULT)
            assertThat(rock.rankText).isEqualTo("#2 of 14")
            a.onSaveRockAsFind()
            assertThat(current(vm).rock).isNull()
            // A new measurement shows the sheet again.
            a.onStartRockMeasurement()
            survey.update { it.copy(rock = RockInfo(running = true, progress = 0.3f)) }
            assertThat(current(vm).rock!!.phase).isEqualTo(RockPhase.MEASURING)
            survey.update { it.copy(rock = RockInfo(running = false, phase = SignalRockPhase.SETTLED, result = result.copy(startedAtWallMs = NOW), savedRockId = 6)) }
            assertThat(current(vm).rock!!.phase).isEqualTo(RockPhase.RESULT)
            a.onDiscardRockResult()
            advanceUntilIdle()
            assertThat(current(vm).rock).isNull()
            assertThat(discarded).containsExactly(6L)
            // The find (9) belonged to an earlier measurement / was not created for this one: never passed on.
            assertThat(discardedFinds).containsExactly(null)
        }
    }

    @Test
    fun `discarding passes the find only when the engine created it for the measurement`() = runTest(dispatcher) {
        val result = rockResult()
        survey.update {
            it.copy(rock = RockInfo(phase = SignalRockPhase.SETTLED, progress = 1f, result = result, savedRockId = 7, savedFindId = 11, savedFindCreated = true))
        }
        val vm = vm()
        val a = vm.actions({}, {}, {})
        observe(vm) {
            a.onDiscardRockResult()
            advanceUntilIdle()
            assertThat(discarded).containsExactly(7L)
            assertThat(discardedFinds).containsExactly(11L)
        }
    }

    @Test
    fun `blocked alarm notifications show a warning that clears on resume`() = runTest(dispatcher) {
        notificationsBlocked = true
        var fixes = 0
        val vm = vm()
        val a = vm.actions({}, {}, {}, onFixAlarmNotifications = { fixes++ })
        observe(vm) {
            assertThat(current(vm).alarmNotificationsBlocked).isTrue()
            a.onFixAlarmNotifications()
            assertThat(fixes).isEqualTo(1)
            notificationsBlocked = false // fixed in the system settings
            vm.refreshSystemState()
            advanceUntilIdle()
            assertThat(current(vm).alarmNotificationsBlocked).isFalse()
        }
    }

    @Test
    fun `simulator label comes from the strings`() = runTest(dispatcher) {
        survey.update { it.copy(device = null, target = app.fieldtick.session.Target.Simulator) }
        val vm = LiveViewModel(
            survey, commands, settings, { t -> settings.update(t) }, prefs, { t -> prefs.update(t) }, records,
            object : LiveStrings by LiveFixtures.Strings {
                override fun simulatorName() = "RC-110 (simulátor)"
            },
            ticks, { elapsed },
        )
        observe(vm) { assertThat(current(vm).link.deviceName).isEqualTo("RC-110 (simulátor)") }
    }

    private fun rockResult() = RockResult(
        detectorModel = "RC-110", detectorSerial = "RC-110-000042", cpsPerMicroSvH = 77.0, startedAtWallMs = NOW - 90_000,
        durationMs = 90_000, accumulatedMs = 80_000, samples = 160, grossCps = 420.0, grossCpsSigma = 3.0,
        backgroundKnown = true, backgroundCps = 18.0, backgroundCpsSigma = 0.5, netCps = 402.0, netCpsSigma = 3.1,
        ratio = 23.3, ratioSigma = 0.8, grossMicroSvH = 2.8, netMicroSvH = 2.68, netMicroSvHSigma = 0.05,
        peakCps = 450.0, peakMicroSvH = 3.0, settled = true, significant = true,
    )
}
