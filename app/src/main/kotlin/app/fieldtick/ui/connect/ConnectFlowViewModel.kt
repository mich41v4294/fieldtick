package app.fieldtick.ui.connect

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.audiopulse.android.AudioInputSettings
import app.fieldtick.ble.FoundDevice
import app.fieldtick.detector.DEFAULT_DRIVER
import app.fieldtick.detector.DetectorConfigStore
import app.fieldtick.detector.linegeiger.LineGeigerConfigRepository
import app.fieldtick.detector.linegeiger.LineGeigerDriver
import app.fieldtick.detector.linegeiger.SavedLineGeigerConfig
import app.fieldtick.engine.SurveyCommands
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.LinkState
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.session.LinkProblem
import app.fieldtick.session.Target
import app.fieldtick.settings.ScanUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the multi-transport "Connect a detector" sheet shows. */
data class ConnectUiState(
    val selectedTab: ConnectTab = ConnectTab.BLUETOOTH,
    /** The remembered detector (one-tap reconnect); null = none. */
    val remembered: Target.Ble? = null,
    /** RSSI of [remembered] when the current scan saw it. */
    val rememberedRssi: Int? = null,
    val running: Boolean = false,
    val runningTarget: Target? = null,
    val link: LinkState = LinkState.DISCONNECTED,
    /** Active WP-0 link problem surfaced as a banner (all 5 states). */
    val linkProblem: LinkProblem? = null,
    /** Scan results without [remembered] (it has its own card). */
    val scan: ScanUiState = ScanUiState(),
    /** A scan ran (or runs) since the sheet opened: distinguishes "nothing found" from "not searched yet". */
    val searched: Boolean = false,
    val showSimulator: Boolean = false,
    /** Developer mode: other drivers' simulators (driver id → label). */
    val driverSimulators: List<Pair<String, String>> = emptyList(),
    // ---- Classic BT SPP ----
    val sppSupported: Boolean = true,
    val sppDevices: List<SppEndpointItem> = emptyList(),
    val lineGeigerProfiles: List<SavedLineGeigerConfig> = emptyList(),
    val manualBleAddress: String = "",
    val lineGeigerBleLinks: List<Pair<String, String>> = emptyList(),
    // ---- USB ----
    val usbDevices: List<UsbEndpointItem> = emptyList(),
    val usbDeviceLocked: Boolean = false,
    val pendingUsbDisambiguation: UsbEndpointItem? = null,
    val usbDisambiguationChoices: List<UsbDisambiguationChoice> = DEFAULT_USB_DISAMBIGUATION_CHOICES,
    // ---- Network / LAN ----
    val networkPickerAvailable: Boolean = false,
    val networkPermissionGranted: Boolean = true,
    val networkScanning: Boolean = false,
    val networkDevices: List<LanEndpointItem> = emptyList(),
    val networkDrivers: List<LanDriverChoice> = emptyList(),
    val manualHost: String = "",
    val manualPort: String = LanProtocol.TCP.defaultPort.toString(),
    val manualProtocol: LanProtocol = LanProtocol.TCP,
    val manualDriverId: String? = null,
    val manualError: Boolean = false,
    // ---- Audio input (WP-G) ----
    val audioDevices: List<AudioEndpointItem> = emptyList(),
    val audioConfig: AudioInputSettings? = null,
    /** Transient status message (e.g. transport not active yet, failed attempt). */
    val noticeMessage: String? = null,
) {
    fun isCurrent(t: Target): Boolean = running && runningTarget == t
}

