package app.fieldtick.ui.device

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.R
import app.fieldtick.ble.FoundDevice
import app.fieldtick.detector.AlertSource
import app.fieldtick.detector.Capability
import app.fieldtick.engine.DeviceAlarmState
import app.fieldtick.engine.DeviceInfo
import app.fieldtick.engine.SurveyCommands
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.LinkState
import app.fieldtick.session.Target
import app.fieldtick.session.isSimulated
import app.fieldtick.settings.DetectorIdentityUi
import app.fieldtick.settings.DeviceCommand
import app.fieldtick.settings.DeviceControlsUi
import app.fieldtick.settings.DeviceUiState
import app.fieldtick.settings.ScanUiState
import app.fieldtick.settings.logic.DeviceSignal
import app.fieldtick.settings.DeviceFeatures
import app.fieldtick.ui.connect.AppCompanionPort
import app.fieldtick.ui.connect.AppDetectorMemory
import app.fieldtick.ui.connect.CompanionPort
import app.fieldtick.ui.connect.DetectorMemory
import app.fieldtick.ui.connect.DisplayMemory
import app.fieldtick.ui.connect.ScanController
import app.fieldtick.ui.connect.TextResolver
import app.fieldtick.ui.connect.scanErrorText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * What the Detector screen knows besides [SurveyState]: the running command, its result and values the app
 * wrote (the detector has no read command for the display settings, and the engine only re-reads the
 * sound/vibration registers when it writes the backup alarms).
 */
data class DeviceLocal(
    val busy: DeviceCommand? = null,
    val lastResult: String? = null,
    /** Serial the overrides below belong to. */
    val serial: String? = null,
    val brightness: Int? = null,
    val autoOffS: Int? = null,
    /** Sound/vibration written by the app, valid while the engine still holds [overrideBase] (same instance). */
    val soundOn: Boolean? = null,
    val vibrationOn: Boolean? = null,
    val overrideBase: DeviceAlarmState? = null,
    val companionAssociated: Boolean = false,
)

/**
 * Pure mapping of the survey snapshot to the Detector screen state.
 *
 * Identity: while a survey runs, the running target (with the engine's [SurveyState.device]); otherwise the
 * remembered detector [saved] (so a released detector still offers Reconnect/Forget). No remembered detector
 * and nothing running → null, which shows the pairing card.
 */
