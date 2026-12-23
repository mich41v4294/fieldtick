package app.fieldtick.ui.device

import app.fieldtick.R
import app.fieldtick.engine.DeviceAlarmState
import app.fieldtick.engine.DeviceInfo
import app.fieldtick.engine.LinkInfo
import app.fieldtick.engine.SurveyPhase
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.LinkState
import app.fieldtick.session.Target
import app.fieldtick.settings.DeviceCommand
import app.fieldtick.settings.ScanUiState
import app.fieldtick.settings.logic.DeviceSignal
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DeviceViewModelTest {
    private val ble = Target.Ble("AA:BB:CC:DD:EE:FF", "RC-110-001234")
    private val regs = DeviceAlarmState(
        app.fieldtick.detector.DeviceAlarmSettings(
            doseRateLevelsMicroSvH = listOf(1.0, 10.0), soundOn = true, vibrationOn = false,
            soundSources = app.fieldtick.engine.SurveyEngine.ALARMS_ONLY,
            vibrationSources = setOf(app.fieldtick.detector.AlertSource.CLICKS, app.fieldtick.detector.AlertSource.DOSE_RATE_ALARM_1),
        ),
    )
    private val device = DeviceInfo(
        serial = "RC-110-001234", model = "RC-110", firmware = "4.15", firmwareBuild = "Dec 1 2025", cpsPerMicroSvH = 77.0,
        batteryPct = 80, charging = false, temperatureC = 21.5, configSource = "device", incompleteBuffers = 2, alarmRegisters = regs,
        capabilities = app.fieldtick.detector.radiacode.RadiacodeConnection.CAPABILITIES,
    )
    private val connected = SurveyState(
        phase = SurveyPhase.RUNNING, target = ble, device = device,
        link = LinkInfo(state = LinkState.CONNECTED, reconnects = 3, dataAgeMs = 400),
    )

    private fun map(s: SurveyState, saved: Target? = null, local: DeviceLocal = DeviceLocal(), rssi: Int? = null) =
        mapDeviceUiState(s, saved, local, ScanUiState(), rssi, companionSupported = true, text = FakeText)

    @Test fun `nothing remembered and nothing running shows the pairing card`() {
        val ui = map(SurveyState())
        assertThat(ui.identity).isNull()
        assertThat(ui.link).isEqualTo(LinkState.DISCONNECTED)
        assertThat(ui.lastDataAgeMs).isNull()
    }

    @Test fun `stale device info is ignored after the detector was forgotten`() {
        val stopped = connected.copy(phase = SurveyPhase.IDLE)
        assertThat(map(stopped, saved = null).identity).isNull()
    }

    @Test fun `remembered detector without a connection gets an identity from its name`() {
        val ui = map(SurveyState(), saved = ble)
        assertThat(ui.identity?.model).isEqualTo("RC-110")
        assertThat(ui.identity?.serial).isEqualTo("RC-110-001234")
        assertThat(ui.identity?.address).isEqualTo(ble.address)
        assertThat(ui.link).isEqualTo(LinkState.DISCONNECTED)
        assertThat(ui.simulated).isFalse()
    }

    @Test fun `released detector keeps the last known identity but is disconnected`() {
        val ui = map(connected.copy(phase = SurveyPhase.IDLE), saved = ble)
        assertThat(ui.identity?.firmware).isEqualTo("4.15")
        assertThat(ui.link).isEqualTo(LinkState.DISCONNECTED)
        assertThat(ui.lastDataAgeMs).isNull()
    }

    @Test fun `connected detector maps identity health and registers`() {
        val ui = map(connected, rssi = -60, local = DeviceLocal(serial = device.serial))
        assertThat(ui.link).isEqualTo(LinkState.CONNECTED)
        assertThat(ui.identity?.serial).isEqualTo("RC-110-001234")
        assertThat(ui.identity?.firmwareBuild).isEqualTo("Dec 1 2025")
        assertThat(ui.identity?.configSource).isEqualTo("device")
        assertThat(ui.identity?.address).isEqualTo(ble.address)
        assertThat(ui.batteryPct).isEqualTo(80)
        assertThat(ui.temperatureC).isEqualTo(21.5)
        assertThat(ui.reconnects).isEqualTo(3)
        assertThat(ui.incompleteBuffers).isEqualTo(2)
        assertThat(ui.lastDataAgeMs).isEqualTo(400)
        assertThat(ui.rssiDbm).isEqualTo(-60)
        val c = ui.controls
        assertThat(c.soundOn).isTrue()
        assertThat(c.vibrationOn).isFalse()
        assertThat(c.soundSignals).isEqualTo(DeviceSignal.ALARMS_ONLY)
        assertThat(c.vibrationSignals).containsExactly(DeviceSignal.CLICKS, DeviceSignal.DOSE_RATE_ALARM_1)
        assertThat(c.deviceAlarm1MicroSvH).isEqualTo(1.0)
        assertThat(c.deviceAlarm2MicroSvH).isEqualTo(10.0)
        assertThat(c.brightness).isEqualTo(DeviceViewModel.DEFAULT_BRIGHTNESS)
        assertThat(c.displayOffSeconds).isEqualTo(DeviceViewModel.DEFAULT_AUTO_OFF_S)
        assertThat(ui.companionSupported).isTrue()
    }

    @Test fun `display values come from what the app wrote, and only for that detector`() {
        assertThat(map(connected, local = DeviceLocal(serial = device.serial, brightness = 8, autoOffS = 30)).controls.brightness).isEqualTo(8)
        assertThat(map(connected, local = DeviceLocal(serial = "other", brightness = 8)).controls.brightness).isNull()
    }

    @Test fun `sound override holds only while the engine has not re-read the registers`() {
        val local = DeviceLocal(serial = device.serial, soundOn = false, overrideBase = regs)
        assertThat(map(connected, local = local).controls.soundOn).isFalse()
        val reread = connected.copy(device = device.copy(alarmRegisters = regs.copy()))
        assertThat(map(reread, local = local).controls.soundOn).isTrue()
    }

    @Test fun `simulator is flagged and hides companion pairing and rssi`() {
        val sim = connected.copy(target = Target.Simulator)
        val ui = map(sim, rssi = -50)
        assertThat(ui.simulated).isTrue()
        assertThat(ui.companionSupported).isFalse()
        assertThat(ui.rssiDbm).isNull()
        val idle = map(SurveyState(), saved = Target.Simulator)
        assertThat(idle.simulated).isTrue()
        assertThat(idle.identity?.serial).isEqualTo(fakeText(R.string.ft_setup_dev_simulator_name))
    }

    @Test fun `model from advertised name`() {
        assertThat(modelFromName("RC-103G-000001")).isEqualTo("RC-103G")
        // Other detector families: the advertised name as is.
        assertThat(modelFromName("ScintiCore-42")).isEqualTo("ScintiCore-42")
    }

    // ---- ViewModel ---------------------------------------------------------------------------------------

    private val main = UnconfinedTestDispatcher()
    @Before fun setUp() = Dispatchers.setMain(main)
    @After fun tearDown() = Dispatchers.resetMain()

    private class Env(val scope: TestScope, state: SurveyState, saved: Target? = null, writeAlarms: Boolean = true) {
        val survey = MutableStateFlow(state)
        val commands = FakeSurveyCommands()
        val memory = FakeMemory(saved)
        val companion = FakeCompanion()
        val config = MutableStateFlow(AlarmConfig(writeDeviceAlarms = writeAlarms))
        val vm = DeviceViewModel(survey, commands, config, memory, companion, FakeText) { commands.scanFlow }
        val messages = mutableListOf<String>()
        init {
            scope.backgroundScope.launch { vm.state.collect { } }
            scope.backgroundScope.launch { vm.messages.collect { messages += it } }
        }
    }

    @Test fun `command shows busy, then its localised result`() = runTest(main) {
        val e = Env(this, connected)
        e.commands.gate = CompletableDeferred()
        e.vm.syncTime()
        assertThat(e.vm.state.value.busy).isEqualTo(DeviceCommand.SYNC_TIME)
        e.vm.resetDose() // refused while busy
        assertThat(e.commands.calls).doesNotContain("resetDose")
        e.commands.gate!!.complete(Unit)
        advanceUntilIdle()
        assertThat(e.vm.state.value.busy).isNull()
        assertThat(e.vm.state.value.lastResult).isEqualTo(fakeText(R.string.ft_setup_dev_time_synced))
        assertThat(e.messages).contains(fakeText(R.string.ft_setup_dev_busy))
    }

    @Test fun `failure is reported with the engine's reason`() = runTest(main) {
        val e = Env(this, connected)
        e.commands.result = Result.failure(IllegalStateException("not connected"))
        e.vm.resetDose()
        advanceUntilIdle()
        val expected = fakeText(R.string.ft_setup_failed, "not connected")
        assertThat(e.vm.state.value.lastResult).isEqualTo(expected)
        assertThat(e.messages).contains(expected)
    }

    @Test fun `commands are refused while disconnected`() = runTest(main) {
        val e = Env(this, SurveyState(), saved = ble)
        e.vm.resetSpectrum()
        advanceUntilIdle()
        assertThat(e.commands.calls).isEmpty()
        assertThat(e.messages).contains(fakeText(R.string.ft_setup_dev_not_connected))
    }

    @Test fun `reading settings needs the backup-alarm write to be allowed`() = runTest(main) {
        val e = Env(this, connected, writeAlarms = false)
        e.vm.readSettings()
        advanceUntilIdle()
        assertThat(e.commands.calls).doesNotContain("writeDeviceAlarms")
        assertThat(e.vm.state.value.lastResult).isEqualTo(fakeText(R.string.ft_setup_dev_read_needs_write))
        e.config.value = AlarmConfig(writeDeviceAlarms = true)
        e.vm.readSettings()
        advanceUntilIdle()
        assertThat(e.commands.calls).contains("writeDeviceAlarms")
    }

    @Test fun `sound switch keeps the written value and brightness is remembered per detector`() = runTest(main) {
        val e = Env(this, connected)
        advanceUntilIdle()
        e.vm.setSound(false)
        advanceUntilIdle()
        assertThat(e.commands.calls).contains("sound:false")
        assertThat(e.vm.state.value.controls.soundOn).isFalse()
        e.vm.setBrightness(7)
        advanceUntilIdle()
        assertThat(e.commands.calls).contains("display:7:null")
        assertThat(e.vm.state.value.controls.brightness).isEqualTo(7)
        assertThat(e.memory.display[device.serial]?.brightness).isEqualTo(7)
        e.vm.setDisplayOff(30)
        advanceUntilIdle()
        assertThat(e.vm.state.value.controls.displayOffSeconds).isEqualTo(30)
        assertThat(e.memory.display[device.serial]).isEqualTo(app.fieldtick.ui.connect.DisplayMemory(7, 30))
    }

    @Test fun `forget stops the survey and clears memory and association`() = runTest(main) {
        val e = Env(this, connected, saved = ble)
        advanceUntilIdle()
        e.vm.forget()
        advanceUntilIdle()
        assertThat(e.commands.calls).contains("stop")
        assertThat(e.memory.forgotten).isEqualTo(1)
        assertThat(e.companion.disassociated).containsExactly(ble.address)
        e.survey.value = connected.copy(phase = SurveyPhase.IDLE)
        assertThat(e.vm.state.value.identity).isNull()
    }

    @Test fun `release and reconnect use the remembered detector`() = runTest(main) {
        val e = Env(this, SurveyState(), saved = ble)
        advanceUntilIdle()
        e.vm.release()
        assertThat(e.commands.calls).contains("release")
        e.vm.reconnect()
        advanceUntilIdle()
        assertThat(e.commands.calls).contains("start:$ble")
    }

    @Test fun `releasing a detector connected elsewhere keeps it on the screen`() = runTest(main) {
        val e = Env(this, connected, saved = null)
        advanceUntilIdle()
        e.vm.release()
        e.survey.value = connected.copy(phase = SurveyPhase.IDLE)
        val ui = e.vm.state.value
        assertThat(ui.identity?.serial).isEqualTo(device.serial)
        assertThat(ui.link).isEqualTo(LinkState.DISCONNECTED)
        e.memory.target = Target.Simulator
        e.vm.refreshSaved()
        advanceUntilIdle()
        assertThat(e.vm.state.value.simulated).isTrue()
    }

    @Test fun `scan results feed the list and picking one connects`() = runTest(main) {
        val e = Env(this, SurveyState())
        advanceUntilIdle()
        e.vm.startScan()
        e.commands.scanFlow.emit(app.fieldtick.ble.FoundDevice(ble.address, ble.name, -70))
        assertThat(e.vm.state.value.scan.devices.map { it.address }).containsExactly(ble.address)
        assertThat(e.vm.state.value.scan.scanning).isTrue()
        val t = e.vm.prepareConnect(ble.address)
        assertThat(t).isEqualTo(ble)
        assertThat(e.vm.state.value.scan.connectingAddress).isEqualTo(ble.address)
        assertThat(e.vm.state.value.scan.scanning).isFalse()
        e.vm.connect(t)
        assertThat(e.commands.calls).contains("start:$ble")
        assertThat(e.vm.state.value.identity?.address).isEqualTo(ble.address)
        assertThat(e.vm.state.value.scan.connectingAddress).isNull()
    }
}