internal fun mapConnectUiState(
    s: SurveyState,
    saved: Target?,
    scan: ScanUiState,
    prefs: UiPrefs,
    searched: Boolean,
    driverSimulators: List<Pair<String, String>> = emptyList(),
    extras: ConnectExtras = ConnectExtras(),
): ConnectUiState {
    val remembered = saved as? Target.Ble
    val seen = remembered?.let { r -> scan.devices.firstOrNull { it.address.equals(r.address, ignoreCase = true) } }
    return ConnectUiState(
        selectedTab = extras.selectedTab,
        remembered = remembered,
        rememberedRssi = seen?.rssiDbm,
        running = s.isRunning,
        runningTarget = s.target.takeIf { s.isRunning },
        link = if (s.isRunning) s.link.state else LinkState.DISCONNECTED,
        linkProblem = s.link.problem.takeIf { s.isRunning },
        scan = scan.copy(devices = scan.devices.filterNot { it.address.equals(remembered?.address, ignoreCase = true) }),
        searched = searched,
        showSimulator = prefs.simulatorEnabled || prefs.developerMode || (s.isRunning && s.target == Target.Simulator),
        driverSimulators = if (prefs.developerMode) driverSimulators.filter { it.first != Target.SIMULATOR_DRIVER } else emptyList(),
        sppSupported = extras.sppSupported,
        sppDevices = extras.sppDevices,
        lineGeigerProfiles = extras.lineGeigerProfiles,
        manualBleAddress = extras.manualBleAddress,
        lineGeigerBleLinks = extras.lineGeigerBleLinks,
        usbDevices = extras.usbDevices,
        usbDeviceLocked = extras.usbDeviceLocked,
        pendingUsbDisambiguation = extras.pendingUsbDisambiguation,
        usbDisambiguationChoices = extras.usbDisambiguationChoices,
        networkPickerAvailable = extras.networkPickerAvailable,
        networkPermissionGranted = extras.networkPermissionGranted,
        networkScanning = extras.networkScanning,
        networkDevices = extras.networkDevices,
        networkDrivers = extras.networkDrivers,
        manualHost = extras.manualHost,
        manualPort = extras.manualPort,
        manualProtocol = extras.manualProtocol,
        manualDriverId = extras.manualDriverId,
        manualError = extras.manualError,
        audioDevices = extras.audioDevices,
        audioConfig = extras.audioConfig,
        noticeMessage = extras.noticeMessage,
    )
}

internal data class ConnectExtras(
    val selectedTab: ConnectTab = ConnectTab.BLUETOOTH,
    val sppSupported: Boolean = true,
    val sppDevices: List<SppEndpointItem> = emptyList(),
    val lineGeigerProfiles: List<SavedLineGeigerConfig> = emptyList(),
    val manualBleAddress: String = "",
    val lineGeigerBleLinks: List<Pair<String, String>> = emptyList(),
    val usbDevices: List<UsbEndpointItem> = emptyList(),
    val usbDeviceLocked: Boolean = false,
    val pendingUsbDisambiguation: UsbEndpointItem? = null,
    val usbDisambiguationChoices: List<UsbDisambiguationChoice> = DEFAULT_USB_DISAMBIGUATION_CHOICES,
    val networkPickerAvailable: Boolean = false,
    val networkPermissionGranted: Boolean = true,
    val networkScanning: Boolean = false,
    val networkDevices: List<LanEndpointItem> = emptyList(),
    val networkDrivers: List<LanDriverChoice> = emptyList(),
    val manualHost: String = "",
    val manualPort: String = LanProtocol.TCP.defaultPort.toString(),
    val manualProtocol: LanProtocol = LanProtocol.TCP,
    val manualDriverId: String? = null,
    val manualError: Boolean = false,
    val audioDevices: List<AudioEndpointItem> = emptyList(),
    val audioConfig: AudioInputSettings? = null,
    val noticeMessage: String? = null,
)

