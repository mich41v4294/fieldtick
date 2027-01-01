package app.fieldtick.settings

import androidx.compose.runtime.Immutable
import app.fieldtick.model.AppSettings
import app.fieldtick.model.LinkState
import app.fieldtick.model.SoundMode
import app.fieldtick.settings.logic.DeviceSignal

/** Destinations inside the settings area. The host app owns the back stack. */
enum class SettingsDestination {
    ROOT, ALARMS, SOUND, DISPLAY, WATCH, MAP, SHARING, PRIVACY, BACKUP, DEVICE, INTEGRATIONS, GROUP, PRINTERS, NOTIFICATIONS, DIAGNOSTICS, PERMISSIONS, ABOUT,
}

// ---------------------------------------------------------------------------------------------
// Settings (top level + sections)
// ---------------------------------------------------------------------------------------------

@Immutable
data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    /** True while the foreground survey is running; Sound settings uses it to offer a clear stop flow. */
    val surveyRunning: Boolean = false,
    /** The sound sample currently being previewed (Sound screen); null when nothing plays. */
    val audition: AuditionUiState? = null,
    val tts: TtsUiState = TtsUiState(),
    val watch: WatchLinkUiState = WatchLinkUiState(),
    val backup: BackupUiState = BackupUiState(),
    /** One-line detector summary for the "Detector" row; null = none paired. */
    val detectorSummary: DetectorSummary? = null,
    /** Number of setup checklist items still needing attention (0 = all good). */
    val setupIssues: Int = 0,
    /** Summary for the "Offline maps" row, e.g. downloaded regions; null = none. */
    val offlineMaps: OfflineMapsSummary? = null,
    val appVersion: String = "",
    /** A staged backup restore waits for a restart (banner on the root and Backup screens). */
    val pendingRestore: PendingRestoreUi = PendingRestoreUi.NONE,
    /** BLOCKED: newest data recorded after staging (that applying the restore would remove), epoch ms. */
    val pendingRestoreBlockedAtMs: Long? = null,
    /** What the connected (or last known) detector supports of the detector-dependent settings. */
    val detector: DetectorContextUi = DetectorContextUi(),
    /** One-line integrations summary for the "Integrations" row (null = Off). */
    val integrationsSummary: String? = null,
    /** Show the one-time "Found a problem? Report it on GitHub" tip card at the top of the root list. */
    val showFeedbackTip: Boolean = false,
    /** The online / privacy switches gathered on the Privacy screen (each is stored where it always was). */
    val privacy: PrivacyUiState = PrivacyUiState(),
)

/**
 * The privacy switches. They are not new settings: [onlinePlaceSearch] is `mapOnlineSearch`, [rawCapture] is
 * `rawCapture`, [crashPrompt] is `crashPrompt` and [groupLan] is `group.transportLan`; the screen only gathers them.
 */
@Immutable
data class PrivacyUiState(
    /** Map search may ask an online geocoder (sends the typed text and the rough map centre). */
    val onlinePlaceSearch: Boolean = true,
    /** Detector frames are written to a file on the phone (debugging); nothing is sent anywhere. */
    val rawCapture: Boolean = false,
    /** After a crash, ask whether to report it (nothing is sent unless the user chooses to). */
    val crashPrompt: Boolean = true,
    /** Group mode may look for friends on the local network. */
    val groupLan: Boolean = true,
)

/** What a sound preview ("audition") on the Sound screen is. */
enum class AuditionKind {
    /** A few seconds of a [AuditionUiState.mode] sound mode. */
    SOUND_MODE,
}

/** Whether the running preview sounds right now or waits for the user. */
enum class AuditionPhase { PLAYING, PAUSED }

/**
 * A sound sample being previewed from the Sound screen. The play button of the [mode] row shows
 * the [phase]; null [SettingsUiState.audition] means nothing is previewing.
 */
@Immutable
data class AuditionUiState(
    val kind: AuditionKind,
    /** The sound mode being previewed ([AuditionKind.SOUND_MODE] only). */
    val mode: SoundMode? = null,
    val phase: AuditionPhase = AuditionPhase.PLAYING,
)

