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
import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
import app.fieldtick.detector.CountRateUnit
import app.fieldtick.detector.DEFAULT_DRIVER
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorSettings
import app.fieldtick.detector.DeviceAlarmSettings
import app.fieldtick.detector.DeviceSettingsSnapshot
import app.fieldtick.detector.DisplayOrientation
import app.fieldtick.detector.DoseUnit
import app.fieldtick.detector.PlannedField
import app.fieldtick.detector.RestoreAction
import app.fieldtick.detector.RestoreReport
import app.fieldtick.detector.RestoreStatus
import app.fieldtick.detector.SettingGroup
import app.fieldtick.detector.SettingKeys
import app.fieldtick.detector.SettingsRestore
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.session.LinkKind
import app.fieldtick.session.LinkProblem
import app.fieldtick.settings.DeviceAlarmQuantity
import app.fieldtick.settings.DeviceAlarmRangeUi
import app.fieldtick.settings.DeviceCountUnitUi
import app.fieldtick.settings.DeviceTransport
import app.fieldtick.settings.DeviceDoseUnitUi
import app.fieldtick.settings.DeviceOrientationUi
import app.fieldtick.settings.DeviceRestorePreviewUi
import app.fieldtick.settings.DeviceRestoreResultUi
import app.fieldtick.settings.RegisterWriteUi
import app.fieldtick.settings.RestoreRowAction
import app.fieldtick.settings.RestoreRowStatus
import app.fieldtick.settings.RestoreRowUi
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
import app.fieldtick.ui.connect.linkProblemText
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
    /** Typed settings read from the detector ([DetectorCommand.ReadDeviceSettings]), for [settingsKey]'s detector. */
    val settings: DetectorSettings? = null,
    val settingsKey: String? = null,
    /** A settings file opened for restore, with its per-field preview. */
    val restore: PendingRestore? = null,
    val restoreResult: DeviceRestoreResultUi? = null,
    val lastRegisterWrite: RegisterWriteUi? = null,
)

/** A parsed settings file and what restoring it would do on the connected detector. */
data class PendingRestore(val snapshot: DeviceSettingsSnapshot, val preview: DeviceRestorePreviewUi, val skipKeys: Set<String>)