internal fun mapDeviceUiState(
    s: SurveyState,
    saved: Target?,
    local: DeviceLocal,
    scan: ScanUiState,
    rssi: Int?,
    companionSupported: Boolean,
    text: TextResolver,
): DeviceUiState {
    val running = s.isRunning
    val target = if (running) s.target else saved
    val device = s.device?.takeIf { running || (target != null && target == s.target) }
    val simulated = target?.isSimulated == true
    val unknown = text.get(R.string.ft_setup_dev_unknown_value)
    val identity = when {
        target == null -> null
        device != null -> DetectorIdentityUi(
            model = device.model,
            serial = device.serial,
            firmware = device.firmware,
            firmwareBuild = device.firmwareBuild.takeIf { it.isNotBlank() },
            bootloader = device.bootloader,
            configSource = device.configSource,
            address = (target as? Target.Ble)?.address,
        )
        target is Target.Ble -> DetectorIdentityUi(
            model = modelFromName(target.name),
            serial = target.name,
            firmware = unknown,
            address = target.address,
        )
        else -> text.get(R.string.ft_setup_dev_simulator_name).let { DetectorIdentityUi(model = it, serial = it, firmware = unknown) }
    }
    val regs = device?.alarmRegisters
    val a = regs?.settings
    val overridesValid = local.overrideBase === regs
    val sameSerial = device != null && device.storageKey == local.serial
    val features = device?.let(::featuresOf) ?: DeviceFeatures()
    val controls = DeviceControlsUi(
        brightness = if (sameSerial && features.brightnessLevels != null) local.brightness ?: defaultBrightness(features) else null,
        displayOffSeconds = if (sameSerial && features.displayOffChoices.isNotEmpty()) local.autoOffS ?: defaultAutoOff(features) else null,
        soundOn = (if (overridesValid) local.soundOn else null) ?: a?.soundOn,
        vibrationOn = (if (overridesValid) local.vibrationOn else null) ?: a?.vibrationOn,
        soundSignals = a?.soundSources?.let(::signalsOf),
        vibrationSignals = a?.vibrationSources?.let(::signalsOf),
        deviceAlarm1MicroSvH = regs?.doseRateLevel1MicroSvH,
        deviceAlarm2MicroSvH = regs?.doseRateLevel2MicroSvH,
    )
    return DeviceUiState(
        link = if (running) s.link.state else LinkState.DISCONNECTED,
        simulated = simulated,
        identity = identity,
        batteryPct = device?.batteryPct,
        charging = device?.charging,
        temperatureC = device?.temperatureC,
        rssiDbm = if (simulated) null else rssi,
        reconnects = if (device != null) s.link.reconnects else 0,
        incompleteBuffers = device?.incompleteBuffers ?: 0,
        lastDataAgeMs = if (running) s.link.dataAgeMs else null,
        controls = controls,
        features = features,
        vendor = device?.vendor?.takeIf { it.isNotBlank() },
        doseRateDerived = device?.doseRateDerived == true,
        busy = local.busy,
        lastResult = local.lastResult,
        scan = scan,
        companionAssociated = local.companionAssociated,
        companionSupported = companionSupported && !simulated,
    )
}

/** "RC-110-001234" → "RC-110"; anything else → "RadiaCode". */
internal fun modelFromName(name: String): String = Regex("RC-\\d{3}G?").find(name)?.value ?: name

/** Which controls the connected detector offers, from its capabilities (never from its brand). */
internal fun featuresOf(d: DeviceInfo): DeviceFeatures {
    val caps = d.capabilities ?: return DeviceFeatures.NONE
    val display = caps.display.takeIf { Capability.DISPLAY_CONTROL in caps }
    return DeviceFeatures(
        brightnessLevels = display?.brightnessLevels,
        displayOffChoices = display?.autoOffChoicesS.orEmpty(),
        sound = Capability.SOUND_CONTROL in caps,
        vibration = Capability.VIBRATION_CONTROL in caps,
        alertSources = Capability.ALERT_SOURCES in caps,
        deviceAlarms = Capability.DEVICE_ALARM_LEVELS in caps,
        locator = Capability.LOCATOR_BEEP in caps,
        timeSync = Capability.TIME_SYNC in caps,
        doseReset = Capability.DOSE_RESET in caps,
        spectrumReset = Capability.SPECTRUM_RESET in caps,
        details = Capability.DIAGNOSTICS in caps,
    )
}

/** Driver alert sources as the UI's [DeviceSignal]s (same names). */
internal fun signalsOf(sources: Set<AlertSource>): Set<DeviceSignal> =
    sources.mapNotNullTo(LinkedHashSet()) { a -> DeviceSignal.entries.firstOrNull { it.name == a.name } }

/** Shown (and used) until the app has written a value: most detectors cannot report their display settings. */
private fun defaultBrightness(f: DeviceFeatures): Int? = f.brightnessLevels?.let { r ->
    DeviceViewModel.DEFAULT_BRIGHTNESS.takeIf { it in r } ?: ((r.first + r.last) / 2)
}

private fun defaultAutoOff(f: DeviceFeatures): Int? =
    DeviceViewModel.DEFAULT_AUTO_OFF_S.takeIf { it in f.displayOffChoices } ?: f.displayOffChoices.firstOrNull()

/**
 * Detector screen: maps [SurveyState] to [DeviceUiState] and runs the detector commands one at a time.
 * Permission dialogs, the CompanionDeviceManager dialog and the battery exemption are launched by
 * [DeviceRoute] (they need the activity); this class never holds one.
 */
