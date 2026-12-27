package app.fieldtick.ui.connect

import app.fieldtick.AppGraph
import app.fieldtick.detector.DiscoveredEndpoint
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.UsbId
import app.fieldtick.detector.hasUsbLink
import app.fieldtick.engine.SurveyState
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.session.Target
import app.fieldtick.settings.ScanUiState
import app.fieldtick.ui.device.FakeMemory
import app.fieldtick.ui.device.FakeSurveyCommands
import app.fieldtick.ui.device.FakeText
import app.fieldtick.ui.detectoradd.DetectorGuideTargetFactory
import app.fieldtick.ui.detectoradd.DetectorGuideTransport
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * Wiring audit of the multi-transport "Connect a detector" sheet: every registered driver declares
 * valid link profiles, every transport family offered by the menu maps back to a real driver link,
 * and each entry point (USB disambiguation, LAN manual/discovery, SPP, simulator tab) offers only
 * drivers that actually support that transport. Negative cases included: BLE-only drivers are never
 * USB-capable, simulators are never scannable/connectable as hardware, and experimental drivers stay
 * behind the developer-mode gate on *every* transport (not just BLE scans).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ConnectTransportWiringTest {

    private val main = UnconfinedTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(main)
    @After fun tearDown() = Dispatchers.resetMain()

    private val all: DriverRegistry = DriverRegistry(AppGraph.DRIVERS())

    /** The registry the app shows outside developer mode ([app.fieldtick.AppGraph.visibleDrivers]). */
    private val user: DriverRegistry = all.withoutExperimental()

    private fun usbItem(
        vid: Int = 0x1A86,
        pid: Int = 0x7523,
        matchedDriverId: String? = null,
    ) = UsbEndpointItem(
        deviceId = "/dev/bus/usb/001/005",
        vendorId = vid,
        productId = pid,
        interfaceClasses = setOf(UsbId.CLASS_VENDOR),
        matchedDriverId = matchedDriverId,
        isAmbiguous = UsbId.isAmbiguous(vid, pid),
        permissionGranted = true,
    )

    // -------------------------------------------------------------------------------------------------
    // Driver registry ↔ link profiles
    // -------------------------------------------------------------------------------------------------

    @Test
    fun everyRegisteredDriverDeclaresUniqueIdsAndValidLinkProfiles() {
        val drivers = AppGraph.DRIVERS()
        assertThat(drivers.map { it.id }.toSet()).hasSize(drivers.size)
        for (d in drivers) {
            assertThat(d.links).isNotEmpty() // ${d.id}: a driver must declare at least one link
            for (link in d.links) {
                assertThat(link.validate()).isEmpty() // ${d.id} / ${link.name}
            }
        }
    }

    @Test
    fun everyLinkTypeMapsToAConnectTransportFamily() {
        // The sealed LinkProfile set is exhaustive here at compile time: a new link type without a
        // mapping fails the build, and a driver whose link has no transport family is a wiring bug.
        for (d in AppGraph.DRIVERS()) {
            val transports = DetectorGuideTargetFactory.transportsFor(d)
            assertThat(transports).isNotEmpty() // ${d.id}
            if (d.isSimulator) {
                assertThat(transports).containsExactly(DetectorGuideTransport.SIMULATOR) // ${d.id}
                continue
            }
            for (link in d.links) {
                val expected = when (link) {
                    is LinkProfile.BleGatt -> DetectorGuideTransport.BLE
                    is LinkProfile.BtSpp -> DetectorGuideTransport.SPP
                    is LinkProfile.UsbSerial, is LinkProfile.UsbBulk -> DetectorGuideTransport.USB
                    is LinkProfile.Tcp, is LinkProfile.HttpPoll -> DetectorGuideTransport.LAN
                    is LinkProfile.AudioInput -> DetectorGuideTransport.AUDIO
                }
                assertThat(transports).contains(expected) // ${d.id} / ${link.name}
            }
        }
    }

    // -------------------------------------------------------------------------------------------------
    // USB: disambiguation choices and the connector never make BLE-only drivers USB-capable
    // -------------------------------------------------------------------------------------------------

    @Test
    fun usbChoicesContainExactlyTheRegisteredUsbDrivers() {
        fun usbDrivers(r: DriverRegistry) = r.scannable.filter { it.hasUsbLink }.map { it.id }.toSet()
        assertThat(usbDisambiguationChoices(all).map { it.driverId }.toSet()).isEqualTo(usbDrivers(all))
        assertThat(usbDisambiguationChoices(user).map { it.driverId }.toSet()).isEqualTo(usbDrivers(user))
        // Simulators and BLE-only drivers are never offered; experimental USB drivers only in developer mode.
        val allIds = usbDisambiguationChoices(all).map { it.driverId }
        assertThat(allIds).containsNoneOf("simulator", "scinticore-sim", "raysid", "bgeigie")
        assertThat(allIds).containsAtLeast("radpro", "gqgmc", "line-geiger", "radiacode", "scinticore", "opengamma", "shproto")
        val userIds = usbDisambiguationChoices(user).map { it.driverId }
        assertThat(userIds).containsNoneOf("opengamma", "shproto")
        assertThat(userIds).contains("scinticore") // stable since the firmware verification
    }

    @Test
    fun connectorRefusesUsbTargetsForBleOnlySimulatorOrUnknownDrivers() {
        val commands = FakeSurveyCommands()
        val connector = AndroidMultiTransportConnector(commands) { all }
        val item = usbItem()

        // BLE-only driver, simulator drivers, unknown ids and "no driver at all" are all refused.
        assertThat(connector.connectUsb(item, "bgeigie")).isEqualTo(ConnectAttemptResult.Unavailable)
        assertThat(connector.connectUsb(item, "atom")).isEqualTo(ConnectAttemptResult.Unavailable)
        assertThat(connector.connectUsb(item, "simulator")).isEqualTo(ConnectAttemptResult.Unavailable)
        assertThat(connector.connectUsb(item, "scinticore-sim")).isEqualTo(ConnectAttemptResult.Unavailable)
        assertThat(connector.connectUsb(item, "no-such-driver")).isEqualTo(ConnectAttemptResult.Unavailable)
        assertThat(connector.connectUsb(item, null)).isEqualTo(ConnectAttemptResult.Unavailable)
        // A stale matched id pointing at a BLE-only driver is refused too.
        assertThat(connector.connectUsb(usbItem(matchedDriverId = "bgeigie"), null)).isEqualTo(ConnectAttemptResult.Unavailable)
        assertThat(commands.saved).isNull()
        assertThat(commands.calls.filter { it.startsWith("start:") }).isEmpty()

        // A real USB-capable driver starts a Target.Usb session with that driver.
        assertThat(connector.connectUsb(item, "gqgmc")).isEqualTo(ConnectAttemptResult.Started)
        assertThat(commands.saved).isEqualTo(Target.Usb(item.deviceId, item.displayName, item.vendorId, item.productId, "gqgmc"))

        // The matched driver from discovery is used when no explicit choice was made.
        val bulk = usbItem(vid = 0x0483, pid = 0xF123, matchedDriverId = "radiacode")
        assertThat(connector.connectUsb(bulk, null)).isEqualTo(ConnectAttemptResult.Started)
        assertThat((commands.saved as Target.Usb).driverId).isEqualTo("radiacode")
    }

    @Test
    fun connectorRefusesExperimentalUsbDriversOutsideDeveloperMode() {
        val commands = FakeSurveyCommands()
        val gated = AndroidMultiTransportConnector(commands) { user }
        // OpenGamma/Shproto are experimental: with "Experimental detectors" off their driver ids are not
        // offered, and the connector refuses them even if a stale id reaches it.
        assertThat(gated.connectUsb(usbItem(), "opengamma")).isEqualTo(ConnectAttemptResult.Unavailable)
        assertThat(gated.connectUsb(usbItem(), "shproto")).isEqualTo(ConnectAttemptResult.Unavailable)
        assertThat(commands.saved).isNull()
        // Non-experimental USB drivers still work through the same gated registry.
        assertThat(gated.connectUsb(usbItem(), "radpro")).isEqualTo(ConnectAttemptResult.Started)
        assertThat(gated.connectUsb(usbItem(), "scinticore")).isEqualTo(ConnectAttemptResult.Started)
    }

    // -------------------------------------------------------------------------------------------------
    // LAN: manual driver choices, discovery fallback and the experimental KC761 TCP gate
    // -------------------------------------------------------------------------------------------------

    @Test
    fun lanChoicesGateTheExperimentalKc761TcpDriver() {
        val allLan = lanDriverChoices(all)
        val userLan = lanDriverChoices(user)
        // KC761 (TCP, experimental) is offered in developer mode only.
        assertThat(allLan.first { it.driverId == "kc761" }.protocols).containsExactly(LanProtocol.TCP)
        assertThat(userLan.map { it.driverId }).doesNotContain("kc761")
        // The HTTP_POLL drivers are available in both modes.
        assertThat(userLan.map { it.driverId }).containsAtLeast("uradmonitor", "json-http")
        for (choice in userLan) assertThat(choice.protocols).contains(LanProtocol.HTTP_POLL)
    }

    @Test
    fun connectorLanFallbackNeverPicksAnExperimentalOrUnsupportedDriver() {
        val tcp = LanEndpointItem(host = "192.0.2.5", port = 7601, name = "192.0.2.5", protocol = LanProtocol.TCP)

        // Outside developer mode no non-experimental driver speaks raw TCP: the manual entry is
        // refused with a clear "unavailable" result instead of silently connecting as KC761.
        val gatedCommands = FakeSurveyCommands()
        val gated = AndroidMultiTransportConnector(gatedCommands) { user }
        assertThat(gated.connectLan(tcp)).isEqualTo(ConnectAttemptResult.Unavailable)
        assertThat(gatedCommands.saved).isNull()

        // In developer mode the same entry resolves to KC761 (the only TCP driver).
        val devCommands = FakeSurveyCommands()
        val dev = AndroidMultiTransportConnector(devCommands) { all }
        assertThat(dev.connectLan(tcp)).isEqualTo(ConnectAttemptResult.Started)
        assertThat((devCommands.saved as Target.Lan).driverId).isEqualTo("kc761")

        // An HTTP entry without an explicit driver falls back to a non-experimental HTTP driver
        // and builds the poll URL from its link profile.
        val http = LanEndpointItem(host = "192.0.2.9", port = 80, name = "192.0.2.9", protocol = LanProtocol.HTTP_POLL)
        assertThat(gated.connectLan(http)).isEqualTo(ConnectAttemptResult.Started)
        val lanTarget = gatedCommands.saved as Target.Lan
        assertThat(listOf("uradmonitor", "json-http")).contains(lanTarget.driverId)
        assertThat(lanTarget.url).isEqualTo("http://192.0.2.9/j")
    }

    @Test
    fun discoveredLanEndpointsOnlyMatchDriversWithALanLink() {
        // NSD matching is driven by each driver's nsdMatcher/link service types; a BLE-only or
        // USB-only driver can never claim a LAN endpoint.
        val endpoint = DiscoveredEndpoint.Lan(host = "192.0.2.20", port = 80, serviceType = "_http._tcp", serviceName = "uradmonitor-lab")
        val match = all.match(endpoint)
        assertThat(match).isNotNull()
        assertThat(match!!.driver.links.any { it is LinkProfile.HttpPoll || it is LinkProfile.Tcp }).isTrue()
        assertThat(match.driver.id).isEqualTo("uradmonitor")
        // A raw TCP host:port with no service type matches nothing by itself.
        assertThat(all.match(DiscoveredEndpoint.Lan(host = "192.0.2.5", port = 7601))).isNull()
    }

    // -------------------------------------------------------------------------------------------------
    // Classic Bluetooth SPP
    // -------------------------------------------------------------------------------------------------

    @Test
    fun sppTransportIsWiredToTheTextLineDriverOnly() {
        val sppDrivers = all.drivers.filter { d -> d.links.any { it is LinkProfile.BtSpp } }
        assertThat(sppDrivers.map { it.id }).containsExactly("line-geiger")

        val commands = FakeSurveyCommands()
        val connector = AndroidMultiTransportConnector(commands) { all }
        val item = SppEndpointItem(address = "11:22:33:44:55:66", name = "MyGeiger", bonded = true)
        assertThat(connector.connectSpp(item)).isEqualTo(ConnectAttemptResult.Started)
        val target = commands.saved as Target.Spp
        assertThat(target.driverId).isEqualTo("line-geiger")
        assertThat(target.address).isEqualTo("11:22:33:44:55:66")
        assertThat(target.name).isEqualTo("MyGeiger")
    }

    // -------------------------------------------------------------------------------------------------
    // Simulator tab gating
    // -------------------------------------------------------------------------------------------------

    @Test
    fun driverSimulatorsStayBehindDeveloperModeWhileTheDemoSimulatorFollowsItsOwnPref() {
        val sims = listOf("simulator" to "RadiaCode simulator", "scinticore-sim" to "ScintiCore simulator")

        // simulatorEnabled only unlocks the built-in demo simulator, never other drivers' simulators.
        val demo = mapConnectUiState(SurveyState(), null, ScanUiState(), UiPrefs(simulatorEnabled = true), true, driverSimulators = sims)
        assertThat(demo.showSimulator).isTrue()
        assertThat(demo.driverSimulators).isEmpty()

        // Developer mode offers the other drivers' simulators; the built-in one has its own row.
        val dev = mapConnectUiState(SurveyState(), null, ScanUiState(), UiPrefs(developerMode = true), true, driverSimulators = sims)
        assertThat(dev.driverSimulators.map { it.first }).containsExactly("scinticore-sim")

        // Neither pref: the simulator tab stays disabled.
        val plain = mapConnectUiState(SurveyState(), null, ScanUiState(), UiPrefs(), true, driverSimulators = sims)
        assertThat(plain.showSimulator).isFalse()
        assertThat(plain.driverSimulators).isEmpty()
    }

    @Test
    fun simulatorTargetsResolveToTheRightDriver() {
        assertThat(Target.simulatorFor(Target.SIMULATOR_DRIVER)).isEqualTo(Target.Simulator)
        assertThat(Target.simulatorFor("scinticore-sim")).isEqualTo(Target.DriverSimulator("scinticore-sim"))
        // Both simulator drivers are registered but never scannable.
        assertThat(all.scannable.map { it.id }).containsNoneOf("simulator", "scinticore-sim")
        assertThat(all.simulators.map { it.id }).containsExactly("simulator", "scinticore-sim")
    }

    // -------------------------------------------------------------------------------------------------
    // Connect sheet view model: manual network entry respects the gating end to end
    // -------------------------------------------------------------------------------------------------

    @Test fun viewModelManualNetworkEntryRespectsExperimentalGating() = runTest(main) {
        val commands = FakeSurveyCommands()
        val vm = ConnectFlowViewModel(
            survey = MutableStateFlow(SurveyState()),
            commands = commands,
            prefs = MutableStateFlow(UiPrefs()),
            memory = FakeMemory(null),
            text = FakeText,
            connector = AndroidMultiTransportConnector(commands) { user },
            networkDriverChoices = lanDriverChoices(user),
        )
        backgroundScope.launch { vm.state.collect { } }
        vm.selectTab(ConnectTab.NETWORK)
        runCurrent()
        assertThat(vm.state.value.networkDrivers.map { it.driverId }).doesNotContain("kc761")

        // Raw TCP: the only TCP driver is experimental → nothing starts, a clear notice is shown.
        vm.updateManualHost("192.0.2.5")
        vm.updateManualProtocol(LanProtocol.TCP)
        vm.updateManualPort("7601")
        vm.submitManualNetwork()
        runCurrent()
        assertThat(commands.saved).isNull()
        assertThat(vm.state.value.noticeMessage)
            .isEqualTo(FakeText.get(app.fieldtick.R.string.ft_connect_transport_unavailable))

        // HTTP polling: the manual entry connects through a non-experimental driver with its poll URL.
        vm.clearNotice()
        vm.updateManualProtocol(LanProtocol.HTTP_POLL)
        vm.updateManualPort("")
        vm.submitManualNetwork()
        runCurrent()
        val target = commands.saved as Target.Lan
        assertThat(target.host).isEqualTo("192.0.2.5")
        assertThat(target.port).isEqualTo(80)
        assertThat(listOf("uradmonitor", "json-http")).contains(target.driverId)
        assertThat(target.url).isEqualTo("http://192.0.2.5/j")
        vm.onClose()
    }
}