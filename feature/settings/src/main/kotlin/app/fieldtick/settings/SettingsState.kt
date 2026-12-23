package app.fieldtick.settings

import androidx.compose.runtime.Immutable
import app.fieldtick.model.AppSettings
import app.fieldtick.model.LinkState
import app.fieldtick.model.SoundMode
import app.fieldtick.settings.logic.DeviceSignal

/** Destinations inside the settings area. The host app owns the back stack. */
enum class SettingsDestination {
    ROOT, ALARMS, SOUND, DISPLAY, WATCH, MAP, SHARING, BACKUP, DEVICE, DIAGNOSTICS, PERMISSIONS, ABOUT,
}

// ---------------------------------------------------------------------------------------------
// Settings (top level + sections)
// ---------------------------------------------------------------------------------------------

@Immutable
data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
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

@Immutable
data class TtsUiState(
    val ready: Boolean = false,
    val engines: List<TtsEngineOption> = emptyList(),
    /** Package of the engine currently used, null = system default. */
    val selectedEngine: String? = null,
    val languages: List<TtsLanguageOption> = emptyList(),
    /** Whether Czech or Slovak speech works with the current engine. */
    val czechOrSlovakAvailable: Boolean = false,
    /** Whether the F-Droid client (or a browser) can open the RHVoice page; hides the hint button if false. */
    val canOpenRhVoice: Boolean = true,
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
)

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
)

/**
 * Which detector controls exist (from the driver's capabilities; never from the detector brand). Default: all,
 * as for a RadiaCode, so previews and screens without a connected detector look as before.
 */
@Immutable
data class DeviceFeatures(
    /** Display brightness levels; null = no brightness control. */
    val brightnessLevels: IntRange? = 0..9,
    /** Display auto-off choices, seconds; empty = no auto-off control. */
    val displayOffChoices: List<Int> = listOf(5, 10, 15, 30),
    val sound: Boolean = true,
    val vibration: Boolean = true,
    /** Per-event sound/vibration sources (clicks, alarms …). */
    val alertSources: Boolean = true,
    /** The detector's own alarm levels (backup alarms). */
    val deviceAlarms: Boolean = true,
    val locator: Boolean = true,
    val timeSync: Boolean = true,
    val doseReset: Boolean = true,
    val spectrumReset: Boolean = true,
    /** "Detector details" (diagnostics, firmware) is available. */
    val details: Boolean = true,
) {
    val display: Boolean get() = brightnessLevels != null || displayOffChoices.isNotEmpty()

    companion object {
        /** A detector with none of the optional controls. */
        val NONE = DeviceFeatures(
            brightnessLevels = null, displayOffChoices = emptyList(), sound = false, vibration = false, alertSources = false,
            deviceAlarms = false, locator = false, timeSync = false, doseReset = false, spectrumReset = false, details = false,
        )
    }
}

/** [vendorLabel]: the driver's display name, shown as a chip (several detector families can be in range). */
@Immutable
data class FoundDetector(val address: String, val name: String, val rssiDbm: Int?, val vendorLabel: String? = null, val driverId: String? = null)

@Immutable
data class ScanUiState(
    val scanning: Boolean = false,
    val devices: List<FoundDetector> = emptyList(),
    /** Address being connected to, null = none. */
    val connectingAddress: String? = null,
    val error: String? = null,
)

enum class DeviceCommand { LOCATOR, SYNC_TIME, RESET_DOSE, RESET_SPECTRUM, WRITE_SETTINGS, READ_SETTINGS }

@Immutable
data class DeviceUiState(
    val link: LinkState = LinkState.DISCONNECTED,
    /** True for the built-in simulator. */
    val simulated: Boolean = false,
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
    /** Command currently executing (shows a progress indicator on that row). */
    val busy: DeviceCommand? = null,
    /** Result line of the last command, e.g. "Time synchronised". */
    val lastResult: String? = null,
    val scan: ScanUiState = ScanUiState(),
    /** The detector is associated through CompanionDeviceManager. */
    val companionAssociated: Boolean = false,
    /** Whether the device supports CDM association at all. */
    val companionSupported: Boolean = true,
)

// ---------------------------------------------------------------------------------------------
// Diagnostics
// ---------------------------------------------------------------------------------------------

enum class LogLevel { DEBUG, INFO, WARN, ERROR }

@Immutable
data class LogLine(val wallMs: Long, val level: LogLevel, val tag: String, val message: String)

@Immutable
data class CaptureFile(val name: String, val sizeBytes: Long, val modifiedWallMs: Long)

@Immutable
data class DiagnosticsUiState(
    val log: List<LogLine> = emptyList(),
    /** Count per DATA_BUF record type, e.g. "RealTimeData" → 1234. */
    val recordCounts: Map<String, Int> = emptyMap(),
    val captures: List<CaptureFile> = emptyList(),
    val capturing: Boolean = false,
    val simulatorEnabled: Boolean = false,
    val developerMode: Boolean = false,
    val exportingBundle: Boolean = false,
    val packetsPerSecond: Double? = null,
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
data class SetupItemState(val item: SetupItem, val status: SetupStatus, val detail: String? = null)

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