/** A settings backup ready to be saved (the route opens the SAF "create document" picker). */
data class SettingsExport(val fileName: String, val json: String)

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
    /** AlarmConfig.writeDeviceAlarms: FieldTick owns the detector's dose-rate levels. */
    writeDeviceAlarms: Boolean = false,
    developerMode: Boolean = false,
    /** UI name of a connected detector (driver name + model). */
    nameOf: (DeviceInfo) -> String = { it.model },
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
            address = (target as? Target.Ble)?.address ?: (target as? Target.Spp)?.address,
        )
        target is Target.Ble -> DetectorIdentityUi(
            model = modelFromName(target.name),
            serial = target.name,
            firmware = unknown,
            address = target.address,
        )
        target is Target.Usb -> DetectorIdentityUi(
            model = target.name,
            serial = "%04X:%04X".format(target.vendorId, target.productId),
            firmware = unknown,
            address = target.deviceId,
        )
        target is Target.Spp -> DetectorIdentityUi(
            model = modelFromName(target.name),
            serial = target.name,
            firmware = unknown,
            address = target.address,
        )
        target is Target.Lan -> DetectorIdentityUi(
            model = target.name,
            serial = target.url ?: "${target.host}:${target.port}",
            firmware = unknown,
            address = target.url ?: "${target.host}:${target.port}",
        )
        target is Target.Audio -> DetectorIdentityUi(
            model = target.label.ifBlank { target.inputName },
            serial = target.inputKey,
            firmware = unknown,
        )
        else -> text.get(R.string.ft_setup_dev_simulator_name).let { DetectorIdentityUi(model = it, serial = it, firmware = unknown) }
    }
    val regs = device?.alarmRegisters
    val a = regs?.settings
    val overridesValid = local.overrideBase === regs
    val sameSerial = device != null && device.storageKey == local.serial
    val deviceFeatures = device?.let { featuresOf(it, writeDeviceAlarms) } ?: DeviceFeatures()
    // The simulator has no hardware behind it: locator beep, clock sync, power-off and raw register writes do nothing.
    val features = if (simulated) {
        deviceFeatures.copy(locator = false, timeSync = false, powerOff = false, registerWrite = false)
    } else deviceFeatures
    // What the detector reported itself wins over remembered/override values (they exist for detectors that can't report).
    val st = local.settings?.takeIf { device != null && local.settingsKey == device.storageKey }
    val controls = DeviceControlsUi(
        brightness = st?.displayBrightness
            ?: if (sameSerial && features.brightnessLevels != null) local.brightness ?: defaultBrightness(features) else null,
        displayOffSeconds = st?.displayAutoOffS
            ?: if (sameSerial && features.displayOffChoices.isNotEmpty()) local.autoOffS ?: defaultAutoOff(features) else null,
        soundOn = (if (overridesValid) local.soundOn else null) ?: st?.soundOn ?: a?.soundOn,
        vibrationOn = (if (overridesValid) local.vibrationOn else null) ?: st?.vibrationOn ?: a?.vibrationOn,
        soundSignals = (st?.soundSources ?: a?.soundSources)?.let(::signalsOf),
        vibrationSignals = (st?.vibrationSources ?: a?.vibrationSources)?.let(::signalsOf),
        deviceAlarm1MicroSvH = st?.doseRateAlarmsMicroSvH?.getOrNull(0) ?: regs?.doseRateLevel1MicroSvH,
        deviceAlarm2MicroSvH = st?.doseRateAlarmsMicroSvH?.getOrNull(1) ?: regs?.doseRateLevel2MicroSvH,
        doseAlarm1MicroSv = (st?.doseAlarmsMicroSv ?: a?.doseLevelsMicroSv)?.getOrNull(0),
        doseAlarm2MicroSv = (st?.doseAlarmsMicroSv ?: a?.doseLevelsMicroSv)?.getOrNull(1),
        countAlarm1Cps = (st?.countRateAlarmsCps ?: a?.countRateLevelsCps)?.getOrNull(0),
        countAlarm2Cps = (st?.countRateAlarmsCps ?: a?.countRateLevelsCps)?.getOrNull(1),
        displayOn = st?.displayOn,
        backlightOn = st?.backlightOn,
        orientation = st?.displayOrientation?.let { o -> DeviceOrientationUi.valueOf(o.name) },
        doseUnit = st?.doseUnit?.let { u -> DeviceDoseUnitUi.valueOf(u.name) },
        countUnit = st?.countRateUnit?.let { u -> DeviceCountUnitUi.valueOf(u.name) },
        language = st?.language,
        vendorValues = st?.vendorValues.orEmpty().mapKeys { (k, _) -> k.removePrefix(SettingKeys.VENDOR_PREFIX) },
    )
    val problem = s.link.problem?.let { linkProblemText(text, it) }
    return DeviceUiState(
        link = if (running) s.link.state else LinkState.DISCONNECTED,
        simulated = simulated,
        transport = when (target) {
            is Target.Usb -> DeviceTransport.USB
            is Target.Lan -> DeviceTransport.NETWORK
            is Target.Audio -> DeviceTransport.AUDIO
            Target.Simulator, is Target.DriverSimulator -> DeviceTransport.SIMULATOR
            else -> DeviceTransport.BLUETOOTH
        },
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
        vendor = device?.vendor?.takeIf { it.isNotBlank() }?.let { v ->
            if (simulated && v.startsWith("FieldTick (simulated")) text.get(R.string.ft_dev_vendor_simulated) else v
        },
        doseRateDerived = device?.doseRateDerived == true,
        poweredOff = s.detectorPoweredOff && !running,
        detectorName = device?.let(nameOf),
        featuresKnown = device?.capabilities != null,
        linkProblem = problem,
        usbBatteryDrainNotice = if (target is Target.Usb) text.get(R.string.ft_dev_usb_battery_drain_note) else null,
        restorePreview = local.restore?.preview,
        restoreResult = local.restoreResult,
        developerMode = developerMode,
        lastRegisterWrite = local.lastRegisterWrite,
        busy = local.busy,
        lastResult = local.lastResult,
        scan = scan,
        companionAssociated = local.companionAssociated,
        companionSupported = companionSupported && !simulated,
    )
}

/** "RC-110-001234" → "RC-110"; anything else → "RadiaCode". */
internal fun modelFromName(name: String): String = Regex("RC-\\d{3}G?").find(name)?.value ?: name