/**
 * Availability of a detector-dependent feature (the host computes it from the driver's capabilities; this module
 * never knows detector brands). UNKNOWN: no detector connected or remembered yet.
 */
enum class FeatureAvailabilityUi { AVAILABLE, PARTIAL, UNSUPPORTED, UNKNOWN }

/** Parts of detector-dependent features, for "what is / isn't supported" lists (same names as the driver layer). */
enum class DetectorPartUi { DOSE_RATE_LEVELS, DOSE_LEVELS, COUNT_RATE_LEVELS, CLICKS_OFF, ALARM_SOUND, ALARM_VIBRATION, BATTERY_LEVEL, SPECTRUM }

@Immutable
data class FeatureStateUi(
    val availability: FeatureAvailabilityUi = FeatureAvailabilityUi.UNKNOWN,
    val supported: List<DetectorPartUi> = emptyList(),
    val missing: List<DetectorPartUi> = emptyList(),
)

/** The detector the settings refer to: connected, else the last one connected, else none ([name] null). */
@Immutable
data class DetectorContextUi(
    /** Display name from the driver ("RadiaCode RC-110", "Raysid"); null = no detector known. */
    val name: String? = null,
    val connected: Boolean = false,
    /** "Write alarms to the detector". */
    val backupAlarms: FeatureStateUi = FeatureStateUi(),
    /** Dose-rate levels the backup write stores (µSv/h, clamped to the detector's range); empty = unknown. */
    val backupLevelsMicroSvH: List<Double> = emptyList(),
    val batteryAlarm: FeatureStateUi = FeatureStateUi(),
)

/** State of a staged backup restore (see the host's `PendingRestore`). */
enum class PendingRestoreUi {
    NONE,

    /** Applied at the next restart. */
    PENDING,

    /** Not applied: data was recorded after it was staged; needs "Apply anyway" or "Discard". */
    BLOCKED,
}

@Immutable
data class DetectorSummary(val model: String, val serial: String, val link: LinkState, val batteryPct: Int? = null)

@Immutable
data class OfflineMapsSummary(val regions: Int, val totalBytes: Long)

@Immutable
data class TtsEngineOption(val packageName: String, val label: String)

@Immutable
data class TtsLanguageOption(
    /** BCP-47 tag, e.g. "cs-CZ". */
    val tag: String,
    /** Localised display name, e.g. "Čeština (Česko)". */
    val displayName: String,
    /** Voice data is installed and usable right now. */
    val available: Boolean = true,
    /** The engine supports it but voice data must be downloaded first. */
    val needsDownload: Boolean = false,
)

/** Phrase languages FieldTick speaks. */
enum class TtsVoiceLanguage(val tag: String) { EN("en"), CS("cs"), SK("sk") }

/** Where a suggested speech engine is installed from. */
enum class TtsStore { PLAY, F_DROID }

/** "Install [name] from [store]". */
@Immutable
data class TtsInstallOptionUi(val packageName: String, val name: String, val store: TtsStore)

/**
 * Speech-language guidance, computed from what the installed engines report (never a fixed engine list). Settings ›
 * Sound and the setup checklist render the same value.
 */
@Immutable
sealed interface TtsGuidanceUi {
    /** Engines not asked yet. */
    data object Checking : TtsGuidanceUi

    /** [engineLabel] (the engine in use) speaks [language]. */
    data class Ready(val language: TtsVoiceLanguage, val engineLabel: String) : TtsGuidanceUi

    /** The engine in use knows [language], but its voice isn't downloaded. */
    data class Download(val language: TtsVoiceLanguage, val engineLabel: String, val enginePackage: String) : TtsGuidanceUi

    /**
     * Another installed engine ([candidate]) has [language] ([candidateReady]) or offers it as a download.
     * [currentCanDownload]: downloading the voice in the engine in use ([currentLabel]) is an option too.
     */
    data class SwitchEngine(
        val language: TtsVoiceLanguage,
        val candidate: TtsEngineOption,
        val candidateReady: Boolean,
        val currentLabel: String?,
        val currentCanDownload: Boolean,
    ) : TtsGuidanceUi

