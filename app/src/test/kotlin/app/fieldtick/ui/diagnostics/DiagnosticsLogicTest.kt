package app.fieldtick.ui.diagnostics

import android.net.Uri
import app.fieldtick.R
import app.fieldtick.engine.DeviceInfo
import app.fieldtick.engine.SurveyPhase
import app.fieldtick.engine.SurveyState
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.session.Target
import app.fieldtick.settings.CaptureFile
import app.fieldtick.settings.LogLevel
import app.fieldtick.ui.device.FakeMemory
import app.fieldtick.ui.device.FakeSurveyCommands
import app.fieldtick.ui.device.FakeText
import app.fieldtick.ui.device.fakeText
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class DiagnosticsLogicTest {
    private val zone = ZoneId.of("Europe/Prague")
    private fun ms(t: LocalDateTime) = t.atZone(zone).toInstant().toEpochMilli()

    @Test fun `parses time of day onto today`() {
        val now = ms(LocalDateTime.of(2026, 12, 23, 14, 0, 0))
        val line = DiagnosticsLogic.parseLine("13:59:58 connected: RC-110-001234 fw 4.15", now, zone)
        assertThat(line.wallMs).isEqualTo(ms(LocalDateTime.of(2026, 12, 23, 13, 59, 58)))
        assertThat(line.message).isEqualTo("connected: RC-110-001234 fw 4.15")
        assertThat(line.level).isEqualTo(LogLevel.INFO)
        assertThat(line.tag).isEqualTo("ble")
    }

    @Test fun `times after now belong to yesterday`() {
        val now = ms(LocalDateTime.of(2026, 12, 23, 0, 5, 0))
        val line = DiagnosticsLogic.parseLine("23:59:00 survey started (simulator)", now, zone)
        assertThat(line.wallMs).isEqualTo(ms(LocalDateTime.of(2026, 12, 22, 23, 59, 0)))
        assertThat(line.tag).isEqualTo("engine")
    }

    @Test fun `lines without a time keep the whole text`() {
        val line = DiagnosticsLogic.parseLine("odd line", 1_000, zone)
        assertThat(line.message).isEqualTo("odd line")
        assertThat(line.wallMs).isEqualTo(1_000)
    }

    @Test fun `level heuristic`() {
        assertThat(DiagnosticsLogic.levelOf("engine error: IllegalStateException: boom")).isEqualTo(LogLevel.ERROR)
        assertThat(DiagnosticsLogic.levelOf("link error: GattException: status 133")).isEqualTo(LogLevel.ERROR)
        assertThat(DiagnosticsLogic.levelOf("poll failed (2): timeout")).isEqualTo(LogLevel.WARN)
        assertThat(DiagnosticsLogic.levelOf("watch alarm not delivered (WARNING)")).isEqualTo(LogLevel.WARN)
        assertThat(DiagnosticsLogic.levelOf("device: SOUND_CTRL 0x3 → 0xfc")).isEqualTo(LogLevel.DEBUG)
        assertThat(DiagnosticsLogic.levelOf("device event CHARGE_START mask=0 []")).isEqualTo(LogLevel.DEBUG)
        assertThat(DiagnosticsLogic.levelOf("find #2 saved (id 5), peak 120 cps")).isEqualTo(LogLevel.INFO)
    }

    @Test fun `realtime count only while running`() {
        val dev = DeviceInfo("s", "RC-110", "4.15", "", 77.0, recordCounts = mapOf("RealTime" to 10, "Rare" to 1))
        assertThat(DiagnosticsLogic.realTimeCount(SurveyState(device = dev))).isNull()
        assertThat(DiagnosticsLogic.realTimeCount(SurveyState(phase = SurveyPhase.RUNNING, device = dev))).isEqualTo(10)
    }

    @Test fun `packet rate over a sliding window`() {
        val m = PacketRateMeter(windowMs = 10_000)
        assertThat(m.update(0, 0)).isNull()
        assertThat(m.update(500, 1)).isNull()
        assertThat(m.update(2_000, 4)).isWithin(1e-9).of(2.0)
        for (t in 3..20) m.update(t * 1_000L, t * 2)
        // Only the last ~10 s count: still 2 packets/s.
        assertThat(m.update(21_000, 42)).isWithin(1e-9).of(2.0)
        // New survey: counts restart, window resets.
        assertThat(m.update(22_000, 0)).isNull()
        assertThat(m.update(24_000, 4)).isWithin(1e-9).of(2.0)
        assertThat(m.update(25_000, null)).isNull()
    }

    @Test fun `state dump summarises history and spectrum`() {
        val dump = DiagnosticsLogic.stateDump(SurveyState(log = listOf("a", "b")), DebugRedactor("salt"))
        assertThat(dump).contains("phase=IDLE")
        assertThat(dump).contains("log=2 lines")
        assertThat(dump).contains("history=0 points")
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class DiagnosticsViewModelTest {
    private val main = UnconfinedTestDispatcher()
    @Before fun setUp() = Dispatchers.setMain(main)
    @After fun tearDown() = Dispatchers.resetMain()

    private class FakePrefs(p: UiPrefs = UiPrefs()) : UiPrefsAccess {
        val flow = MutableStateFlow(p)
        override val prefs: Flow<UiPrefs> get() = flow
        override suspend fun update(transform: (UiPrefs) -> UiPrefs) = flow.update(transform)
    }

    private class FakeFiles : DiagnosticsFiles {
        val captures = mutableListOf(CaptureFile("databuf-2026-12-23.log", 100, 1), CaptureFile("config-x.txt", 10, 0))
        var bundles = 0
        override suspend fun listCaptures(): List<CaptureFile> = captures.toList()
        override suspend fun delete(name: String): Boolean = captures.removeIf { it.name == name }
        override suspend fun shareUri(name: String): Uri = throw UnsupportedOperationException("no Uri in JVM tests")
        override suspend fun copyTo(name: String, target: Uri) = Unit
        override suspend fun settingsSnapshot(): String = "{}"
        override fun appInfo(): String = "test"
        override fun redactor(): DebugRedactor = DebugRedactor("test-salt")
        override suspend fun writeBundle(texts: Map<String, String>, captureCount: Int): Uri { bundles++; throw IllegalStateException("disk full") }
    }

    private var now = 0L

    @Test fun `log, counters, packet rate and switches`() = runTest(main) {
        val dev = DeviceInfo("s", "RC-110", "4.15", "", 77.0, recordCounts = mapOf("RealTime" to 0))
        val survey = MutableStateFlow(SurveyState(phase = SurveyPhase.RUNNING, target = Target.Simulator, device = dev, log = listOf("10:00:00 poll failed (1): timeout")))
        val commands = FakeSurveyCommands()
        val prefs = FakePrefs(UiPrefs(simulatorEnabled = true, rawCapture = true))
        val files = FakeFiles()
        val memory = FakeMemory(Target.Simulator)
        var cleared = 0
        val vm = DiagnosticsViewModel(
            survey, commands, prefs, files, memory, clearSessionLog = { cleared++ }, text = FakeText,
            elapsedMs = { now }, wallMs = { 1_000_000_000L }, tickMs = 1_000,
        )
        val messages = mutableListOf<DiagnosticsEvent>()
        backgroundScope.launch { vm.state.collect { } }
        backgroundScope.launch { vm.effects.collect { messages += it } }
        runCurrent()

        val s = vm.state.value
        assertThat(s.log.single().level).isEqualTo(LogLevel.WARN)
        assertThat(s.captures.map { it.name }).containsExactly("databuf-2026-12-23.log", "config-x.txt").inOrder()
        assertThat(s.simulatorEnabled).isTrue()
        assertThat(s.capturing).isTrue()
        assertThat(UiPrefs().rawCapture).isFalse() // privacy: raw capture is opt-in

        // 4 RealTime records per second.
        now = 2_000
        survey.value = survey.value.copy(device = dev.copy(recordCounts = mapOf("RealTime" to 8)))
        assertThat(vm.state.value.packetsPerSecond).isWithin(1e-9).of(4.0)
        assertThat(vm.state.value.recordCounts).containsEntry("RealTime", 8)

        vm.clearLog()
        assertThat(cleared).isEqualTo(1)

        vm.deleteCapture("config-x.txt")
        runCurrent()
        assertThat(vm.state.value.captures.map { it.name }).containsExactly("databuf-2026-12-23.log")

        vm.setCapture(false)
        vm.setDeveloperMode(true)
        runCurrent()
        assertThat(vm.state.value.capturing).isFalse()
        assertThat(vm.state.value.developerMode).isTrue()

        // Experimental detectors are on by default and independent of developer mode.
        assertThat(s.experimentalDetectors).isTrue()
        vm.setExperimentalDetectors(false)
        runCurrent()
        assertThat(vm.state.value.experimentalDetectors).isFalse()
        assertThat(vm.state.value.developerMode).isTrue()
        vm.setExperimentalDetectors(true)
        runCurrent()
        assertThat(vm.state.value.experimentalDetectors).isTrue()

        // Turning the simulator off stops the simulator survey and forgets it as the target.
        vm.setSimulator(false)
        runCurrent()
        assertThat(commands.calls).contains("stop")
        assertThat(memory.simulatorCleared).isEqualTo(1)
        assertThat(vm.state.value.simulatorEnabled).isFalse()
        assertThat(messages).contains(DiagnosticsEvent.Message(fakeText(R.string.ft_setup_diag_sim_stopped)))

        // A failing bundle export ends the busy state and reports the reason.
        vm.exportBundle()
        runCurrent()
        assertThat(files.bundles).isEqualTo(1)
        assertThat(vm.state.value.exportingBundle).isFalse()
        assertThat(messages).contains(DiagnosticsEvent.Message(fakeText(R.string.ft_setup_failed, "disk full")))
        advanceTimeBy(5_000)
    }
}
