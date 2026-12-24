package app.fieldtick.ui.connect

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.ble.BondedSppDevice
import app.fieldtick.ble.FoundDevice
import app.fieldtick.ble.SppDiscovery
import app.fieldtick.detector.linegeiger.LineGeigerConfigRepository
import app.fieldtick.detector.linegeiger.SavedLineGeigerConfig
import app.fieldtick.engine.SurveyCommands
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.LinkState
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.session.Target
import app.fieldtick.settings.ScanUiState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the "Connect a detector" sheet shows. */
data class ConnectUiState(
    /** The remembered detector (one-tap reconnect); null = none. */
    val remembered: Target.Ble? = null,
    /** RSSI of [remembered] when the current scan saw it. */
    val rememberedRssi: Int? = null,
    val running: Boolean = false,
    val runningTarget: Target? = null,
    val link: LinkState = LinkState.DISCONNECTED,
    /** Scan results without [remembered] (it has its own card). */
    val scan: ScanUiState = ScanUiState(),
    /** A scan ran (or runs) since the sheet opened: distinguishes "nothing found" from "not searched yet". */
    val searched: Boolean = false,
    val showSimulator: Boolean = false,
    /** Developer mode: other drivers' simulators (driver id → label). */
    val driverSimulators: List<Pair<String, String>> = emptyList(),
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
): ConnectUiState {
    val remembered = saved as? Target.Ble
    val seen = remembered?.let { r -> scan.devices.firstOrNull { it.address.equals(r.address, ignoreCase = true) } }
    return ConnectUiState(
        remembered = remembered,
        rememberedRssi = seen?.rssiDbm,
        running = s.isRunning,
        runningTarget = s.target.takeIf { s.isRunning },
        link = if (s.isRunning) s.link.state else LinkState.DISCONNECTED,
        scan = scan.copy(devices = scan.devices.filterNot { it.address.equals(remembered?.address, ignoreCase = true) }),
        searched = searched,
        showSimulator = prefs.simulatorEnabled || prefs.developerMode || (s.isRunning && s.target == Target.Simulator),
        driverSimulators = if (prefs.developerMode) driverSimulators.filter { it.first != Target.SIMULATOR_DRIVER } else emptyList(),
    )
}

/** State and actions of the connect sheet. Dialogs (permissions, CDM, battery) are launched by [ConnectFlowHost]. */
class ConnectFlowViewModel(
    survey: StateFlow<SurveyState>,
    private val commands: SurveyCommands,
    prefs: Flow<UiPrefs>,
    private val memory: DetectorMemory,
    text: TextResolver,
    /** Built-in simulators (driver id → label). */
    private val driverSimulators: List<Pair<String, String>> = emptyList(),
    private val sppDeviceSource: () -> List<BondedSppDevice> = { emptyList() },
    private val lineGeigerConfigRepository: LineGeigerConfigRepository? = null,
    scanSource: () -> Flow<FoundDevice> = commands::scan,
) : ViewModel() {
    val scan = ScanController(scanSource, viewModelScope, describeError = { scanErrorText(text, it) })
    private val saved = MutableStateFlow<Target?>(null)
    private val searched = MutableStateFlow(false)
    private val _sppDevices = MutableStateFlow<List<BondedSppDevice>>(emptyList())
    private val _lineGeigerProfiles = MutableStateFlow<List<SavedLineGeigerConfig>>(emptyList())

    val sppDevices: StateFlow<List<BondedSppDevice>> = _sppDevices.asStateFlow()
    val lineGeigerProfiles: StateFlow<List<SavedLineGeigerConfig>> = _lineGeigerProfiles.asStateFlow()

    val state: StateFlow<ConnectUiState> = combine(survey, saved, scan.state, prefs, searched) { s, sv, sc, p, se ->
        mapConnectUiState(s, sv, sc, p, se, driverSimulators)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ConnectUiState())

    init {
        lineGeigerConfigRepository?.let { repository ->
            viewModelScope.launch { repository.observeAll().collect { _lineGeigerProfiles.value = it } }
        }
    }

    /** The sheet opened: reload the remembered detector. */
    fun onOpen() {
        searched.value = false
        scan.setConnecting(null)
        scan.clearError()
        viewModelScope.launch {
            saved.value = memory.savedTarget()
            _sppDevices.value = withContext(Dispatchers.IO) { sppDeviceSource() }
            lineGeigerConfigRepository?.let { _lineGeigerProfiles.value = it.list() }
        }
    }

    fun onClose() {
        scan.stop()
        scan.setConnecting(null)
    }

    fun startScan() {
        searched.value = true
        scan.start()
    }

    fun stopScan() = scan.stop()

    fun prepareConnect(address: String): Target.Ble {
        scan.stop()
        scan.setConnecting(address)
        return Target.Ble(address, scan.nameOf(address) ?: address, scan.driverOf(address) ?: Target.DEFAULT_DRIVER)
    }

    fun prepareSppConnect(device: BondedSppDevice, profile: SavedLineGeigerConfig? = null): Target.Spp {
        scan.stop()
        scan.setConnecting(device.address)
        return Target.Spp(
            address = device.address,
            name = device.name ?: device.address,
            configId = profile?.id,
            configJson = profile?.config?.encodeConfigJson(),
            configDisplayName = profile?.displayName,
        )
    }

    fun cancelConnect() = scan.setConnecting(null)

    fun connect(target: Target) {
        scan.stop()
        commands.start(target)
        saved.value = target
        scan.setConnecting(null)
    }

    override fun onCleared() {
        scan.stop()
    }

    companion object {
        fun factory(app: FieldTickApp): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val g = app.graph
                ConnectFlowViewModel(
                    g.state, g.commands, g.uiPrefs.prefs, AppDetectorMemory(app), TextResolver.of(app.resources),
                    driverSimulators = g.drivers.simulators.map { it.id to it.displayName },
                    sppDeviceSource = { SppDiscovery.bondedDevices(app) },
                    lineGeigerConfigRepository = LineGeigerConfigRepository(g.data.detectorConfigs),
                )
            }
        }
    }
}