    /** No installed engine has [language]. [installed] = labels of the engines checked (empty = none installed). */
    data class InstallEngine(
        val language: TtsVoiceLanguage,
        val installed: List<String>,
        val options: List<TtsInstallOptionUi>,
    ) : TtsGuidanceUi

    /** The engines didn't answer. */
    data class Unknown(val language: TtsVoiceLanguage) : TtsGuidanceUi
}

@Immutable
data class TtsUiState(
    val ready: Boolean = false,
    val engines: List<TtsEngineOption> = emptyList(),
    /** Package of the engine currently used, null = system default. */
    val selectedEngine: String? = null,
    val languages: List<TtsLanguageOption> = emptyList(),
    /** What to do so that the wanted speech language is spoken (from the engines actually installed). */
    val guidance: TtsGuidanceUi = TtsGuidanceUi.Checking,
    /** Language actually used when [AudioConfig.ttsLanguageTag] is unavailable (fallback). */
    val effectiveLanguage: String? = null,
    val error: String? = null,
)

enum class WatchLinkStatus {
    /** Data Layer unavailable (Play services missing / no permission). */
    UNAVAILABLE,
    /** No paired watch node visible. */
    NO_WATCH,
    /** Watch visible but the FieldTick watch app isn't installed. */
    APP_NOT_INSTALLED,
    /** Watch app installed; last ping not answered. */
    UNREACHABLE,
    CONNECTED,
    PINGING,
}

@Immutable
data class WatchLinkUiState(
    val status: WatchLinkStatus = WatchLinkStatus.NO_WATCH,
    val watchName: String? = null,
    /** Round trip of the last successful ping, ms. */
    val lastPingRttMs: Long? = null,
    /** Wall time of the last message from the watch. */
    val lastSeenWallMs: Long? = null,
    val framesSent: Int = 0,
    val lastError: String? = null,
    /** Name of the FieldTick watch face installed on the watch, when it has said (null = none or not known). */
    val installedFace: String? = null,
) {
    /** The "Watch faces" row needs a watch with the FieldTick app on it; without one there is nothing to open. */
    val showsWatchFaces: Boolean
        get() = status == WatchLinkStatus.CONNECTED || status == WatchLinkStatus.UNREACHABLE || status == WatchLinkStatus.PINGING
}

enum class BackupStatus { IDLE, RUNNING, SUCCEEDED, FAILED }

@Immutable
data class BackupEntry(val id: String, val name: String, val createdWallMs: Long, val sizeBytes: Long)

/** Where the last backup went. */
enum class BackupTargetKind { SHARE, FILE, FOLDER, DRIVE }

@Immutable
data class LastBackupUi(
    val wallMs: Long,
    val sizeBytes: Long? = null,
    val kind: BackupTargetKind,
    /** App shared to ("Drive"), file or folder name; null = unknown. */
    val label: String? = null,
)

/** A local backup task in progress (share, save, restore). */
enum class LocalBackupTask { SHARE, SAVE, RESTORE }

@Immutable
data class BackupProgressUi(
    val task: LocalBackupTask,
    /** 0..1, null = indeterminate (building the ZIP). */
    val progress: Float? = null,
)

/** Why automatic folder backup can't run. */
enum class FolderIssue {
    /** The picked folder's app doesn't let FieldTick create files there (typical for Google Drive). */
    UNSUPPORTED,
    ACCESS_LOST,
    FAILED,
}

@Immutable
data class FolderBackupUi(
    val folderName: String,
    val daily: Boolean = true,
    val afterSession: Boolean = false,
    val chargingOnly: Boolean = false,
    val keep: Int = 10,
    val lastRunWallMs: Long? = null,
)

