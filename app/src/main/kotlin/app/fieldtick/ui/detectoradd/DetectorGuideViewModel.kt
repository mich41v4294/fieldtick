package app.fieldtick.ui.detectoradd

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.R
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DeviceSettingsSnapshot
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.DetectorConfigStore
import app.fieldtick.engine.SurveyCommands
import app.fieldtick.model.LinkState
import app.fieldtick.session.DeviceSession
import app.fieldtick.session.DeviceUpdate
import app.fieldtick.session.Target
import app.fieldtick.ui.connect.TextResolver
import app.fieldtick.ui.diagnostics.AppDiagnosticsFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID

sealed interface DetectorGuideUiEvent {
    data class Message(val text: String) : DetectorGuideUiEvent
    data class Share(val report: DetectorGuideSharedReport, val title: String) : DetectorGuideUiEvent
}

/** Coordinates the real detector session with the open-ended addition flow. */
class DetectorGuideViewModel(
    private val session: DeviceSession,
    private val commands: SurveyCommands,
    private val registry: DriverRegistry,
    developerMode: Flow<Boolean>,
    private val configStore: (suspend () -> DetectorConfigStore)?,
    private val reportStore: DetectorGuideReportStore,
    private val appInfo: () -> String,
    private val appSettingsSnapshot: suspend () -> String,
    private val text: TextResolver,
    private val nowWallMs: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val _state = MutableStateFlow(DetectorGuideUiState())
    val state: StateFlow<DetectorGuideUiState> = _state.asStateFlow()

    private val events = Channel<DetectorGuideUiEvent>(Channel.BUFFERED)
    val effects: Flow<DetectorGuideUiEvent> = events.receiveAsFlow()

    private var removeObserver: () -> Unit = {}
    private var customChoices: List<DetectorGuideDriverChoice> = emptyList()
    @Volatile private var developer = false
    private var startedAtWallMs = nowWallMs()
    private var lastSharedReport: DetectorGuideSharedReport? = null
    private var readingSettings = false

    init {
        removeObserver = session.addObserver(::onDeviceUpdate)
        viewModelScope.launch { session.state.collect(::onSessionState) }
        viewModelScope.launch {
            session.log.collect { lines ->
                _state.update { it.copy(logs = lines.takeLast(MAX_LOGS)) }
            }
        }
        viewModelScope.launch {
            developerMode.collect { enabled ->
                developer = enabled
                refreshDrivers()
            }
        }
        configStore?.let { store ->
            viewModelScope.launch {
                try {
                    store().observeAll().collect { configs ->
                        customChoices = configs.mapNotNull { config ->
                            val driver = registry.byId(config.driverId) ?: return@mapNotNull null
                            DetectorGuideDriverChoice(
                                key = "custom:${config.id}",
                                driverId = config.driverId,
                                displayName = config.displayName,
                                vendor = driver.vendor,
                                transports = DetectorGuideTargetFactory.transportsFor(driver),
                                configId = config.id,
                                configJson = config.configJson,
                            )
                        }
                        refreshDrivers()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed(e)
                }
            }
        }
        refreshDrivers()
    }

    private fun refreshDrivers() {
        val regular = registry.drivers.filter { driver -> !driver.isSimulator && (!driver.experimental || developer) }
        val simulators = if (developer) registry.simulators else emptyList()
        val choices = (regular + simulators).map { driver ->
            DetectorGuideDriverChoice(
                key = driver.id,
                driverId = driver.id,
                displayName = driver.displayName,
                vendor = driver.vendor,
                transports = DetectorGuideTargetFactory.transportsFor(driver),
                experimental = driver.experimental,
            )
        } + customChoices
        _state.update { it.copy(drivers = choices) }
    }

    private fun onSessionState(sessionState: app.fieldtick.session.SessionState) {
        _state.update { current ->
            current.copy(
                link = sessionState.link,
                target = sessionState.target ?: current.target,
            )
        }
    }

    private fun onDeviceUpdate(update: DeviceUpdate) {
        when (update) {
            is DeviceUpdate.Connected -> {
                val identity = update.identity
                _state.update { current ->
                    val nextStep = if (current.step == DetectorGuideStep.DRIVER || current.step == DetectorGuideStep.CONNECTION) {
                        DetectorGuideStep.OBSERVATIONS
                    } else current.step
                    current.copy(
                        step = nextStep,
                        link = LinkState.CONNECTED,
                        target = session.state.value.target ?: current.target,
                        identity = identity,
                        capabilities = update.handshake.capabilities,
                        error = null,
                    )
                }
                addObservation(
                    DetectorGuideObservationKind.CONNECTION,
                    "Connected: ${identity.model} / ${identity.serial} / driver=${identity.driverId}",
                )
            }
            is DeviceUpdate.Samples -> update.samples.forEach { sample ->
                val reading = DetectorGuideReading(
                    wallMs = sample.wallMs,
                    cps = sample.cps,
                    doseRateMicroSvH = sample.doseRateMicroSvH,
                    doseRateDerived = update.doseRateDerived,
                )
                _state.update { current ->
                    current.copy(
                        latestReading = reading,
                        readings = (current.readings + reading).takeLast(MAX_READINGS),
                    )
                }
                addObservation(
                    DetectorGuideObservationKind.READING,
                    formatReading(reading),
                    reading.wallMs,
                )
            }
            is DeviceUpdate.DeviceEvents -> update.events.forEach { event ->
                val wrapped = DetectorGuideEvent(event.wallMs, event.javaClass.simpleName, event.toString())
                _state.update { current ->
                    current.copy(events = (current.events + wrapped).takeLast(MAX_EVENTS))
                }
                addObservation(
                    DetectorGuideObservationKind.EVENT,
                    "${event.javaClass.simpleName}: $event",
                    event.wallMs,
                )
            }
            is DeviceUpdate.LinkLost -> {
                _state.update { it.copy(link = LinkState.NO_DATA) }
                addObservation(DetectorGuideObservationKind.ERROR, "Link lost: ${update.reason ?: "unknown"}")
            }
            is DeviceUpdate.PoweredOff -> {
                _state.update { it.copy(link = LinkState.DISCONNECTED) }
                addObservation(DetectorGuideObservationKind.CONNECTION, "Detector powered off")
            }
            is DeviceUpdate.DevicePosition -> addObservation(
                DetectorGuideObservationKind.NOTE,
                "Detector position: ${update.fix}",
            )
        }
    }

    private fun addObservation(
        kind: DetectorGuideObservationKind,
        value: String,
        wallMs: Long = nowWallMs(),
    ) {
        _state.update { current ->
            current.copy(
                observations = (current.observations + DetectorGuideObservation(wallMs, kind, value)).takeLast(MAX_OBSERVATIONS),
            )
        }
    }

    private fun formatReading(reading: DetectorGuideReading): String = buildString {
        append("cps=")
        append(reading.cps?.let { String.format(Locale.ROOT, "%.3f", it) } ?: "unknown")
        append(", doseRateMicroSvH=")
        append(reading.doseRateMicroSvH?.let { String.format(Locale.ROOT, "%.3f", it) } ?: "unknown")
        if (reading.doseRateDerived) append(", derived=true")
    }

    fun selectDriver(key: String) {
        val choice = _state.value.drivers.firstOrNull { it.key == key } ?: return
        val transport = choice.transports.firstOrNull() ?: DetectorGuideTransport.BLE
        _state.update {
            it.copy(
                manual = DetectorGuideManualConfig(
                    driverId = choice.driverId,
                    displayName = choice.displayName,
                    transport = transport,
                    configId = choice.configId,
                    configJson = choice.configJson ?: "{}",
                ),
                manualSelected = false,
                manualError = null,
            )
        }
    }

    /** Back to a full manual selection for a brand-new detector the app does not know yet. */
    fun selectManual() {
        _state.update {
            it.copy(
                manual = DetectorGuideManualConfig(),
                manualSelected = true,
                manualError = null,
                error = null,
            )
        }
    }

    fun updateManual(config: DetectorGuideManualConfig) {
        val previous = _state.value.manual
        val sameCustomConfig = config.driverId == previous.driverId && config.configJson == previous.configJson
        _state.update {
            it.copy(
                manual = config.copy(configId = if (sameCustomConfig) config.configId else null),
                manualError = null,
            )
        }
    }

    fun manualTarget(): Target? {
        val config = _state.value.manual
        return try {
            DetectorGuideTargetFactory.create(config, registry)
        } catch (e: Exception) {
            _state.update { it.copy(manualError = e.message ?: e.javaClass.simpleName) }
            null
        }
    }

    fun connect(target: Target) {
        try {
            _state.update {
                it.copy(
                    step = DetectorGuideStep.CONNECTION,
                    link = LinkState.CONNECTING,
                    target = target,
                    manualError = null,
                    error = null,
                )
            }
            commands.start(target)
            addObservation(DetectorGuideObservationKind.CONNECTION, "Connection requested: ${target.javaClass.simpleName}")
        } catch (e: Exception) {
            failed(e)
        }
    }

    fun continueToObservations() {
        if (!_state.value.connected) return
        _state.update { it.copy(step = DetectorGuideStep.OBSERVATIONS) }
    }

    fun showActions() {
        _state.update { it.copy(step = DetectorGuideStep.ACTIONS) }
    }

    fun beginAction(kind: DetectorGuideActionKind, title: String, instruction: String) {
        val current = _state.value
        if (current.activeAction != null) return
        val id = UUID.randomUUID().toString()
        val action = DetectorGuideFlowLogic.beginAction(
            id = id,
            kind = kind,
            title = title,
            instruction = instruction,
            before = currentSnapshot(current),
            nowWallMs = nowWallMs(),
        )
        _state.update {
            it.copy(actions = it.actions + action, activeActionId = id, step = DetectorGuideStep.ACTIONS)
        }
        if (kind == DetectorGuideActionKind.SETTINGS) captureSettings(actionId = id)
    }

    fun updateActionNote(id: String, note: String) {
        _state.update { current ->
            current.copy(actions = current.actions.map { if (it.id == id) it.copy(note = note) else it })
        }
    }

    fun finishActiveAction(note: String) {
        val current = _state.value
        val action = current.activeAction ?: return
        val finished = DetectorGuideFlowLogic.finishAction(action, note, currentSnapshot(current))
        _state.update {
            it.copy(
                actions = it.actions.map { old -> if (old.id == action.id) finished else old },
                activeActionId = null,
                notice = text.get(R.string.guide_action_recorded),
            )
        }
    }

    fun skipActiveAction() {
        val current = _state.value
        val action = current.activeAction ?: return
        val skipped = DetectorGuideFlowLogic.skipAction(action, currentSnapshot(current))
        _state.update {
            it.copy(
                actions = it.actions.map { old -> if (old.id == action.id) skipped else old },
                activeActionId = null,
            )
        }
    }

    private fun currentSnapshot(current: DetectorGuideUiState = _state.value): DetectorGuideSnapshot =
        DetectorGuideSnapshot(
            wallMs = nowWallMs(),
            reading = current.latestReading,
            events = current.events.takeLast(20),
            settingsJson = current.settingsJson,
        )

    fun captureSettings(actionId: String? = null) {
        if (readingSettings) return
        readingSettings = true
        viewModelScope.launch {
            try {
                val json = readSettings() ?: run {
                    _state.update { it.copy(error = text.get(R.string.guide_settings_unavailable)) }
                    return@launch
                }
                _state.update { current ->
                    current.copy(
                        settingsJson = json,
                        actions = current.actions.map { action ->
                            if (action.id == actionId) {
                                action.copy(before = action.before?.copy(settingsJson = json))
                            } else action
                        },
                        notice = text.get(R.string.guide_settings_read),
                        error = null,
                    )
                }
            } finally {
                readingSettings = false
            }
        }
    }

    private suspend fun readSettings(): String? {
        val current = _state.value
        val capabilities = current.capabilities ?: return null
        if (Capability.SETTINGS_BACKUP !in capabilities.supported) return null
        val identity = current.identity ?: return null
        val result = commands.executeDetector(DetectorCommand.ReadDeviceSettings)
        val settings = result.getOrNull() ?: run {
            result.exceptionOrNull()?.let { addObservation(DetectorGuideObservationKind.ERROR, "Settings read failed: ${it.message}") }
            return null
        }
        return DeviceSettingsSnapshot(identity, nowWallMs(), settings.toValues()).toJson(includeSerial = false)
    }

    fun createReport() {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, step = DetectorGuideStep.REPORT, error = null) }
        viewModelScope.launch {
            try {
                readSettings()?.let { settings ->
                    _state.update { it.copy(settingsJson = settings) }
                }
                val current = _state.value
                val appSettings = runCatching { withContext(Dispatchers.IO) { appSettingsSnapshot() } }.getOrNull()
                val driverId = current.identity?.driverId ?: current.manual.driverId
                val driverName = registry.byId(driverId)?.displayName
                    ?: current.manual.displayName.ifBlank { current.identity?.model.orEmpty() }
                val report = DetectorGuideReport(
                    startedAtWallMs = startedAtWallMs,
                    createdAtWallMs = nowWallMs(),
                    driverId = driverId,
                    driverName = driverName,
                    transport = transportName(current.target),
                    target = current.target,
                    identity = current.identity,
                    capabilities = current.capabilities,
                    readings = current.readings,
                    events = current.events,
                    observations = current.observations,
                    actions = current.actions,
                    logs = current.logs,
                    settingsJson = current.settingsJson,
                    appSettingsJson = appSettings,
                    diagnostics = diagnostics(current),
                )
                val shared = reportStore.create(report)
                lastSharedReport = shared
                _state.update {
                    it.copy(lastReportName = shared.fileName, lastReportSizeBytes = shared.sizeBytes)
                }
                events.trySend(DetectorGuideUiEvent.Share(shared, text.get(R.string.guide_share_title)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e)
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    private fun diagnostics(current: DetectorGuideUiState): String = buildString {
        append(runCatching { appInfo() }.getOrElse { "app info unavailable: ${it.message}" })
        appendLine()
        appendLine("session=${session.state.value}")
        appendLine("guideTarget=${current.target}")
        appendLine("guideIdentity=${current.identity}")
    }

    private fun transportName(target: Target?): String = when (target) {
        is Target.Ble -> "BLE"
        is Target.Spp -> "SPP"
        is Target.Usb -> "USB"
        is Target.Lan -> "LAN"
        is Target.Audio -> "AUDIO"
        Target.Simulator, is Target.DriverSimulator -> "SIMULATOR"
        null -> _state.value.manual.transport.name
    }

    fun shareLastReport() {
        val report = lastSharedReport ?: return
        events.trySend(DetectorGuideUiEvent.Share(report, text.get(R.string.guide_share_title)))
    }

    fun restart() {
        startedAtWallMs = nowWallMs()
        lastSharedReport = null
        _state.update { current ->
            current.copy(
                step = DetectorGuideStep.DRIVER,
                manualSelected = false,
                latestReading = null,
                readings = emptyList(),
                observations = emptyList(),
                events = emptyList(),
                actions = emptyList(),
                activeActionId = null,
                settingsJson = null,
                lastReportName = null,
                lastReportSizeBytes = null,
                error = null,
                notice = null,
            )
        }
    }

    private fun failed(e: Throwable) {
        val message = e.message?.takeIf { it.isNotBlank() } ?: text.get(R.string.ft_setup_error_unknown)
        _state.update { it.copy(error = message) }
        events.trySend(DetectorGuideUiEvent.Message(text.get(R.string.ft_setup_failed, message)))
    }

    override fun onCleared() {
        removeObserver()
        super.onCleared()
    }

    companion object {
        private const val MAX_READINGS = 2_000
        private const val MAX_EVENTS = 500
        private const val MAX_OBSERVATIONS = 2_000
        private const val MAX_LOGS = 500

        fun factory(app: FieldTickApp): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val graph = app.graph
                DetectorGuideViewModel(
                    session = graph.session,
                    commands = graph.commands,
                    registry = graph.drivers,
                    developerMode = graph.uiPrefs.prefs.map { it.developerMode },
                    configStore = { graph.dataAsync().detectorConfigs },
                    reportStore = AppDetectorGuideReportStore(app),
                    appInfo = AppDiagnosticsFiles(app)::appInfo,
                    appSettingsSnapshot = { graph.dataAsync().settings.exportSnapshot() },
                    text = TextResolver.of(app.resources),
                )
            }
        }
    }
}