class DeviceViewModel(
    private val survey: StateFlow<SurveyState>,
    private val commands: SurveyCommands,
    alarmConfig: Flow<AlarmConfig>,
    private val memory: DetectorMemory,
    private val companion: CompanionPort,
    private val text: TextResolver,
    /** True while a vendor-app hand-off left changes to review (Detector details). */
    handOffReview: Flow<Boolean> = kotlinx.coroutines.flow.flowOf(false),
    scanSource: () -> Flow<FoundDevice> = commands::scan,
) : ViewModel() {

    val scan = ScanController(scanSource, viewModelScope, describeError = { scanErrorText(text, it) })
    private val local = MutableStateFlow(DeviceLocal())
    private val saved = MutableStateFlow<Target?>(null)
    private val messageChannel = Channel<String>(Channel.BUFFERED)

    /** Transient results for a snackbar. */
    val messages: Flow<String> = messageChannel.receiveAsFlow()

    private val writeDeviceAlarms: StateFlow<Boolean> =
        alarmConfig.map { it.writeDeviceAlarms }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.Eagerly, AlarmConfig().writeDeviceAlarms)

    val state: StateFlow<DeviceUiState> = combine(survey, saved, local, scan.state, handOffReview) { s, sv, l, sc, review ->
        val address = ((if (s.isRunning) s.target else sv) as? Target.Ble)?.address
        mapDeviceUiState(s, sv, l, sc, scan.lastRssi(address), companion.supported, text).copy(handOffReview = review)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DeviceUiState())

    init {
        viewModelScope.launch { saved.value = memory.savedTarget() }
        // New detector: load what the app last wrote to it, drop overrides of the previous one.
        viewModelScope.launch {
            survey.map { it.device?.storageKey }.distinctUntilChanged().collect { serial ->
                if (serial == null) return@collect
                val mem = memory.display(serial)
                local.update { it.copy(serial = serial, brightness = mem.brightness, autoOffS = mem.autoOffS, soundOn = null, vibrationOn = null) }
            }
        }
        // Association status follows the target.
        viewModelScope.launch {
            combine(survey, saved) { s, sv -> ((if (s.isRunning) s.target else sv) as? Target.Ble)?.address }
                .distinctUntilChanged()
                .collect { refreshCompanion(it) }
        }
    }

    private fun currentTarget(): Target? = survey.value.let { s -> if (s.isRunning) s.target else saved.value }

    private fun emit(msg: String) { messageChannel.trySend(msg) }

    private fun failure(e: Throwable?): String =
        text.get(R.string.ft_setup_failed, e?.message?.takeIf { it.isNotBlank() } ?: text.get(R.string.ft_setup_error_unknown))

    /**
     * Runs one detector command (others are refused while it runs), then shows its result: in the hero card for
     * locator/time sync, otherwise also as a snackbar.
     */
    private fun run(cmd: DeviceCommand, block: suspend () -> Result<String>) {
        if (local.value.busy != null) return emit(text.get(R.string.ft_setup_dev_busy))
        if (survey.value.link.state != LinkState.CONNECTED || !survey.value.isRunning) return emit(text.get(R.string.ft_setup_dev_not_connected))
        local.update { it.copy(busy = cmd) }
        viewModelScope.launch {
            val msg = try {
                block().fold({ it }, { failure(it) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure(e)
            }
            local.update { it.copy(busy = null, lastResult = msg) }
            if (cmd != DeviceCommand.LOCATOR && cmd != DeviceCommand.SYNC_TIME) emit(msg)
        }
    }

    fun locator() = run(DeviceCommand.LOCATOR) {
        commands.locatorBeep()
        delay(LOCATOR_BUSY_MS)
        Result.success(text.get(R.string.ft_setup_dev_locator_sent))
    }

    fun syncTime() = run(DeviceCommand.SYNC_TIME) { commands.syncDeviceTime().map { text.get(R.string.ft_setup_dev_time_synced) } }

    fun resetDose() = run(DeviceCommand.RESET_DOSE) { commands.resetDeviceDose().map { text.get(R.string.ft_setup_dev_dose_reset) } }

    fun resetSpectrum() = run(DeviceCommand.RESET_SPECTRUM) { commands.resetSpectrum().map { text.get(R.string.ft_setup_dev_spectrum_reset) } }

    /** There is no read-only command: the engine reads the registers as part of writing the backup alarms. */
    fun readSettings() {
        if (!writeDeviceAlarms.value) {
            val msg = text.get(R.string.ft_setup_dev_read_needs_write)
            local.update { it.copy(lastResult = msg) }
            return emit(msg)
        }
        run(DeviceCommand.READ_SETTINGS) { commands.writeDeviceAlarms().map { text.get(R.string.ft_setup_dev_settings_read) } }
    }

    /** Clicks and button beeps off, every alarm source on (also writes the app's dose-rate levels as backup alarms). */
    fun applyAlarmsOnly() = run(DeviceCommand.WRITE_SETTINGS) {
        commands.writeDeviceAlarms().map { text.get(R.string.ft_setup_dev_alarms_only_applied) }
    }

    fun setBrightness(level: Int) = run(DeviceCommand.WRITE_SETTINGS) {
        commands.setDeviceDisplay(brightness = level).map {
            rememberDisplay { it.copy(brightness = level) }
            text.get(R.string.ft_setup_dev_brightness_set, level)
        }
    }

    fun setDisplayOff(seconds: Int) {
        if (seconds !in state.value.features.displayOffChoices) return
        run(DeviceCommand.WRITE_SETTINGS) {
            commands.setDeviceDisplay(autoOffS = seconds).map {
                rememberDisplay { it.copy(autoOffS = seconds) }
                text.get(R.string.ft_setup_dev_display_off_set, seconds)
            }
        }
    }

    private suspend fun rememberDisplay(change: (DisplayMemory) -> DisplayMemory) {
        val serial = survey.value.device?.storageKey ?: return
        val l = local.value
        val next = change(DisplayMemory(l.brightness, l.autoOffS))
        local.update { it.copy(serial = serial, brightness = next.brightness, autoOffS = next.autoOffS) }
        runCatching { memory.saveDisplay(serial, next) }
    }

    fun setSound(on: Boolean) = run(DeviceCommand.WRITE_SETTINGS) {
        commands.setDeviceSound(on).map {
            val base = survey.value.device?.alarmRegisters
            local.update { l -> l.copy(soundOn = on, vibrationOn = if (l.overrideBase === base) l.vibrationOn else null, overrideBase = base) }
            text.get(if (on) R.string.ft_setup_dev_sound_on else R.string.ft_setup_dev_sound_off)
        }
    }

    fun setVibration(on: Boolean) = run(DeviceCommand.WRITE_SETTINGS) {
        commands.setDeviceVibration(on).map {
            val base = survey.value.device?.alarmRegisters
            local.update { l -> l.copy(vibrationOn = on, soundOn = if (l.overrideBase === base) l.soundOn else null, overrideBase = base) }
            text.get(if (on) R.string.ft_setup_dev_vibration_on else R.string.ft_setup_dev_vibration_off)
        }
    }

    /** Disconnects cleanly without auto-reconnect so the official app can connect. */
    fun release() {
        // Keep showing this detector (Reconnect/Forget) even if it was connected from another screen.
        saved.value = survey.value.target ?: saved.value
        commands.releaseDetector()
        val msg = text.get(R.string.ft_setup_dev_released)
        local.update { it.copy(busy = null, lastResult = msg) }
        emit(msg)
    }

    /** Reconnects to the remembered detector. Call after the Bluetooth permission gate. */
    fun reconnect() {
        viewModelScope.launch {
            val t = currentTarget() ?: memory.savedTarget()
            if (t == null) return@launch emit(text.get(R.string.ft_setup_dev_no_saved))
            connect(t)
        }
    }

    /** Stops the survey, forgets the detector (prefs, settings memory, CDM association). */
    fun forget() {
        scan.stop()
        val address = (currentTarget() as? Target.Ble)?.address
        if (survey.value.isRunning) commands.stop()
        saved.value = null
        // Keep the display memory: the same detector may be paired again (its serial is still the engine's last one).
        local.update { DeviceLocal(serial = it.serial, brightness = it.brightness, autoOffS = it.autoOffS) }
        viewModelScope.launch {
            runCatching { memory.forget() }
            if (address != null) runCatching { companion.disassociate(address) }
            emit(text.get(R.string.ft_setup_dev_forgotten))
        }
    }

    fun startScan() = scan.start()

    fun stopScan() = scan.stop()

    /**
     * Picks a scanned detector: stops the scan and marks the row as connecting. The route then offers the
     * CDM association and calls [connect] exactly once.
     */
    fun prepareConnect(address: String): Target.Ble {
        scan.stop()
        scan.setConnecting(address)
        return Target.Ble(address, scan.nameOf(address) ?: address, scan.driverOf(address) ?: Target.DEFAULT_DRIVER)
    }

    /** Starts (or switches) the survey to [target]. */
    fun connect(target: Target) {
        scan.stop()
        commands.start(target)
        saved.value = target
        scan.setConnecting(null)
        local.update { it.copy(lastResult = null) }
        val name = when (target) {
            is Target.Ble -> target.name
            Target.Simulator, is Target.DriverSimulator -> text.get(R.string.ft_setup_dev_simulator_name)
        }
        emit(if (target.isSimulated) text.get(R.string.ft_setup_dev_simulator_started) else text.get(R.string.ft_setup_dev_reconnecting, name))
    }

    /** The connect was abandoned (permission refused …): re-enable the rows. */
    fun cancelConnect() = scan.setConnecting(null)

    /** The BLE detector to associate with Android, if any. */
    fun associationTarget(): Target.Ble? = currentTarget() as? Target.Ble

    /** After the CDM dialog: re-check and report. */
    fun onAssociationResult(ok: Boolean) {
        local.update { it.copy(companionAssociated = ok) }
        emit(text.get(if (ok) R.string.ft_setup_dev_associated else R.string.ft_setup_dev_not_associated))
    }

    /** Re-reads the remembered detector (it may have been changed from the Connect sheet meanwhile). */
    fun refreshSaved() {
        viewModelScope.launch { memory.savedTarget()?.let { saved.value = it } }
    }

    fun refreshCompanion() {
        viewModelScope.launch { refreshCompanion((currentTarget() as? Target.Ble)?.address) }
    }

    private suspend fun refreshCompanion(address: String?) {
        val ok = address != null && companion.supported && runCatching { companion.isAssociated(address) }.getOrDefault(false)
        local.update { it.copy(companionAssociated = ok) }
    }

    override fun onCleared() {
        scan.stop()
    }

    companion object {
        /** Shown (and used) until the app has written a value: the detector cannot report its display settings. */
        const val DEFAULT_BRIGHTNESS = 5
        const val DEFAULT_AUTO_OFF_S = 15
        const val LOCATOR_BUSY_MS = 1_500L

        fun factory(app: FieldTickApp): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val g = app.graph
                DeviceViewModel(
                    survey = g.state,
                    commands = g.commands,
                    alarmConfig = g.settings.map { it.alarm },
                    memory = AppDetectorMemory(app),
                    companion = AppCompanionPort(app),
                    text = TextResolver.of(app.resources),
                    handOffReview = g.handOff.state.map { it.pending || it.changes?.isNotEmpty() == true || it.firmwareChanged },
                )
            }
        }
    }
}