@Immutable
data class BackupUiState(
    /** Most recent backup over all routes (share, file, folder, Drive). */
    val last: LastBackupUi? = null,
    /** Days since the last backup when a reminder is due; [REMINDER_NEVER] = no backup yet; null = no reminder. */
    val reminderDays: Int? = null,
    /** Remind after this many days without a backup (0 = off). */
    val reminderAfterDays: Int = 7,
    val progress: BackupProgressUi? = null,
    /** Automatic folder backup; null = not set up. */
    val folder: FolderBackupUi? = null,
    /** Problem of the automatic folder backup (or of the folder just picked); null = fine. */
    val folderIssue: FolderIssue? = null,
    /** Name of the folder [folderIssue] is about (picked but refused), if known. */
    val folderIssueName: String? = null,
    val folderIssueDetail: String? = null,
    /** An OAuth client id is configured in this build; only then the advanced Drive sync is offered. */
    val driveConfigured: Boolean = false,
    /** Connected Google account (email), null = not connected. */
    val account: String? = null,
    val status: BackupStatus = BackupStatus.IDLE,
    val lastBackupWallMs: Long? = null,
    val lastError: String? = null,
    val backups: List<BackupEntry> = emptyList(),
    val loadingList: Boolean = false,
    /** Drive: periodic backup enabled. */
    val autoBackup: Boolean = false,
) {
    /** A local share/save/restore is running. */
    val localBusy: Boolean get() = progress != null

    companion object {
        const val REMINDER_NEVER = -1
    }
}

// ---------------------------------------------------------------------------------------------
// Device
// ---------------------------------------------------------------------------------------------

@Immutable
data class DetectorIdentityUi(
    val model: String,
    val serial: String,
    /** e.g. "4.15". */
    val firmware: String,
    val firmwareBuild: String? = null,
    val bootloader: String? = null,
    /** Where the record layouts came from, e.g. "device", "bundled 4.15". */
    val configSource: String? = null,
    /** BLE address. */
    val address: String? = null,
)

/** Read-back values of the detector's own settings; null field = not read yet. */
@Immutable
data class DeviceControlsUi(
    val brightness: Int? = null,
    val displayOffSeconds: Int? = null,
    val soundOn: Boolean? = null,
    val vibrationOn: Boolean? = null,
    val soundSignals: Set<DeviceSignal>? = null,
    val vibrationSignals: Set<DeviceSignal>? = null,
    /** Dose-rate alarm thresholds stored on the detector, µSv/h. */
    val deviceAlarm1MicroSvH: Double? = null,
    val deviceAlarm2MicroSvH: Double? = null,
    /** Accumulated-dose alarm thresholds stored on the detector, µSv. */
    val doseAlarm1MicroSv: Double? = null,
    val doseAlarm2MicroSv: Double? = null,
    /** Count-rate alarm thresholds stored on the detector, cps. */
    val countAlarm1Cps: Double? = null,
    val countAlarm2Cps: Double? = null,
    /** Screen / backlight on right now (live state). */
    val displayOn: Boolean? = null,
    val backlightOn: Boolean? = null,
    val orientation: DeviceOrientationUi? = null,
    /** Units the detector shows on its own screen. */
    val doseUnit: DeviceDoseUnitUi? = null,
    val countUnit: DeviceCountUnitUi? = null,
    /** BCP-47 tag of the detector's menu language. */
    val language: String? = null,
    /** Read-only values whose encoding isn't documented (register name → value as read). */
    val vendorValues: Map<String, String> = emptyMap(),
) {
    fun alarm(q: DeviceAlarmQuantity, level: Int): Double? = when (q) {
        DeviceAlarmQuantity.DOSE_RATE -> if (level == 1) deviceAlarm1MicroSvH else deviceAlarm2MicroSvH
        DeviceAlarmQuantity.DOSE -> if (level == 1) doseAlarm1MicroSv else doseAlarm2MicroSv
        DeviceAlarmQuantity.COUNT_RATE -> if (level == 1) countAlarm1Cps else countAlarm2Cps
    }
}

enum class DeviceOrientationUi { AUTO, RIGHT, LEFT }
enum class DeviceDoseUnitUi { SIEVERT, ROENTGEN }
enum class DeviceCountUnitUi { CPS, CPM }
enum class DeviceAlarmQuantity { DOSE_RATE, DOSE, COUNT_RATE }

/** Allowed alarm levels in app units (µSv/h, µSv, cps); [resolution] is the device's step. */
@Immutable
data class DeviceAlarmRangeUi(val min: Double, val max: Double, val resolution: Double)

