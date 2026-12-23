package app.fieldtick.ui.connect

import app.fieldtick.ble.FoundDevice
import app.fieldtick.engine.LinkInfo
import app.fieldtick.engine.SurveyPhase
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.LinkState
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.session.Target
import app.fieldtick.settings.FoundDetector
import app.fieldtick.settings.ScanUiState
import app.fieldtick.ui.device.FakeMemory
import app.fieldtick.ui.device.FakeSurveyCommands
import app.fieldtick.ui.device.FakeText
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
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

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectFlowTest {
    private val main = UnconfinedTestDispatcher()
    @Before fun setUp() = Dispatchers.setMain(main)
    @After fun tearDown() = Dispatchers.resetMain()

    private val ble = Target.Ble("AA:BB:CC:DD:EE:FF", "RC-110-001234")

    @Test fun `scan stops after the timeout and keeps the results`() = runTest(main) {
        val source = MutableSharedFlow<FoundDevice>()
        val c = ScanController({ source }, backgroundScope, timeoutMs = 15_000)
        c.start()
        runCurrent()
        source.emit(FoundDevice("11:22", "RC-103-1", -80))
        source.emit(FoundDevice("11:22", "RC-103-1", -75))
        assertThat(c.state.value.devices).containsExactly(FoundDetector("11:22", "RC-103-1", -75, vendorLabel = "RadiaCode", driverId = "radiacode"))
        assertThat(c.lastRssi("11:22")).isEqualTo(-75)
        advanceTimeBy(15_001)
        runCurrent()
        assertThat(c.state.value.scanning).isFalse()
        assertThat(c.state.value.devices).hasSize(1)
    }

    @Test fun `scan failure is shown and only one controller scans at a time`() = runTest(main) {
        val failing = ScanController({ flow { throw IllegalStateException("Bluetooth is off") } }, backgroundScope, describeError = { scanErrorText(FakeText, it) })
        failing.start()
        runCurrent()
        assertThat(failing.state.value.error).isEqualTo(FakeText.get(app.fieldtick.R.string.ft_setup_gate_bt_off))
        assertThat(failing.state.value.scanning).isFalse()

        val a = ScanController({ MutableSharedFlow() }, backgroundScope)
        val b = ScanController({ MutableSharedFlow() }, backgroundScope)
        a.start()
        b.start()
        runCurrent()
        assertThat(a.state.value.scanning).isFalse()
        assertThat(b.state.value.scanning).isTrue()
        b.stop()
    }

    @Test fun `remembered detector gets its own card and the simulator row follows the prefs`() {
        val scan = ScanUiState(scanning = true, devices = listOf(FoundDetector(ble.address, ble.name, -60), FoundDetector("11:22", "RC-103-1", -80)))
        val ui = mapConnectUiState(SurveyState(), ble, scan, UiPrefs(), searched = true)
        assertThat(ui.remembered).isEqualTo(ble)
        assertThat(ui.rememberedRssi).isEqualTo(-60)
        assertThat(ui.scan.devices.map { it.address }).containsExactly("11:22")
        assertThat(ui.showSimulator).isFalse()
        assertThat(mapConnectUiState(SurveyState(), null, scan, UiPrefs(developerMode = true), true).showSimulator).isTrue()
        assertThat(mapConnectUiState(SurveyState(), null, scan, UiPrefs(simulatorEnabled = true), true).showSimulator).isTrue()
        val running = SurveyState(phase = SurveyPhase.RUNNING, target = ble, link = LinkInfo(state = LinkState.CONNECTED))
        val r = mapConnectUiState(running, ble, ScanUiState(), UiPrefs(), false)
        assertThat(r.isCurrent(ble)).isTrue()
        assertThat(r.link).isEqualTo(LinkState.CONNECTED)
    }

    @Test fun `view model loads the remembered detector and connects`() = runTest(main) {
        val commands = FakeSurveyCommands()
        val vm = ConnectFlowViewModel(MutableStateFlow(SurveyState()), commands, MutableStateFlow(UiPrefs()), FakeMemory(ble), FakeText) { commands.scanFlow }
        backgroundScope.launch { vm.state.collect { } }
        vm.onOpen()
        vm.startScan()
        runCurrent() // not advanceUntilIdle: that would run the 15 s scan timeout
        assertThat(vm.state.value.remembered).isEqualTo(ble)
        assertThat(vm.state.value.searched).isTrue()
        commands.scanFlow.emit(FoundDevice("11:22", "RC-103-1", -80))
        val t = vm.prepareConnect("11:22")
        assertThat(t).isEqualTo(Target.Ble("11:22", "RC-103-1"))
        assertThat(vm.state.value.scan.connectingAddress).isEqualTo("11:22")
        vm.connect(t)
        assertThat(commands.calls).contains("start:$t")
        assertThat(vm.state.value.scan.connectingAddress).isNull()
        vm.onClose()
        assertThat(vm.state.value.scan.scanning).isFalse()
    }
}
