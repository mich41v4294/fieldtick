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
import app.fieldtick.settings.DeviceAlarmQuantity
import app.fieldtick.settings.DeviceCommand
import app.fieldtick.settings.DeviceCountUnitUi
import app.fieldtick.settings.DeviceDoseUnitUi
import app.fieldtick.settings.DeviceOrientationUi
import app.fieldtick.settings.DeviceUiState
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

    private class Env(
        val scope: TestScope,
        state: SurveyState,
        saved: Target? = null,
        writeAlarms: Boolean = true,
        setup: FakeSurveyCommands.() -> Unit = {},
    ) {
        val survey = MutableStateFlow(state)
        val commands = FakeSurveyCommands().apply(setup)
        val memory = FakeMemory(saved)
        val companion = FakeCompanion()
        val config = MutableStateFlow(AlarmConfig(writeDeviceAlarms = writeAlarms))
        val developer = MutableStateFlow(false)
        val vm = DeviceViewModel(survey, commands, config, memory, companion, FakeText, developerMode = developer, now = { 1_798_027_200_000L }) { commands.scanFlow }
        val messages = mutableListOf<String>()
        val exports = mutableListOf<SettingsExport>()
        init {
            scope.backgroundScope.launch { vm.state.collect { } }
            scope.backgroundScope.launch { vm.messages.collect { messages += it } }
            scope.backgroundScope.launch { vm.exports.collect { exports += it } }
        }
    }

    /** The published state after the load hold: a fresh ViewModel emits nothing until the remembered detector is read. */
    private fun DeviceViewModel.ui(): DeviceUiState = checkNotNull(state.value) { "state is held (null) until the remembered detector loads" }

    @Test fun `command shows busy, then its localised result`() = runTest(main) {
        val e = Env(this, connected)
        e.commands.gate = CompletableDeferred()
        e.vm.syncTime()
        assertThat(e.vm.ui().busy).isEqualTo(DeviceCommand.SYNC_TIME)
        e.vm.resetDose() // refused while busy
        assertThat(e.commands.calls).doesNotContain("resetDose")
        e.commands.gate!!.complete(Unit)
        advanceUntilIdle()
        assertThat(e.vm.ui().busy).isNull()
        assertThat(e.vm.ui().lastResult).isEqualTo(fakeText(R.string.ft_setup_dev_time_synced))
        assertThat(e.messages).contains(fakeText(R.string.ft_setup_dev_busy))
    }

    @Test fun `failure is reported with the engine's reason`() = runTest(main) {
        val e = Env(this, connected)
        e.commands.result = Result.failure(IllegalStateException("not connected"))
        e.vm.resetDose()
        advanceUntilIdle()
        val expected = fakeText(R.string.ft_setup_failed, "not connected")
        assertThat(e.vm.ui().lastResult).isEqualTo(expected)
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
        // A detector that can't report its settings: only the backup-alarm write reads its registers.
        val legacy = device.copy(capabilities = device.capabilities!!.copy(supported = device.capabilities!!.supported - app.fieldtick.detector.Capability.SETTINGS_BACKUP))
        val e = Env(this, connected.copy(device = legacy), writeAlarms = false)
        e.vm.readSettings()
        advanceUntilIdle()
        assertThat(e.commands.calls).doesNotContain("writeDeviceAlarms")
        assertThat(e.vm.ui().lastResult).isEqualTo(fakeText(R.string.ft_setup_dev_read_needs_write))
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
        assertThat(e.vm.ui().controls.soundOn).isFalse()
        e.vm.setBrightness(7)
        advanceUntilIdle()
        assertThat(e.commands.calls).contains("display:7:null")
        assertThat(e.vm.ui().controls.brightness).isEqualTo(7)
        assertThat(e.memory.display[device.serial]?.brightness).isEqualTo(7)
        e.vm.setDisplayOff(30)
        advanceUntilIdle()
        assertThat(e.vm.ui().controls.displayOffSeconds).isEqualTo(30)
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
        assertThat(e.vm.ui().identity).isNull()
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

    @Test fun `opening the screen holds while the remembered detector loads instead of flashing the pairing card`() = runTest(main) {
        val gate = CompletableDeferred<Unit>()
        val memory = FakeMemory(ble).apply { loadGate = gate }
        val vm = DeviceViewModel(MutableStateFlow(SurveyState()), FakeSurveyCommands(), MutableStateFlow(AlarmConfig()), memory, FakeCompanion(), FakeText)
        val seen = mutableListOf<DeviceUiState?>()
        backgroundScope.launch { vm.state.collect { seen += it } }
        // The first frame of the page animation shows nothing yet — never the unpaired screen of a paired detector.
        assertThat(vm.state.value).isNull()
        assertThat(seen.first()).isNull()
        gate.complete(Unit)
        advanceUntilIdle()
        val ui = vm.ui()
        assertThat(ui.identity?.model).isEqualTo("RC-110")
        assertThat(ui.identity?.serial).isEqualTo("RC-110-001234")
        assertThat(ui.link).isEqualTo(LinkState.DISCONNECTED)
        // Once published, the paired-but-disconnected identity holds: no unpaired state ever reached the screen.
        assertThat(seen.filterNotNull().all { it.identity != null }).isTrue()
    }

    @Test fun `a storage failure still releases the hold instead of freezing the screen`() = runTest(main) {
        val gate = CompletableDeferred<Unit>()
        val memory = object : app.fieldtick.ui.connect.DetectorMemory {
            override suspend fun savedTarget(): Target? { gate.await(); throw IllegalStateException("prefs broken") }
            override suspend fun forget() {}
            override suspend fun clearSimulator() {}
            override suspend fun display(serial: String) = app.fieldtick.ui.connect.DisplayMemory()
            override suspend fun saveDisplay(serial: String, memory: app.fieldtick.ui.connect.DisplayMemory) {}
        }
        val vm = DeviceViewModel(MutableStateFlow(SurveyState()), FakeSurveyCommands(), MutableStateFlow(AlarmConfig()), memory, FakeCompanion(), FakeText)
        val seen = mutableListOf<DeviceUiState?>()
        backgroundScope.launch { vm.state.collect { seen += it } }
        assertThat(vm.state.value).isNull()
        gate.complete(Unit)
        advanceUntilIdle()
        // The remembered detector is unknown, so the pairing card is the honest state — but only after the hold.
        assertThat(vm.ui().identity).isNull()
        assertThat(seen.first()).isNull()
    }

    @Test fun `releasing a detector connected elsewhere keeps it on the screen`() = runTest(main) {
        val e = Env(this, connected, saved = null)
        advanceUntilIdle()
        e.vm.release()
        e.survey.value = connected.copy(phase = SurveyPhase.IDLE)
        val ui = e.vm.ui()
        assertThat(ui.identity?.serial).isEqualTo(device.serial)
        assertThat(ui.link).isEqualTo(LinkState.DISCONNECTED)
        e.memory.target = Target.Simulator
        e.vm.refreshSaved()
        advanceUntilIdle()
        assertThat(e.vm.ui().simulated).isTrue()
    }

    @Test fun `scan results feed the list and picking one connects`() = runTest(main) {
        val e = Env(this, SurveyState())
        advanceUntilIdle()
        e.vm.startScan()
        e.commands.scanFlow.emit(app.fieldtick.ble.FoundDevice(ble.address, ble.name, -70))
        assertThat(e.vm.ui().scan.devices.map { it.address }).containsExactly(ble.address)
        assertThat(e.vm.ui().scan.scanning).isTrue()
        val t = e.vm.prepareConnect(ble.address)
        assertThat(t).isEqualTo(ble)
        assertThat(e.vm.ui().scan.connectingAddress).isEqualTo(ble.address)
        assertThat(e.vm.ui().scan.scanning).isFalse()
        e.vm.connect(t)
        assertThat(e.commands.calls).contains("start:$ble")
        assertThat(e.vm.ui().identity?.address).isEqualTo(ble.address)
        assertThat(e.vm.ui().scan.connectingAddress).isNull()
    }

    // ---- detector-side settings: DeviceActions → driver commands ------------------------------------------

    private val typed = app.fieldtick.detector.DetectorSettings(
        displayBrightness = 5, displayAutoOffS = 15, displayOrientation = app.fieldtick.detector.DisplayOrientation.AUTO,
        displayOn = true, backlightOn = true, soundOn = true, vibrationOn = true,
        soundSources = app.fieldtick.detector.AlertSource.entries.toSet(), vibrationSources = app.fieldtick.engine.SurveyEngine.ALARMS_ONLY,
        doseRateAlarmsMicroSvH = listOf(1.0, 10.0), doseAlarmsMicroSv = listOf(100.0, 1000.0), countRateAlarmsCps = listOf(20.0, 60.0),
        doseUnit = app.fieldtick.detector.DoseUnit.SIEVERT, countRateUnit = app.fieldtick.detector.CountRateUnit.CPS, language = "en",
        energyCalibration = listOf(5.58, 2.4, 0.0004), vendorValues = mapOf("reg.SOUND_VOL" to "3"),
    )

    private fun FakeSurveyCommands.answerSettingsCommands() {
        detectorAnswers[app.fieldtick.detector.DetectorCommand.ReadDeviceSettings.javaClass] = typed
        detectorAnswers[app.fieldtick.detector.DetectorCommand.SetDisplay::class.java] = Unit
        detectorAnswers[app.fieldtick.detector.DetectorCommand.SetAlertSources::class.java] = Unit
        detectorAnswers[app.fieldtick.detector.DetectorCommand.WriteDeviceAlarms::class.java] = app.fieldtick.detector.DeviceAlarmSettings()
        detectorAnswers[app.fieldtick.detector.DetectorCommand.SetDeviceUnits::class.java] = Unit
        detectorAnswers[app.fieldtick.detector.DetectorCommand.SetDeviceLanguage::class.java] = Unit
        detectorAnswers[app.fieldtick.detector.DetectorCommand.WriteRegister::class.java] =
            app.fieldtick.detector.RegisterWriteResult(0x0521, "SOUND_VOL", 1, before = 3, written = 5, readBack = 5, verified = true)
    }

    @Test fun `every detector setting action sends its driver command`() = runTest(main) {
        val e = Env(this, connected, writeAlarms = false) { answerSettingsCommands() }
        advanceUntilIdle()
        // Read once on connect; the screen shows what the detector reported.
        assertThat(e.commands.executed).contains(app.fieldtick.detector.DetectorCommand.ReadDeviceSettings)
        val c = e.vm.ui().controls
        assertThat(c.countAlarm2Cps).isEqualTo(60.0)
        assertThat(c.language).isEqualTo("en")
        assertThat(c.vendorValues).containsEntry("SOUND_VOL", "3")
        val f = e.vm.ui().features
        assertThat(f.backup).isTrue()
        assertThat(f.powerOff).isTrue()
        assertThat(f.alarmLevels.keys).containsExactly(DeviceAlarmQuantity.DOSE_RATE, DeviceAlarmQuantity.DOSE, DeviceAlarmQuantity.COUNT_RATE)
        assertThat(f.doseRateManagedByApp).isFalse()

        e.vm.setScreenOn(false); advanceUntilIdle()
        e.vm.setBacklight(true); advanceUntilIdle()
        e.vm.setOrientation(DeviceOrientationUi.LEFT); advanceUntilIdle()
        e.vm.setSignals(DeviceSignal.ALARMS_ONLY, null); advanceUntilIdle()
        e.vm.setAlarmLevel(DeviceAlarmQuantity.COUNT_RATE, 2, 80.0); advanceUntilIdle()
        e.vm.setAlarmLevel(DeviceAlarmQuantity.DOSE_RATE, 1, 0.5); advanceUntilIdle()
        e.vm.setDoseUnit(DeviceDoseUnitUi.ROENTGEN); advanceUntilIdle()
        e.vm.setCountUnit(DeviceCountUnitUi.CPM); advanceUntilIdle()
        e.vm.setLanguage("ru"); advanceUntilIdle()
        e.vm.writeRegister(0x0521, 5); advanceUntilIdle()

        val writes = e.commands.executed.filter { it != app.fieldtick.detector.DetectorCommand.ReadDeviceSettings }
        assertThat(writes).containsExactly(
            app.fieldtick.detector.DetectorCommand.SetDisplay(on = false),
            app.fieldtick.detector.DetectorCommand.SetDisplay(backlightOn = true),
            app.fieldtick.detector.DetectorCommand.SetDisplay(orientation = app.fieldtick.detector.DisplayOrientation.LEFT),
            app.fieldtick.detector.DetectorCommand.SetAlertSources(app.fieldtick.engine.SurveyEngine.ALARMS_ONLY, null),
            // The other level of the pair goes along unchanged, so the driver can check level 1 ≤ level 2.
            app.fieldtick.detector.DetectorCommand.WriteDeviceAlarms(app.fieldtick.detector.DeviceAlarmSettings(countRateLevelsCps = listOf(20.0, 80.0))),
            app.fieldtick.detector.DetectorCommand.WriteDeviceAlarms(app.fieldtick.detector.DeviceAlarmSettings(doseRateLevelsMicroSvH = listOf(0.5, 10.0))),
            app.fieldtick.detector.DetectorCommand.SetDeviceUnits(dose = app.fieldtick.detector.DoseUnit.ROENTGEN),
            app.fieldtick.detector.DetectorCommand.SetDeviceUnits(countRate = app.fieldtick.detector.CountRateUnit.CPM),
            app.fieldtick.detector.DetectorCommand.SetDeviceLanguage("ru"),
            app.fieldtick.detector.DetectorCommand.WriteRegister(0x0521, 5, confirm = true),
        ).inOrder()
        // Every write is followed by a fresh read; alarm-related ones also refresh the engine's copy.
        assertThat(e.commands.executed.count { it == app.fieldtick.detector.DetectorCommand.ReadDeviceSettings }).isAtLeast(writes.size)
        assertThat(e.commands.calls.count { it == "refreshDeviceAlarms" }).isEqualTo(3)
        assertThat(e.vm.ui().lastRegisterWrite!!.verified).isTrue()
        assertThat(e.vm.ui().lastResult).isEqualTo(fakeText(R.string.ft_dev_register_written))
    }

    @Test fun `dose-rate levels stay read-only while FieldTick writes them`() = runTest(main) {
        val e = Env(this, connected, writeAlarms = true) { answerSettingsCommands() }
        advanceUntilIdle()
        assertThat(e.vm.ui().features.doseRateManagedByApp).isTrue()
        e.vm.setAlarmLevel(DeviceAlarmQuantity.DOSE_RATE, 1, 0.5)
        advanceUntilIdle()
        assertThat(e.commands.executed.filterIsInstance<app.fieldtick.detector.DetectorCommand.WriteDeviceAlarms>()).isEmpty()
        assertThat(e.messages).contains(fakeText(R.string.ft_dev_alarm_managed))
    }

    @Test fun `power off uses the engine's expected-disconnect command and says how to get the detector back`() = runTest(main) {
        val e = Env(this, connected)
        e.vm.powerOff()
        advanceUntilIdle()
        assertThat(e.commands.calls).contains("powerOff")
        assertThat(e.commands.executed.filterIsInstance<app.fieldtick.detector.DetectorCommand.PowerOff>()).isEmpty()
        assertThat(e.vm.ui().lastResult).isEqualTo(fakeText(R.string.ft_dev_powered_off))
        // After the survey ended on purpose, the screen keeps the detector and offers Connect.
        e.survey.value = SurveyState(detectorPoweredOff = true, target = ble, device = device)
        advanceUntilIdle()
        assertThat(e.vm.ui().poweredOff).isTrue()
        assertThat(e.vm.ui().identity).isNotNull()
    }

    @Test fun `a stopped simulator session is judged off and the screen offers Connect`() {
        // After a manual stop of the simulator the engine judges the detector off (the session owns the
        // simulator instance; stopping the session drops it): the notice card with its Connect action
        // appears — DeviceScreen shows it for poweredOff with a disconnected link.
        val stopped = SurveyState(
            phase = SurveyPhase.IDLE, target = Target.Simulator, device = device, detectorPoweredOff = true,
        )
        val ui = map(stopped, saved = Target.Simulator)
        assertThat(ui.poweredOff).isTrue()
        assertThat(ui.link).isEqualTo(LinkState.DISCONNECTED)
        assertThat(ui.simulated).isTrue()
        assertThat(ui.identity).isNotNull()
    }

    @Test fun `a stopped real detector is not claimed to be turned off`() {
        // A real detector keeps running after the app disconnects: without the power-off flow the screen
        // must not say "Detector turned off".
        val stopped = connected.copy(phase = SurveyPhase.IDLE)
        assertThat(map(stopped, saved = ble).poweredOff).isFalse()
    }

    @Test fun `kc761 mtu problem is explained in words`() {
        val s = connected.copy(link = LinkInfo(state = LinkState.RECONNECTING, problem = app.fieldtick.session.LinkProblem.MtuTooSmall("KC761", 185, 23)))
        assertThat(map(s).linkProblem).isEqualTo(fakeText(R.string.ft_dev_mtu_too_small, "KC761", 185))
        assertThat(map(connected).linkProblem).isNull()
    }

    @Test fun `all link problem states are surfaced in DeviceUiState`() {
        val cases = listOf(
            app.fieldtick.session.LinkProblem.MtuTooSmall("KC761", 185, 23) to fakeText(R.string.ft_dev_mtu_too_small, "KC761", 185),
            app.fieldtick.session.LinkProblem.PermissionDenied(app.fieldtick.model.TransportKind.LAN, "denied") to
                fakeText(R.string.ft_connect_problem_permission, "LAN", "denied"),
            app.fieldtick.session.LinkProblem.UnlockRequired("locked") to fakeText(R.string.ft_connect_problem_unlock),
            app.fieldtick.session.LinkProblem.Detached("unplugged") to fakeText(R.string.ft_connect_problem_detached),
            app.fieldtick.session.LinkProblem.NetworkUnavailable to fakeText(R.string.ft_connect_problem_network),
        )
        for ((problem, expected) in cases) {
            val s = connected.copy(link = LinkInfo(state = LinkState.RECONNECTING, problem = problem))
            assertThat(map(s).linkProblem).isEqualTo(expected)
        }
    }

    @Test fun `export saves a personal backup with the serial`() = runTest(main) {
        val e = Env(this, connected) {
            detectorAnswers[app.fieldtick.detector.DetectorCommand.ReadSettingsSnapshot.javaClass] = app.fieldtick.detector.DeviceSettingsSnapshot(
                app.fieldtick.detector.DetectorIdentity("radiacode", "RadiaCode", "RC-110", "RC-110-001234", emptyList(), storageKey = "RC-110-001234"),
                1_798_027_200_000L, typed.toValues(),
            )
        }
        e.vm.exportSettings()
        advanceUntilIdle()
        val x = e.exports.single()
        assertThat(x.fileName).endsWith(".json")
        assertThat(app.fieldtick.detector.DeviceSettingsSnapshot.fromJson(x.json).identity.serial).isEqualTo("RC-110-001234")
    }

    @Test fun `restore preview marks managed levels and offers calibration only for the same unit`() = runTest(main) {
        val e = Env(this, connected, writeAlarms = true) {
            answerSettingsCommands()
            detectorAnswers[app.fieldtick.detector.DetectorCommand.RestoreSettings::class.java] = app.fieldtick.detector.RestoreReport(
                listOf(app.fieldtick.detector.RestoreFieldResult("display.brightness", app.fieldtick.detector.SettingGroup.DISPLAY, "5", "3", "3", app.fieldtick.detector.RestoreStatus.WRITTEN)),
            )
        }
        advanceUntilIdle()
        val mine = app.fieldtick.detector.DetectorIdentity("radiacode", "RadiaCode", "RC-110", "RC-110-001234", emptyList(), storageKey = "RC-110-001234")
        val file = typed.copy(displayBrightness = 3, doseRateAlarmsMicroSvH = listOf(2.0, 10.0), energyCalibration = listOf(5.0, 2.5, 0.0004))
        e.vm.previewRestore(app.fieldtick.detector.DeviceSettingsSnapshot(mine, 1L, file.toValues()).toJson(), "backup.json")
        advanceUntilIdle()
        val p = e.vm.ui().restorePreview!!
        assertThat(p.rows.single { it.key == "display.brightness" }.action).isEqualTo(app.fieldtick.settings.RestoreRowAction.WRITE)
        val dr = p.rows.single { it.key == "alarm.dose_rate.1" }
        assertThat(dr.action).isEqualTo(app.fieldtick.settings.RestoreRowAction.SKIP)
        assertThat(dr.note).isEqualTo(fakeText(R.string.ft_dev_restore_managed_note))
        assertThat(p.calibrationOffered).isTrue()

        e.vm.confirmRestore(includeCalibration = true)
        advanceUntilIdle()
        val cmd = e.commands.executed.filterIsInstance<app.fieldtick.detector.DetectorCommand.RestoreSettings>().single()
        assertThat(cmd.includeCalibration).isTrue()
        assertThat(cmd.confirmCalibration).isTrue()
        assertThat(cmd.snapshot.values).doesNotContainKey("alarm.dose_rate.1")
        assertThat(e.vm.ui().restorePreview).isNull()
        assertThat(e.vm.ui().restoreResult!!.written).isEqualTo(1)

        // Another unit's file: its calibration is never offered.
        val other = mine.copy(serial = "RC-110-009999", storageKey = "RC-110-009999")
        e.vm.previewRestore(app.fieldtick.detector.DeviceSettingsSnapshot(other, 1L, file.toValues()).toJson(), "other.json")
        advanceUntilIdle()
        assertThat(e.vm.ui().restorePreview!!.calibrationOffered).isFalse()
        e.vm.confirmRestore(includeCalibration = true)
        advanceUntilIdle()
        assertThat(e.commands.executed.filterIsInstance<app.fieldtick.detector.DetectorCommand.RestoreSettings>().last().includeCalibration).isFalse()

        e.vm.previewRestore("not json", "x.txt")
        advanceUntilIdle()
        assertThat(e.messages).contains(fakeText(R.string.ft_dev_import_invalid))
    }
}