enum class RestoreRowAction { WRITE, UNCHANGED, SKIP }
enum class RestoreRowStatus { UNCHANGED, WRITTEN, MISMATCH, FAILED, SKIPPED }

/** One field of a restore preview or result. [key] is the stable snapshot key (e.g. "display.brightness"). */
@Immutable
data class RestoreRowUi(
    val key: String,
    val current: String?,
    val target: String,
    val action: RestoreRowAction,
    /** After the restore; null in the preview. */
    val status: RestoreRowStatus? = null,
    val note: String? = null,
)

/** A settings file opened for restore, compared with the connected detector. */
@Immutable
data class DeviceRestorePreviewUi(
    /** Model and serial (or file name) of where the settings came from. */
    val source: String,
    val takenAtWallMs: Long,
    val rows: List<RestoreRowUi>,
    /** The file holds the calibration of *this* unit and the detector can take it back. */
    val calibrationOffered: Boolean = false,
    val calibrationRows: List<RestoreRowUi> = emptyList(),
) {
    val changes: Int get() = rows.count { it.action == RestoreRowAction.WRITE }
}

@Immutable
data class DeviceRestoreResultUi(val rows: List<RestoreRowUi>) {
    val written: Int get() = rows.count { it.status == RestoreRowStatus.WRITTEN }
    val problems: List<RestoreRowUi> get() = rows.filter { it.status == RestoreRowStatus.MISMATCH || it.status == RestoreRowStatus.FAILED }
    val skipped: Int get() = rows.count { it.status == RestoreRowStatus.SKIPPED }
}

/** Result of a developer register write. Values are raw u32. */
@Immutable
data class RegisterWriteUi(
    val address: Long,
    val name: String,
    val before: Long?,
    val written: Long,
    val readBack: Long?,
    val verified: Boolean,
)

/**
 * Which detector controls exist, from the driver's capabilities (never from the detector brand). The
 * defaults are the controls of the screen before capability gating (a RadiaCode's basic set), so previews
 * and screens without a connected detector look as before; the newer controls default to off.
 */
@Immutable
data class DeviceFeatures(
    /** Display brightness levels; null = no brightness control. */
    val brightnessLevels: IntRange? = 0..9,
    /** Display auto-off choices, seconds, in the device's order; empty = no auto-off control. */
    val displayOffChoices: List<Int> = listOf(5, 10, 15, 30),
    val orientation: Boolean = false,
    /** The screen can be switched on/off now (live state). */
    val screenSwitch: Boolean = false,
    val backlightSwitch: Boolean = false,
    val sound: Boolean = true,
    val vibration: Boolean = true,
    /** Per-event sound/vibration sources (clicks, alarms …). */
    val alertSources: Boolean = true,
    /**
     * Per-event switches (clicks, button sounds, alarm sounds/vibration) through
     * [DeviceActions.onDeviceSignalsChange]. Off: the summary + "clicks off, alarms on" button only.
     */
    val alertSourceToggles: Boolean = false,
    /** The detector's own alarm levels (backup alarms). */
    val deviceAlarms: Boolean = true,
    /** Quantities whose detector alarm levels can be edited, with their limits. */
    val alarmLevels: Map<DeviceAlarmQuantity, DeviceAlarmRangeUi> = emptyMap(),
    /**
     * FieldTick writes the dose-rate levels from its own thresholds on every connect
     * (AlarmConfig.writeDeviceAlarms): show them read-only, or manual edits would be overwritten.
     */
    val doseRateManagedByApp: Boolean = false,
    val units: Boolean = false,
    /** Detector menu languages (BCP-47); empty = not switchable. */
    val languages: List<String> = emptyList(),
    val locator: Boolean = true,
    val timeSync: Boolean = true,
    val doseReset: Boolean = true,
    val spectrumReset: Boolean = true,
    /** "Detector details" (diagnostics, firmware) is available. */
    val details: Boolean = true,
    /** Settings backup file + restore. */
    val backup: Boolean = false,
    /** The energy calibration can be restored (still needs the user's explicit opt-in per restore). */
    val calibrationRestore: Boolean = false,
    val powerOff: Boolean = false,
    /** Developer register write (shown only in developer mode). */
    val registerWrite: Boolean = false,
) {
    val display: Boolean get() = brightnessLevels != null || displayOffChoices.isNotEmpty() || orientation || screenSwitch || backlightSwitch

    companion object {
        /** A detector with none of the optional controls. */
        val NONE = DeviceFeatures(
            brightnessLevels = null, displayOffChoices = emptyList(), sound = false, vibration = false, alertSources = false,
            deviceAlarms = false, locator = false, timeSync = false, doseReset = false, spectrumReset = false, details = false,
        )
    }
}