/**
 * Which controls the connected detector offers, from its capabilities (never from its brand). [writeDeviceAlarms]:
 * FieldTick writes the dose-rate levels itself, so they are shown read-only.
 */
internal fun featuresOf(d: DeviceInfo, writeDeviceAlarms: Boolean = false): DeviceFeatures {
    val caps = d.capabilities ?: return DeviceFeatures.NONE
    val display = caps.display.takeIf { Capability.DISPLAY_CONTROL in caps }
    val levels = Capability.DEVICE_ALARM_LEVELS in caps
    return DeviceFeatures(
        brightnessLevels = display?.brightnessLevels,
        displayOffChoices = display?.autoOffChoicesS.orEmpty(),
        orientation = display?.orientations?.isNotEmpty() == true,
        screenSwitch = display?.screenSwitch == true,
        backlightSwitch = display?.backlightSwitch == true,
        sound = Capability.SOUND_CONTROL in caps,
        vibration = Capability.VIBRATION_CONTROL in caps,
        alertSources = Capability.ALERT_SOURCES in caps,
        // Individual switches need the current sources, which only a typed settings read delivers.
        alertSourceToggles = Capability.ALERT_SOURCES in caps && Capability.SETTINGS_BACKUP in caps,
        deviceAlarms = levels,
        alarmLevels = if (levels) alarmRanges(caps) else emptyMap(),
        // Only where the backup write actually stores them (same rule as the engine and the Alarms screen).
        doseRateManagedByApp = writeDeviceAlarms && app.fieldtick.detector.DetectorFeatures.supports(app.fieldtick.detector.FeaturePart.DOSE_RATE_LEVELS, caps),
        units = Capability.DEVICE_UNITS in caps,
        languages = if (Capability.DEVICE_LANGUAGE in caps) caps.deviceLanguages else emptyList(),
        locator = Capability.LOCATOR_BEEP in caps,
        timeSync = Capability.TIME_SYNC in caps,
        doseReset = Capability.DOSE_RESET in caps,
        spectrumReset = Capability.SPECTRUM_RESET in caps,
        details = Capability.DIAGNOSTICS in caps,
        backup = Capability.SETTINGS_BACKUP in caps,
        calibrationRestore = Capability.SETTINGS_BACKUP in caps && Capability.ENERGY_CALIBRATION_WRITE in caps,
        powerOff = Capability.POWER_OFF in caps,
        registerWrite = Capability.REGISTER_WRITE in caps,
    )
}

/** Editable alarm quantities with their limits (only with a typed read, so the current levels are known). */
private fun alarmRanges(caps: Capabilities): Map<DeviceAlarmQuantity, DeviceAlarmRangeUi> {
    if (Capability.SETTINGS_BACKUP !in caps) return emptyMap()
    val spec = caps.deviceAlarms ?: return emptyMap()
    fun r(part: app.fieldtick.detector.FeaturePart, a: app.fieldtick.detector.AlarmRange?) =
        a?.takeIf { app.fieldtick.detector.DetectorFeatures.supports(part, caps) }?.let { DeviceAlarmRangeUi(it.min, it.max, it.resolution) }
    return buildMap {
        r(app.fieldtick.detector.FeaturePart.DOSE_RATE_LEVELS, spec.doseRateMicroSvH)?.let { put(DeviceAlarmQuantity.DOSE_RATE, it) }
        r(app.fieldtick.detector.FeaturePart.DOSE_LEVELS, spec.doseMicroSv)?.let { put(DeviceAlarmQuantity.DOSE, it) }
        r(app.fieldtick.detector.FeaturePart.COUNT_RATE_LEVELS, spec.countRateCps)?.let { put(DeviceAlarmQuantity.COUNT_RATE, it) }
    }
}

/** Snapshot keys FieldTick manages itself when it writes the backup alarms (they'd be overwritten on the next connect). */
internal fun managedKeys(writeDeviceAlarms: Boolean, caps: Capabilities?): Set<String> =
    if (writeDeviceAlarms && caps != null && Capability.DEVICE_ALARM_LEVELS in caps) {
        (1..maxOf(caps.deviceAlarmLevels, 2)).mapTo(LinkedHashSet()) { SettingKeys.doseRateAlarm(it) }
    } else {
        emptySet()
    }