/** State and actions of the multi-transport connect sheet. Dialogs (permissions, CDM, battery) live in [ConnectFlowHost]. */
class ConnectFlowViewModel(
    survey: StateFlow<SurveyState>,
    private val commands: SurveyCommands,
    prefs: Flow<UiPrefs>,
    private val memory: DetectorMemory,
    private val text: TextResolver,
    /** Built-in simulators (driver id → label). */
    private val driverSimulators: List<Pair<String, String>> = emptyList(),
    scanSource: () -> Flow<FoundDevice> = commands::scan,
    private val sppSource: SppDiscoverySource = EmptySppDiscoverySource,
    private val usbSource: UsbDiscoverySource = EmptyUsbDiscoverySource,
    private val networkSource: NetworkDiscoverySource = EmptyNetworkDiscoverySource,
    private val audioSource: AudioDiscoverySource = EmptyAudioDiscoverySource,
    private val connector: MultiTransportConnector = DefaultMultiTransportConnector,
    private val usbChoices: List<UsbDisambiguationChoice> = DEFAULT_USB_DISAMBIGUATION_CHOICES,
    private val networkDriverChoices: List<LanDriverChoice> = emptyList(),
    private val lineGeigerBleLinks: List<Pair<String, String>> = emptyList(),
    private val configStore: (suspend () -> DetectorConfigStore)? = null,
    private val lineGeigerConfigRepository: LineGeigerConfigRepository? = null,
) : ViewModel() {
    val scan = ScanController(scanSource, viewModelScope, describeError = { scanErrorText(text, it) })
    private val saved = MutableStateFlow<Target?>(null)
    private val searched = MutableStateFlow(false)
    private val extras = MutableStateFlow(
        ConnectExtras(
            sppSupported = sppSource.supported,
            lineGeigerBleLinks = lineGeigerBleLinks,
            usbDisambiguationChoices = usbChoices,
            networkPickerAvailable = networkSource.pickerAvailable,
            networkDrivers = networkDriverChoices,
            manualDriverId = networkDriverChoices.firstOrNull { LanProtocol.TCP in it.protocols }?.driverId,
        ),
    )

    val state: StateFlow<ConnectUiState> = combine(survey, saved, scan.state, prefs, searched, extras) { arr ->
        @Suppress("UNCHECKED_CAST")
        mapConnectUiState(
            s = arr[0] as SurveyState,
            saved = arr[1] as Target?,
            scan = arr[2] as ScanUiState,
            prefs = arr[3] as UiPrefs,
            searched = arr[4] as Boolean,
            driverSimulators = driverSimulators,
            extras = arr[5] as ConnectExtras,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ConnectUiState())

    init {
        viewModelScope.launch {
            sppSource.devices.collect { list -> extras.update { it.copy(sppDevices = list) } }
        }
        viewModelScope.launch {
            usbSource.devices.collect { list -> extras.update { it.copy(usbDevices = list) } }
        }
        viewModelScope.launch {
            usbSource.deviceLocked.collect { locked -> extras.update { it.copy(usbDeviceLocked = locked) } }
        }
        viewModelScope.launch {
            networkSource.devices.collect { list -> extras.update { it.copy(networkDevices = list) } }
        }
        viewModelScope.launch {
            networkSource.scanning.collect { active -> extras.update { it.copy(networkScanning = active) } }
        }
        viewModelScope.launch {
            networkSource.permissionGranted.collect { ok -> extras.update { it.copy(networkPermissionGranted = ok) } }
        }
        viewModelScope.launch {
            audioSource.devices.collect { list -> extras.update { it.copy(audioDevices = list) } }
        }
        lineGeigerConfigRepository?.let { repository ->
            viewModelScope.launch {
                repository.observeAll().collect { profiles ->
                    extras.update { it.copy(lineGeigerProfiles = profiles) }
                }
            }
        }
    }

    /** The sheet opened: reload remembered detector and passive device lists without requesting any permissions. */
    fun onOpen() {
        searched.value = false
        scan.setConnecting(null)
        scan.clearError()
        extras.update { it.copy(pendingUsbDisambiguation = null, noticeMessage = null, manualError = false) }
        viewModelScope.launch { saved.value = memory.savedTarget() }
        sppSource.refresh()
        usbSource.refresh()
        networkSource.refreshPermission()
        reloadAudioConfig()
    }

    fun reloadAudioConfig() {
        val storeFn = configStore ?: return
        viewModelScope.launch {
            val savedCfg = withContext(Dispatchers.IO) {
                runCatchingCancellable { storeFn().get(AudioConfigCodec.DEFAULT_CONFIG_ID) }.getOrNull()
            }?.let(AudioConfigCodec::fromCustomConfig)
            extras.update { it.copy(audioConfig = savedCfg) }
        }
    }

    fun onClose() {
        scan.stop()
        scan.setConnecting(null)
        networkSource.stopDiscovery()
        extras.update { it.copy(pendingUsbDisambiguation = null) }
    }

    fun selectTab(tab: ConnectTab) {
        if (tab != ConnectTab.BLUETOOTH) scan.stop()
        if (tab != ConnectTab.NETWORK) networkSource.stopDiscovery()
        extras.update { it.copy(selectedTab = tab, noticeMessage = null) }
        when (tab) {
            ConnectTab.BLUETOOTH -> sppSource.refresh()
            ConnectTab.USB -> usbSource.refresh()
            ConnectTab.NETWORK -> networkSource.refreshPermission()
            ConnectTab.AUDIO -> reloadAudioConfig()
            ConnectTab.SIMULATOR -> Unit
        }
    }

    fun startScan() {
        searched.value = true
        scan.start()
        sppSource.refresh()
    }

    fun stopScan() = scan.stop()

    fun prepareConnect(address: String): Target.Ble {
        scan.stop()
        scan.setConnecting(address)
        return Target.Ble(address, scan.nameOf(address) ?: address, scan.driverOf(address) ?: DEFAULT_DRIVER)
    }

    fun cancelConnect() = scan.setConnecting(null)

    fun connect(target: Target) {
        scan.stop()
        networkSource.stopDiscovery()
        try {
            commands.start(target)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // e.g. ForegroundServiceStartNotAllowedException when the app is not in the foreground.
            scan.setConnecting(null)
            extras.update { it.copy(noticeMessage = text.get(app.fieldtick.R.string.ft_setup_survey_start_failed)) }
            return
        }
        saved.value = target
        scan.setConnecting(null)
        extras.update { it.copy(noticeMessage = null, pendingUsbDisambiguation = null) }
    }

    fun clearNotice() = extras.update { it.copy(noticeMessage = null) }

    // ---- Classic BT SPP ----

    fun connectSpp(item: SppEndpointItem) {
        handleResult(connector.connectSpp(item))
    }

    fun updateManualBleAddress(address: String) = extras.update { it.copy(manualBleAddress = address) }

    /** Explicitly connects a saved text-line profile over one of its BLE GATT profiles. */
    fun connectLineGeigerBle(address: String, profile: SavedLineGeigerConfig, bleProfileName: String) {
        val cleanAddress = address.trim()
        if (cleanAddress.isEmpty()) {
            extras.update { it.copy(noticeMessage = "Enter a BLE MAC address") }
            return
        }
        connect(
            Target.Ble(
                address = cleanAddress,
                name = profile.displayName,
                driverId = LineGeigerDriver.ID,
                configId = profile.id,
                configJson = profile.config.encodeConfigJson(),
                configDisplayName = profile.displayName,
                bleProfileName = bleProfileName,
            ),
        )
    }

    // ---- USB ----

    fun onUsbDeviceClick(item: UsbEndpointItem) {
        if (extras.value.usbDeviceLocked) return
        if (!item.permissionGranted) {
            usbSource.requestPermission(item.deviceId)
        }
        if (item.isAmbiguous || item.matchedDriverId == null) {
            extras.update { it.copy(pendingUsbDisambiguation = item) }
        } else {
            handleResult(connector.connectUsb(item, item.matchedDriverId))
        }
    }

    fun onUsbDisambiguationPick(driverId: String) {
        val item = extras.value.pendingUsbDisambiguation ?: return
        extras.update { it.copy(pendingUsbDisambiguation = null) }
        handleResult(connector.connectUsb(item, driverId))
    }

    fun dismissUsbDisambiguation() {
        extras.update { it.copy(pendingUsbDisambiguation = null) }
    }

    // ---- Network ----

    fun startNetworkDiscovery() {
        networkSource.refreshPermission()
        networkSource.startDiscovery()
    }

    fun stopNetworkDiscovery() = networkSource.stopDiscovery()

    fun refreshNetworkPermission() = networkSource.refreshPermission()

    fun updateManualHost(host: String) = extras.update { it.copy(manualHost = host, manualError = false) }

    fun updateManualPort(port: String) = extras.update { it.copy(manualPort = port, manualError = false) }

    fun updateManualProtocol(protocol: LanProtocol) = extras.update {
        val oldDefault = it.manualProtocol.defaultPort.toString()
        val nextPort = if (it.manualPort.isBlank() || it.manualPort == oldDefault) protocol.defaultPort.toString() else it.manualPort
        val driver = it.networkDrivers.firstOrNull { choice -> protocol in choice.protocols }?.driverId
        it.copy(manualProtocol = protocol, manualPort = nextPort, manualDriverId = driver ?: it.manualDriverId, manualError = false)
    }

    fun updateManualDriver(driverId: String) = extras.update { it.copy(manualDriverId = driverId, manualError = false) }

    fun connectNetworkDevice(item: LanEndpointItem) {
        handleResult(connector.connectLan(item))
    }

    fun submitManualNetwork() {
        val cur = extras.value
        val item = validateLanManualEntry(cur.manualHost, cur.manualPort, cur.manualProtocol, cur.manualDriverId)
        if (item == null) {
            extras.update { it.copy(manualError = true) }
            return
        }
        handleResult(connector.connectLan(item))
    }

    // ---- Audio input (WP-G) ----

    fun targetForAudio(item: AudioEndpointItem): Target.Audio = Target.Audio(
        inputId = item.id,
        inputKey = item.key,
        inputName = item.name,
        configId = AudioConfigCodec.DEFAULT_CONFIG_ID,
        label = extras.value.audioConfig?.label.orEmpty(),
    )

    private fun handleResult(result: ConnectAttemptResult) {
        when (result) {
            ConnectAttemptResult.Started -> extras.update { it.copy(noticeMessage = null) }
            ConnectAttemptResult.Unavailable -> extras.update {
                it.copy(noticeMessage = text.get(app.fieldtick.R.string.ft_connect_transport_unavailable))
            }
            is ConnectAttemptResult.Failed -> extras.update {
                it.copy(noticeMessage = text.get(app.fieldtick.R.string.ft_setup_survey_start_failed))
            }
        }
    }

    override fun onCleared() {
        scan.stop()
        networkSource.stopDiscovery()
    }

    companion object {
        fun factory(app: FieldTickApp): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val g = app.graph
                ConnectFlowViewModel(
                    survey = g.state,
                    commands = g.commands,
                    prefs = g.uiPrefs.prefs,
                    memory = AppDetectorMemory(app),
                    text = TextResolver.of(app.resources),
                    driverSimulators = g.drivers.simulators.map { it.id to it.displayName },
                    // Discovery, connectors and manual driver lists all use the *visible* registry:
                    // experimental drivers (KC761, ScintiCore, Open Gamma, Shproto, …) stay behind
                    // the developer-mode gate on every transport, not only in BLE scans.
                    sppSource = AndroidSppDiscoverySource(app) { g.visibleDrivers() },
                    usbSource = AndroidUsbDiscoverySource(app) { g.visibleDrivers() },
                    networkSource = DefaultNetworkDiscoverySource(app, drivers = { g.visibleDrivers() }),
                    audioSource = AndroidAudioDiscoverySource(g.audioInputDevices),
                    connector = AndroidMultiTransportConnector(g.commands) { g.visibleDrivers() },
                    usbChoices = usbDisambiguationChoices(g.visibleDrivers()),
                    networkDriverChoices = lanDriverChoices(g.visibleDrivers()),
                    lineGeigerBleLinks = LineGeigerDriver().links
                        .filterIsInstance<app.fieldtick.detector.LinkProfile.BleGatt>()
                        .map { it.name to it.gatt.name },
                    configStore = { g.dataAsync().detectorConfigs },
                    lineGeigerConfigRepository = LineGeigerConfigRepository(g.data.detectorConfigs),
                )
            }
        }
    }
}