/** Transport of the detector shown on the Detector page. */
enum class DeviceTransport { BLUETOOTH, USB, NETWORK, AUDIO, SIMULATOR }

/** [vendorLabel]: the driver's display name, shown as a chip (several detector families can be in range). */
@Immutable
data class FoundDetector(
    val address: String,
    val name: String,
    val rssiDbm: Int?,
    val vendorLabel: String? = null,
    val driverId: String? = null,
    /** The driver that claimed this detector is still experimental (badge in the pickers). */
    val experimental: Boolean = false,
)

@Immutable
data class ScanUiState(
    val scanning: Boolean = false,
    val devices: List<FoundDetector> = emptyList(),
    /** Address being connected to, null = none. */
    val connectingAddress: String? = null,
    val error: String? = null,
)

enum class DeviceCommand {
    LOCATOR, SYNC_TIME, RESET_DOSE, RESET_SPECTRUM, WRITE_SETTINGS, READ_SETTINGS,
    POWER_OFF, EXPORT_SETTINGS, RESTORE_SETTINGS, WRITE_REGISTER,
}

@Immutable
data class DeviceUiState(
    val link: LinkState = LinkState.DISCONNECTED,
    /** True for the built-in simulator. */
    val simulated: Boolean = false,
    /** How the remembered/connected detector is reached; picks the transport icon. */
    val transport: DeviceTransport = DeviceTransport.BLUETOOTH,
    val identity: DetectorIdentityUi? = null,
    val batteryPct: Int? = null,
    val charging: Boolean? = null,
    val temperatureC: Double? = null,
    val rssiDbm: Int? = null,
    val reconnects: Int = 0,
    val incompleteBuffers: Int = 0,
    /** Age of the last reading, ms; null = none yet. */
    val lastDataAgeMs: Long? = null,
    val controls: DeviceControlsUi = DeviceControlsUi(),
    /** Controls this detector offers (capability-gated). */
    val features: DeviceFeatures = DeviceFeatures(),
    /** Vendor / driver name for display, e.g. "RadiaCode". */
    val vendor: String? = null,
    /** The detector reports no dose rate: µSv/h is estimated from the count rate. */
    val doseRateDerived: Boolean = false,
    /** Back from the vendor app with changed settings or firmware: offer the review in Detector details. */
    val handOffReview: Boolean = false,
    /** The detector was turned off from the app: explain how to get it back (its own button, then Connect). */
    val poweredOff: Boolean = false,
    /** Why connecting can't work here (resolved text, e.g. the MTU a KC761 needs); null = none. */
    val linkProblem: String? = null,
    /** USB OTG power notice shown for a USB-connected detector; null for other transports. */
    val usbBatteryDrainNotice: String? = null,
    /** Display name of the detector from its driver ("RadiaCode RC-110"); null = unknown. */
    val detectorName: String? = null,
    /** [features] come from a connected detector's capabilities (not the defaults): unsupported sections are listed. */
    val featuresKnown: Boolean = false,
    /** Command currently executing (shows a progress indicator on that row). */
    val busy: DeviceCommand? = null,
    /** Result line of the last command, e.g. "Time synchronised". */
    val lastResult: String? = null,
    val scan: ScanUiState = ScanUiState(),
    /** The detector is associated through CompanionDeviceManager. */
    val companionAssociated: Boolean = false,
    /** Whether the device supports CDM association at all. */
    val companionSupported: Boolean = true,
    /** A settings file waiting for the user's go-ahead (per-field preview). */
    val restorePreview: DeviceRestorePreviewUi? = null,
    /** Outcome of the last restore, until dismissed. */
    val restoreResult: DeviceRestoreResultUi? = null,
    /** Shows the developer section (register write). */
    val developerMode: Boolean = false,
    val lastRegisterWrite: RegisterWriteUi? = null,
    /** What the Live hero shows: the app-smoothed value or the detector's raw per-record value (an app setting). */
    val valueDisplay: app.fieldtick.model.ValueDisplay = app.fieldtick.model.ValueDisplay.SMOOTHED,
)