/**
 * Per-field preview of restoring [snapshot] onto the detector whose settings are [current]: the plain groups, plus
 * the calibration rows only when this unit's own calibration can go back (capability + same model and serial).
 * [managed] keys are listed but skipped (FieldTick writes them from its own thresholds).
 */
internal fun buildRestorePreview(
    snapshot: DeviceSettingsSnapshot,
    current: Map<String, String>,
    device: DeviceInfo,
    managed: Set<String>,
    source: String,
    managedNote: String,
): PendingRestore {
    val caps = device.capabilities
    fun row(p: PlannedField, skip: Boolean = false) = RestoreRowUi(
        key = p.key, current = p.current, target = p.target,
        action = if (skip) RestoreRowAction.SKIP else RestoreRowAction.valueOf(p.action.name),
        note = if (skip) managedNote else p.note,
    )
    val plain = SettingsRestore.plan(current, snapshot.values, SettingGroup.RESTORABLE)
    val rows = plain.map { p -> row(p, skip = p.key in managed && p.action == RestoreAction.WRITE) }
    val sameUnit = snapshot.identity.serial.isNotBlank() && snapshot.identity.serial == device.serial && snapshot.identity.model == device.model
    val calibration = SettingsRestore.plan(current, snapshot.values, setOf(SettingGroup.CALIBRATION))
    val offered = caps != null && Capability.ENERGY_CALIBRATION_WRITE in caps && sameUnit && calibration.any { it.action == RestoreAction.WRITE }
    val preview = DeviceRestorePreviewUi(
        source = source, takenAtWallMs = snapshot.takenAtWallMs, rows = rows,
        calibrationOffered = offered, calibrationRows = if (offered) calibration.map { row(it) } else emptyList(),
    )
    return PendingRestore(snapshot, preview, plain.filter { it.key in managed }.mapTo(HashSet()) { it.key })
}

/** A restore report as result rows (status per field, read back). */
internal fun restoreResultOf(r: RestoreReport): DeviceRestoreResultUi = DeviceRestoreResultUi(
    r.results.map { f ->
        RestoreRowUi(
            key = f.key, current = f.before, target = f.target,
            action = when (f.status) {
                RestoreStatus.UNCHANGED -> RestoreRowAction.UNCHANGED
                RestoreStatus.SKIPPED -> RestoreRowAction.SKIP
                else -> RestoreRowAction.WRITE
            },
            status = RestoreRowStatus.valueOf(f.status.name), note = f.message,
        )
    },
)

