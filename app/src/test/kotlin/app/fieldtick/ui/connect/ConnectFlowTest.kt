package app.fieldtick.ui.connect

import app.fieldtick.ble.FoundDevice
import app.fieldtick.detector.linegeiger.LineGeigerConfig
import app.fieldtick.detector.linegeiger.SavedLineGeigerConfig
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
        assertThat(c.state.value.devices).containsExactly(FoundDetector("11:22", "RC-103-1", -75, vendorLabel = null, driverId = "radiacode"))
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
        val vm = ConnectFlowViewModel(
            survey = MutableStateFlow(SurveyState()),
            commands = commands,
            prefs = MutableStateFlow(UiPrefs()),
            memory = FakeMemory(ble),
            text = FakeText,
            scanSource = { commands.scanFlow },
        )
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

    @Test fun `usb generic chip opens disambiguation dialog and records choice`() = runTest(main) {
        val ch340 = UsbEndpointItem(
            deviceId = "/dev/bus/usb/001/002",
            vendorId = 0x1A86,
            productId = 0x7523,
            interfaceClasses = setOf(0xFF),
            manufacturer = "WCH",
            product = "USB Serial",
            isAmbiguous = true,
            permissionGranted = true,
        )
        val chosen = mutableListOf<Pair<UsbEndpointItem, String?>>()
        val vm = ConnectFlowViewModel(
            survey = MutableStateFlow(SurveyState()),
            commands = FakeSurveyCommands(),
            prefs = MutableStateFlow(UiPrefs()),
            memory = FakeMemory(null),
            text = FakeText,
            usbSource = object : UsbDiscoverySource {
                override val devices = MutableStateFlow(listOf(ch340))
                override val deviceLocked = MutableStateFlow(false)
            },
            connector = object : MultiTransportConnector {
                override fun connectUsb(item: UsbEndpointItem, chosenDriverId: String?): ConnectAttemptResult {
                    chosen += item to chosenDriverId
                    return ConnectAttemptResult.Started
                }
            },
        )
        backgroundScope.launch { vm.state.collect { } }
        vm.selectTab(ConnectTab.USB)
        runCurrent()
        assertThat(vm.state.value.selectedTab).isEqualTo(ConnectTab.USB)
        vm.onUsbDeviceClick(ch340)
        runCurrent()
        assertThat(vm.state.value.pendingUsbDisambiguation).isEqualTo(ch340)
        vm.onUsbDisambiguationPick("radpro")
        runCurrent()
        assertThat(vm.state.value.pendingUsbDisambiguation).isNull()
        assertThat(chosen).containsExactly(ch340 to "radpro")
    }

    @Test fun `saved line profile connects with the selected BLE profile`() = runTest(main) {
        val commands = FakeSurveyCommands()
        val vm = ConnectFlowViewModel(
            survey = MutableStateFlow(SurveyState()),
            commands = commands,
            prefs = MutableStateFlow(UiPrefs()),
            memory = FakeMemory(null),
            text = FakeText,
        )
        backgroundScope.launch { vm.state.collect { } }
        val profile = SavedLineGeigerConfig("lab-profile", "Lab Geiger", LineGeigerConfig.DEFAULT)

        vm.connectLineGeigerBle(" AA:BB:CC:DD:EE:FF ", profile, "BLE HM-10 (FFE0/FFE1)")

        val expected = Target.Ble(
            address = "AA:BB:CC:DD:EE:FF",
            name = profile.displayName,
            driverId = "line-geiger",
            configId = profile.id,
            configJson = profile.config.encodeConfigJson(),
            configDisplayName = profile.displayName,
            bleProfileName = "BLE HM-10 (FFE0/FFE1)",
        )
        assertThat(commands.calls).containsExactly("start:$expected")
        vm.onClose()
    }

    @Test fun `manual network entry validates host and port`() = runTest(main) {
        val connected = mutableListOf<LanEndpointItem>()
        val vm = ConnectFlowViewModel(
            survey = MutableStateFlow(SurveyState()),
            commands = FakeSurveyCommands(),
            prefs = MutableStateFlow(UiPrefs()),
            memory = FakeMemory(null),
            text = FakeText,
            connector = object : MultiTransportConnector {
                override fun connectLan(item: LanEndpointItem): ConnectAttemptResult {
                    connected += item
                    return ConnectAttemptResult.Started
                }
            },
        )
        backgroundScope.launch { vm.state.collect { } }
        vm.selectTab(ConnectTab.NETWORK)
        vm.updateManualHost("   ")
        vm.submitManualNetwork()
        runCurrent()
        assertThat(vm.state.value.manualError).isTrue()
        assertThat(connected).isEmpty()

        vm.updateManualHost("192.168.1.42")
        vm.updateManualPort("99999")
        vm.submitManualNetwork()
        runCurrent()
        assertThat(vm.state.value.manualError).isTrue()

        vm.updateManualProtocol(LanProtocol.HTTP_POLL)
        vm.updateManualPort("")
        vm.submitManualNetwork()
        runCurrent()
        assertThat(vm.state.value.manualError).isFalse()
        assertThat(connected).containsExactly(LanEndpointItem("192.168.1.42", 80, "192.168.1.42", LanProtocol.HTTP_POLL))
    }

    @Test fun `all five LinkProblem states map to distinct non-empty text`() {
        val problems = listOf(
            app.fieldtick.session.LinkProblem.MtuTooSmall("KC761", 185, 23),
            app.fieldtick.session.LinkProblem.PermissionDenied(app.fieldtick.model.TransportKind.USB, "denied"),
            app.fieldtick.session.LinkProblem.UnlockRequired("locked"),
            app.fieldtick.session.LinkProblem.Detached("unplugged"),
            app.fieldtick.session.LinkProblem.NetworkUnavailable,
        )
        val texts = problems.map { linkProblemText(FakeText, it) }
        assertThat(texts.all { it.isNotBlank() }).isTrue()
        assertThat(texts.toSet()).hasSize(5)
    }
}