// ---------------------------------------------------------------------------------------------
// Diagnostics
// ---------------------------------------------------------------------------------------------

enum class LogLevel { DEBUG, INFO, WARN, ERROR }

@Immutable
data class LogLine(val wallMs: Long, val level: LogLevel, val tag: String, val message: String)

@Immutable
data class CaptureFile(val name: String, val sizeBytes: Long, val modifiedWallMs: Long)

/** One stored crash or ANR record (a local text file; never uploaded). */
@Immutable
data class CrashReportUi(
    val name: String,
    val timeMs: Long,
    val kind: app.fieldtick.model.crash.CrashKind,
    /** First line of the exception or exit description. */
    val summary: String,
    /** The record is stored on the paired watch (fetched on demand), not on this phone. */
    val fromWatch: Boolean = false,
)

@Immutable
data class DiagnosticsUiState(
    val log: List<LogLine> = emptyList(),
    /** Count per DATA_BUF record type, e.g. "RealTimeData" → 1234. */
    val recordCounts: Map<String, Int> = emptyMap(),
    val captures: List<CaptureFile> = emptyList(),
    val capturing: Boolean = false,
    val simulatorEnabled: Boolean = false,
    /** The simulator makes demo hotspots on its own (off: a steady background). */
    val simulatorHotspots: Boolean = false,
    val developerMode: Boolean = false,
    /** A debug build: the simulator fault tools (link loss, dose spike) are offered only there. */
    val debugBuild: Boolean = false,
    /** Offer detectors whose support is still experimental (on by default). */
    val experimentalDetectors: Boolean = true,
    val exportingBundle: Boolean = false,
    val packetsPerSecond: Double? = null,
    /** Live status of local broadcasts and MQTT publisher (null when not wired). */
    val integrationStatus: IntegrationsDiagnosticsUi? = null,
    /** Crash and ANR records stored on this phone, newest first. */
    val crashReports: List<CrashReportUi> = emptyList(),
    /** Offer a bug report on the next launch after a crash. */
    val crashPromptEnabled: Boolean = true,
    /** A crash report is being built for sharing. */
    val sharingCrashReports: Boolean = false,
)

// ---------------------------------------------------------------------------------------------
// Integrations (Local Broadcast API + MQTT / Home Assistant)
// ---------------------------------------------------------------------------------------------

enum class BroadcastModeUi { ALLOW_LIST, OPEN, PERMISSION }
enum class MqttProtoUi { V5, V3_1_1 }
enum class MqttTlsModeUi { SYSTEM_CA, CUSTOM_CA, PINNED_SHA256, NONE }
enum class MqttStatusUi { DISABLED, OFFLINE, CONNECTING, CONNECTED, BACKING_OFF, ERROR }

@Immutable
data class ReceiverAppOption(val packageName: String, val label: String)

@Immutable
data class IntegrationsDiagnosticsUi(
    val broadcastEnabled: Boolean = false,
    val broadcastSentCount: Long = 0,
    val broadcastRateLimitedCount: Long = 0,
    val broadcastLastError: String? = null,
    val mqttState: MqttStatusUi = MqttStatusUi.DISABLED,
    val mqttBrokerUri: String = "",
    val mqttPublishedCount: Long = 0,
    val mqttQueuedCount: Int = 0,
    val mqttDroppedCount: Long = 0,
    val mqttReconnectAttempt: Int = 0,
    val mqttDiscoveryPublished: Boolean = false,
    val mqttLastError: String? = null,
)