/** The UI's [DeviceSignal]s as driver alert sources (same names). */
internal fun sourcesOf(signals: Set<DeviceSignal>): Set<AlertSource> =
    signals.mapNotNullTo(LinkedHashSet()) { d -> AlertSource.entries.firstOrNull { it.name == d.name } }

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
    /** Developer mode (raw register write). */
    developerMode: Flow<Boolean> = kotlinx.coroutines.flow.flowOf(false),
    private val now: () -> Long = System::currentTimeMillis,
    private val nameOf: (DeviceInfo) -> String = { it.model },
    scanSource: () -> Flow<FoundDevice> = commands::scan,
) : ViewModel() {

    val scan = ScanController(scanSource, viewModelScope, describeError = { scanErrorText(text, it) })
    private val local = MutableStateFlow(DeviceLocal())
    private val saved = MutableStateFlow<Target?>(null)

    /**
     * True once the remembered detector has been read from storage. [state] stays null until then: the empty
     * [DeviceUiState] would show the pairing card, and a paired detector must never flash that screen — not even
     * for a frame while the navigation animation plays.
     */
    private val savedReady = MutableStateFlow(false)
    private val messageChannel = Channel<String>(Channel.BUFFERED)

    /** Transient results for a snackbar. */
    val messages: Flow<String> = messageChannel.receiveAsFlow()

    private val exportChannel = Channel<SettingsExport>(Channel.BUFFERED)

    /** Settings backups to save (the route opens the "create document" picker). */
    val exports: Flow<SettingsExport> = exportChannel.receiveAsFlow()

    private val developer: StateFlow<Boolean> = developerMode.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val writeDeviceAlarms: StateFlow<Boolean> =
        alarmConfig.map { it.writeDeviceAlarms }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.Eagerly, AlarmConfig().writeDeviceAlarms)

    /**
     * The screen state, or null while the remembered detector is still being read (the route holds a loading
     * placeholder instead of showing a false pairing card). After [savedReady], a paired-but-disconnected
     * detector maps to its identity straight away.
     */
    val state: StateFlow<DeviceUiState?> = combine(
        combine(survey, saved, local, scan.state, handOffReview) { s, sv, l, sc, review -> Inputs(s, sv, l, sc, review) },
        writeDeviceAlarms, developer, savedReady,
    ) { i, write, dev, ready ->
        if (!ready) return@combine null
        val address = ((if (i.s.isRunning) i.s.target else i.saved) as? Target.Ble)?.address
        mapDeviceUiState(i.s, i.saved, i.local, i.scan, scan.lastRssi(address), companion.supported, text, write, dev, nameOf).copy(handOffReview = i.review)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private data class Inputs(val s: SurveyState, val saved: Target?, val local: DeviceLocal, val scan: ScanUiState, val review: Boolean)

    init {
        viewModelScope.launch {
            // runCatching: a storage hiccup must not hold the screen open forever; null just shows the pairing card.
            saved.value = runCatchingCancellable { memory.savedTarget() }.getOrNull()
            savedReady.value = true
        }
        // New detector: load what the app last wrote to it, drop overrides of the previous one.
        viewModelScope.launch {
            survey.map { it.device?.storageKey }.distinctUntilChanged().collect { serial ->
                if (serial == null) return@collect
                val mem = memory.display(serial)
                local.update { it.copy(serial = serial, brightness = mem.brightness, autoOffS = mem.autoOffS, soundOn = null, vibrationOn = null) }
            }
        }
        // A detector that can report its settings: read them once per connection (one batch read).
        viewModelScope.launch {
            survey.map { s -> s.device?.storageKey?.takeIf { s.isRunning && s.link.state == LinkState.CONNECTED && s.device?.has(Capability.SETTINGS_BACKUP) == true } }
                .distinctUntilChanged()
                .collect { key -> if (key != null && local.value.settingsKey != key) refreshSettings() }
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

    /**
     * Reads the detector's settings: a plain typed read when it can report them ([Capability.SETTINGS_BACKUP]);
     * otherwise through the engine, which reads the registers as part of writing the backup alarms.
     */
    fun readSettings() {
        if (has(Capability.SETTINGS_BACKUP)) {
            return run(DeviceCommand.READ_SETTINGS) { readTyped().map { text.get(R.string.ft_dev_settings_read) } }
        }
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
        if (seconds !in state.value?.features?.displayOffChoices.orEmpty()) return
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
        runCatchingCancellable { memory.saveDisplay(serial, next) }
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

    // ---- detector-side settings (typed commands; every write is read back by the driver) -------------------------

    private fun has(c: Capability): Boolean = survey.value.device?.has(c) == true

    /** Typed read into [DeviceLocal.settings]. */
    private suspend fun readTyped(): Result<DetectorSettings> {
        val key = survey.value.device?.storageKey
        return commands.executeDetector(DetectorCommand.ReadDeviceSettings).onSuccess { st ->
            local.update { it.copy(settings = st, settingsKey = key) }
        }
    }

    /** Re-reads after a write so the screen shows what the detector kept (failures keep the old values). */
    private suspend fun refreshSettings() {
        if (has(Capability.SETTINGS_BACKUP)) readTyped()
    }

    /** Runs a typed write, then refreshes the settings shown. */
    private fun write(cmd: DeviceCommand = DeviceCommand.WRITE_SETTINGS, ok: () -> String, block: suspend () -> Result<*>) = run(cmd) {
        block().map { refreshSettings(); ok() }
    }

    /** Screen on/off now (live state; the detector's auto-off still applies). */
    fun setScreenOn(on: Boolean) = write(ok = { text.get(if (on) R.string.ft_dev_screen_on else R.string.ft_dev_screen_off) }) {
        commands.executeDetector(DetectorCommand.SetDisplay(on = on))
    }

    fun setBacklight(on: Boolean) = write(ok = { text.get(if (on) R.string.ft_dev_backlight_on else R.string.ft_dev_backlight_off) }) {
        commands.executeDetector(DetectorCommand.SetDisplay(backlightOn = on))
    }

    fun setOrientation(o: DeviceOrientationUi) = write(ok = { text.get(R.string.ft_dev_orientation_set) }) {
        commands.executeDetector(DetectorCommand.SetDisplay(orientation = DisplayOrientation.valueOf(o.name)))
    }

    /** Which events beep / vibrate (null = leave unchanged). */
    fun setSignals(sound: Set<DeviceSignal>?, vibration: Set<DeviceSignal>?) = write(ok = { text.get(R.string.ft_dev_signals_set) }) {
        commands.executeDetector(DetectorCommand.SetAlertSources(sound?.let(::sourcesOf), vibration?.let(::sourcesOf)))
            .also { if (it.isSuccess) commands.refreshDeviceAlarms() }
    }

    /**
     * One detector alarm level (app units). The other level of the pair is sent unchanged, so the driver can check
     * level 1 ≤ level 2. Dose-rate levels are refused while FieldTick writes them from its own thresholds.
     */
    fun setAlarmLevel(q: DeviceAlarmQuantity, level: Int, value: Double) {
        if (q == DeviceAlarmQuantity.DOSE_RATE && writeDeviceAlarms.value) {
            val msg = text.get(R.string.ft_dev_alarm_managed)
            local.update { it.copy(lastResult = msg) }
            return emit(msg)
        }
        val c = state.value?.controls ?: return emit(text.get(R.string.ft_dev_alarm_unknown))
        val pair = listOf(c.alarm(q, 1), c.alarm(q, 2))
        if (level !in 1..2 || pair.any { it == null }) return emit(text.get(R.string.ft_dev_alarm_unknown))
        val levels = pair.map { it!! }.toMutableList().also { it[level - 1] = value }
        val patch = when (q) {
            DeviceAlarmQuantity.DOSE_RATE -> DeviceAlarmSettings(doseRateLevelsMicroSvH = levels)
            DeviceAlarmQuantity.DOSE -> DeviceAlarmSettings(doseLevelsMicroSv = levels)
            DeviceAlarmQuantity.COUNT_RATE -> DeviceAlarmSettings(countRateLevelsCps = levels)
        }
        write(ok = { text.get(R.string.ft_dev_alarm_level_set) }) {
            commands.executeDetector(DetectorCommand.WriteDeviceAlarms(patch)).also { if (it.isSuccess) commands.refreshDeviceAlarms() }
        }
    }

    fun setDoseUnit(u: DeviceDoseUnitUi) = write(ok = { text.get(R.string.ft_dev_units_set) }) {
        commands.executeDetector(DetectorCommand.SetDeviceUnits(dose = DoseUnit.valueOf(u.name)))
    }

    fun setCountUnit(u: DeviceCountUnitUi) = write(ok = { text.get(R.string.ft_dev_units_set) }) {
        commands.executeDetector(DetectorCommand.SetDeviceUnits(countRate = CountRateUnit.valueOf(u.name)))
    }

    fun setLanguage(tag: String) = write(ok = { text.get(R.string.ft_dev_language_set) }) {
        commands.executeDetector(DetectorCommand.SetDeviceLanguage(tag))
    }

    /** The user confirmed: turn the detector off (expected disconnect armed by the engine). */
    fun powerOff() = run(DeviceCommand.POWER_OFF) {
        commands.powerOffDetector().map {
            // Keep showing this detector so Connect is one tap away.
            saved.value = survey.value.target ?: saved.value
            text.get(R.string.ft_dev_powered_off)
        }
    }

    /** Reads a snapshot (serial included: a personal backup) and hands it to the route to save. */
    fun exportSettings() = run(DeviceCommand.EXPORT_SETTINGS) {
        commands.executeDetector(DetectorCommand.ReadSettingsSnapshot).map { snap ->
            val id = snap.identity
            val day = java.time.Instant.ofEpochMilli(snap.takenAtWallMs.takeIf { it > 0 } ?: now()).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
            val name = "fieldtick-${id.model.ifBlank { id.driverId }}-${id.serial.takeLast(6)}-$day.fieldtick-settings.json".replace(Regex("[^A-Za-z0-9._-]"), "_")
            exportChannel.trySend(SettingsExport(name, snap.toJson(includeSerial = true)))
            text.get(R.string.ft_dev_settings_read)
        }
    }

    /** The route saved the export. */
    fun onExportSaved(ok: Boolean, error: String? = null) =
        emit(if (ok) text.get(R.string.ft_dev_export_saved) else failure(error?.let(::IllegalStateException)))

    /** A settings file was picked: parse it, read the detector and show the per-field preview. */
    fun previewRestore(fileText: String, source: String) {
        val snap = DeviceSettingsSnapshot.parse(fileText)
        if (snap == null) {
            val msg = text.get(R.string.ft_dev_import_invalid)
            local.update { it.copy(lastResult = msg) }
            return emit(msg)
        }
        run(DeviceCommand.RESTORE_SETTINGS) {
            readTyped().map { current ->
                val device = survey.value.device ?: error("not connected")
                val label = listOf(snap.identity.model, snap.identity.serial).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { source }
                val pending = buildRestorePreview(
                    snap, current.toValues(), device, managedKeys(writeDeviceAlarms.value, device.capabilities), label,
                    text.get(R.string.ft_dev_restore_managed_note),
                )
                local.update { it.copy(restore = pending, restoreResult = null) }
                text.get(R.string.ft_dev_settings_read)
            }
        }
    }

    /** Restores the previewed file ([includeCalibration] only when offered and confirmed twice in the dialog). */
    fun confirmRestore(includeCalibration: Boolean) {
        val pending = local.value.restore ?: return
        val calibration = includeCalibration && pending.preview.calibrationOffered
        local.update { it.copy(restore = null) }
        run(DeviceCommand.RESTORE_SETTINGS) {
            val snap = pending.snapshot.copy(values = pending.snapshot.values - pending.skipKeys)
            commands.executeDetector(
                DetectorCommand.RestoreSettings(snap, SettingGroup.RESTORABLE, includeCalibration = calibration, confirmCalibration = calibration),
            ).map { r ->
                if (r.results.any { it.status == RestoreStatus.WRITTEN && (it.group == SettingGroup.ALARMS || it.group == SettingGroup.SOUND) }) {
                    commands.refreshDeviceAlarms()
                }
                refreshSettings()
                local.update { it.copy(restoreResult = restoreResultOf(r)) }
                if (r.ok) text.get(R.string.ft_dev_restore_done, r.written) else text.get(R.string.ft_dev_restore_problems, r.written, r.problems.size)
            }
        }
    }

    fun dismissRestore() = local.update { it.copy(restore = null) }

    fun dismissRestoreResult() = local.update { it.copy(restoreResult = null) }

    /** Developer mode: raw register write (confirmed in the dialog), read back by the driver. */
    fun writeRegister(address: Long, value: Long) = run(DeviceCommand.WRITE_REGISTER) {
        commands.executeDetector(DetectorCommand.WriteRegister(address, value, confirm = true)).map { w ->
            local.update { it.copy(lastRegisterWrite = RegisterWriteUi(w.address, w.name, w.before, w.written, w.readBack, w.verified)) }
            refreshSettings()
            text.get(if (w.verified) R.string.ft_dev_register_written else R.string.ft_dev_register_not_kept)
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
            runCatchingCancellable { memory.forget() }
            if (address != null) runCatchingCancellable { companion.disassociate(address) }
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
        return Target.Ble(address, scan.nameOf(address) ?: address, scan.driverOf(address) ?: DEFAULT_DRIVER)
    }

    /** Starts (or switches) the survey to [target]. */
    fun connect(target: Target) {
        scan.stop()
        try {
            commands.start(target)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // e.g. ForegroundServiceStartNotAllowedException when the app is not in the foreground.
            scan.setConnecting(null)
            emit(text.get(R.string.ft_setup_survey_start_failed))
            return
        }
        saved.value = target
        scan.setConnecting(null)
        local.update { it.copy(lastResult = null) }
        val name = when (target) {
            is Target.Ble -> target.name
            is Target.Usb -> target.name
            is Target.Spp -> target.name
            is Target.Lan -> target.name
            is Target.Audio -> target.label.ifBlank { target.inputName }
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
        val ok = address != null && companion.supported && runCatchingCancellable { companion.isAssociated(address) }.getOrDefault(false)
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
                    developerMode = g.uiPrefs.prefs.map { it.developerMode },
                    nameOf = g::detectorName,
                )
            }
        }
    }
}