@Immutable
data class BroadcastSettingsUi(
    val enabled: Boolean = false,
    val mode: BroadcastModeUi = BroadcastModeUi.ALLOW_LIST,
    val allowedPackages: Set<String> = emptySet(),
    val minIntervalMs: Long = 1_000L,
    val emitReadings: Boolean = true,
    val emitAlarms: Boolean = true,
    val emitSessions: Boolean = true,
    val emitFinds: Boolean = false,
    val includeSerial: Boolean = false,
    val includeLocation: Boolean = false,
    val coarsenMeters: Int = 500,
)

@Immutable
data class MqttSettingsUi(
    val enabled: Boolean = false,
    val host: String = "",
    val port: Int = 8883,
    val protocol: MqttProtoUi = MqttProtoUi.V5,
    val tlsMode: MqttTlsModeUi = MqttTlsModeUi.SYSTEM_CA,
    val pinnedSha256: String = "",
    val usernameSet: Boolean = false,
    val passwordSet: Boolean = false,
    val customCaSet: Boolean = false,
    val clientId: String = "",
    val baseTopic: String = "",
    val qos: Int = 1,
    val retainState: Boolean = true,
    val minIntervalMs: Long = 1_000L,
    val publishReadings: Boolean = true,
    val publishAlarms: Boolean = true,
    val publishSessions: Boolean = true,
    val publishFinds: Boolean = false,
    val includeSerial: Boolean = false,
    val includeLocation: Boolean = false,
    val coarsenMeters: Int = 500,
    val haDiscoveryEnabled: Boolean = true,
    val haDiscoveryPrefix: String = "homeassistant",
    val haExpireAfterSeconds: Int = 120,
)

@Immutable
data class TestResultUi(val ok: Boolean, val detail: String)

@Immutable
data class IntegrationsUiState(
    val gloveMode: Boolean = false,
    val broadcast: BroadcastSettingsUi = BroadcastSettingsUi(),
    val mqtt: MqttSettingsUi = MqttSettingsUi(),
    val status: IntegrationsDiagnosticsUi = IntegrationsDiagnosticsUi(),
    val availableApps: List<ReceiverAppOption> = emptyList(),
    val localNetworkPermissionRequired: Boolean = false,
    val localNetworkPermissionGranted: Boolean = true,
    val testingBroadcast: Boolean = false,
    val broadcastTestResult: TestResultUi? = null,
    val testingMqtt: Boolean = false,
    val mqttTestResult: TestResultUi? = null,
    val forgettingMqtt: Boolean = false,
)

// ---------------------------------------------------------------------------------------------
// Permissions / onboarding
// ---------------------------------------------------------------------------------------------

enum class SetupItem {
    BLUETOOTH, NOTIFICATIONS, LOCATION, BATTERY_OPTIMISATION, LIVE_UPDATES, WATCH_FULL_SCREEN_ALARMS, WATCH_APP, TTS_LANGUAGE,
}

enum class SetupStatus {
    OK,
    NEEDS_ACTION,
    /** Optional, recommended but not required. */
    RECOMMENDED,
    /** Not applicable / cannot be checked automatically. */
    UNKNOWN,
}

@Immutable
data class SetupItemState(
    val item: SetupItem,
    val status: SetupStatus,
    val detail: String? = null,
    /** [SetupItem.TTS_LANGUAGE] only: rendered like Settings › Sound (text and buttons). */
    val tts: TtsGuidanceUi? = null,
)

@Immutable
data class PermissionsUiState(
    val items: List<SetupItemState> = SetupItem.entries.map { SetupItemState(it, SetupStatus.UNKNOWN) },
) {
    val pending: Int get() = items.count { it.status == SetupStatus.NEEDS_ACTION }
}

// ---------------------------------------------------------------------------------------------
// About
// ---------------------------------------------------------------------------------------------

@Immutable
data class AboutUiState(
    val versionName: String = "",
    val versionCode: Long = 0,
    val buildType: String = "",
    val gitSha: String? = null,
)

/** Sound modes in the order they are offered in the picker. */
internal val SoundModeOrder = listOf(SoundMode.MIXED, SoundMode.GEIGER, SoundMode.VARIO, SoundMode.ANOMALY_ONLY, SoundMode.OFF)
