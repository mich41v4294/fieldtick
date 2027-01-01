package app.fieldtick.settings

import androidx.compose.runtime.Stable
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AppSettings
import app.fieldtick.model.SoundMode
import app.fieldtick.settings.logic.DeviceSignal

/**
 * Side effects requested by the settings screens. Every method has a no-op default so previews,
 * tests and partial integrations only override what they support.
 *
 * Plain settings edits all go through [onSettingsChange] with the complete new [AppSettings];
 * the host persists it (debounce if needed — sliders only commit when released).
 */
/** What the speech-language guidance ([TtsGuidanceUi]) can ask for; shared by Settings › Sound and the setup checklist. */
@Stable
interface TtsGuidanceActions {
    /** null = system default engine. Not stored in AppSettings; the host persists it. */
    fun onSelectTtsEngine(packageName: String?) {}
    /** Ask the engine in use to download voice data for [languageTag] (falls back to the system TTS settings). */
    fun onInstallTtsVoice(languageTag: String) {}
    /** Open the store page of a speech engine. */
    fun onInstallTtsEngine(option: TtsInstallOptionUi) {}
    fun onOpenSystemTtsSettings() {}
    /** Ask the engines again (after the user came back from installing something). */
    fun onRecheckTts() {}
}

@Stable
/** The Quick Settings tiles the app offers. */
enum class QuickTile { SURVEY, MARK_FIND, CAR_MODE }

interface SettingsActions : TtsGuidanceActions {
    fun onSettingsChange(settings: AppSettings) {}
    /** A switch on the Privacy screen changed (stored in the UI preferences, see [PrivacyUiState]). */
    fun onPrivacyChange(next: PrivacyUiState) {}
    /** Opens a web page in the browser (the privacy policy on the Privacy screen). */
    fun onOpenUrl(url: String) {}
    fun onNavigate(destination: SettingsDestination) {}
    fun onBack() {}
    /**
     * "Restore defaults" of [page] was confirmed: the host puts that page's stored settings back to their defaults and offers
     * Undo for a while (see `RestoreDefaults`).
     */
    fun onRestoreDefaults(page: SettingsDestination) {}
    /** Open a GitHub page (bug form, feature form, detector form, issues list) in the browser. */
    fun onOpenFeedback(link: app.fieldtick.model.feedback.FeedbackLink) {}
    /** The user dismissed the one-time feedback tip (or used it). */
    fun onDismissFeedbackTip() {}

    // Alarms
    /** Play the earcon + phrase (+ watch haptic) of [level] so the user knows what it sounds like. */
    fun onTestAlarm(level: AlarmLevel) {}
    /** Vibrate this phone with the pattern of [level] (no sound, no watch), so the user can learn the patterns. */
    fun onTestVibration(level: AlarmLevel) {}

    // Sound & speech
    /** Play a few seconds of [mode] at the current volume. */
    fun onAuditionSound(mode: SoundMode) {}
    /** Pause the running sound sample (the Sound screen's play button turns into a resume). */
    fun onPauseAudition() {}
    /** Continue the sound sample paused by [onPauseAudition]. */
    fun onResumeAudition() {}
    /** Speak a sample announcement with the current TTS settings. */
    fun onTestVoice() {}
    /** Open RHVoice on F-Droid (Czech/Slovak voices for GrapheneOS). */
    fun onOpenRhVoice() {}
    /** Stop the running survey before playing a sound sample or test alarm. */
    fun onStopSurvey() {}

    // Watch
    fun onPingWatch() {}
    /** Open the Watch faces page of the watch app on the watch; the host shows what happened. */
    fun onOpenWatchFaces() {}
    /** Open the Play Store listing of the watch app on the watch (RemoteActivityHelper). */
    fun onInstallWatchApp() {}
    fun onOpenAppPermissions(packageName: String) {}

    // Map
    fun onOpenOfflineMaps() {}

    // Quick access (Display)
    /** Ask the system to add a Quick Settings tile (Android 13+; older versions get a hint). */
    fun onAddQuickTile(tile: QuickTile) {}
    /** Ask the launcher to pin the home-screen widget. */
    fun onAddHomeWidget() {}

    // Backup (no account needed)
    /** Build a backup ZIP and open the share sheet (Google Drive, Nextcloud, e-mail …). */
    fun onShareBackup() {}
    /** Cancel the running share/save/restore preparation. */
    fun onCancelBackupTask() {}
    /** Pick a folder (`ACTION_OPEN_DOCUMENT_TREE`) for automatic backups. */
    fun onChooseBackupFolder() {}
    fun onRemoveBackupFolder() {}
    fun onFolderBackupChange(folder: FolderBackupUi) {}
    /** Run the automatic folder backup now. */
    fun onFolderBackupNow() {}
    /** 0 = no reminders. */
    fun onBackupReminderChange(days: Int) {}

    // Backup: advanced direct Google Drive sync (only when an OAuth client is configured)
    fun onDriveConnect() {}
    fun onDriveDisconnect() {}
    fun onBackupNow() {}
    fun onRefreshBackups() {}
    fun onRestoreBackup(id: String) {}
    fun onAutoBackupChange(enabled: Boolean) {}
    /** "Save to…": launch SAF CreateDocument for a backup ZIP. */
    fun onExportLocal() {}
    /** "Restore from file…": launch SAF OpenDocument for a ZIP (the host confirms nothing more; the UI already did). */
    fun onImportLocal() {}
    /** Export app settings (`fieldtick.app-settings` v1 JSON, excluding secrets). */
    fun onExportAppSettings() {}
    /** Import app settings JSON through the Import Hub diff preview. */
    fun onImportAppSettings() {}
    /** Restart now and apply the staged restore (stops a running survey first). */
    fun onApplyPendingRestore() {}
    /** Throw the staged restore away; the current data stays. */
    fun onDiscardPendingRestore() {}
}

/** Device screen side effects. */
@Stable
interface DeviceActions {
    fun onBack() {}
    fun onLocator() {}
    fun onSyncTime() {}
    fun onResetDose() {}
    fun onResetSpectrum() {}
    fun onReadDeviceSettings() {}
    fun onBrightnessChange(level: Int) {}
    fun onDisplayOffChange(seconds: Int) {}
    fun onDeviceSoundChange(on: Boolean) {}
    fun onDeviceVibrationChange(on: Boolean) {}
    /** Write SOUND_CTRL/VIBRO_CTRL = alarms only (clicks and button beeps off). */
    fun onApplyAlarmsOnlyMasks() {}
    /** Disconnect cleanly and don't auto-reconnect, so the official app can connect. */
    fun onRelease() {}
    /** Reconnect after a release. */
    fun onReconnect() {}
    fun onForget() {}
    fun onStartScan() {}
    fun onStopScan() {}
    fun onConnect(address: String) {}
    fun onUseSimulator() {}
    fun onAssociateCompanion() {}
    fun onOpenDiagnostics() {}
    /** Detector details: identity, firmware (vendor-app hand-off), diagnostics, registers. */
    fun onOpenDetectorDetails() {}
    /** Check-source log: reference-source runs that show whether this detector still reads the same. */
    fun onOpenCheckSource() {}
    /** Live hero: smoothed value or the detector's own value (app-wide setting, shown on the Detector screen). */
    fun onValueDisplayChange(value: app.fieldtick.model.ValueDisplay) {}
    /** Universal guided detector addition and report. */
    fun onOpenDetectorRequest() {}

    // Detector-side settings (shown only when [DeviceUiState.features] allows them)
    /** Switch the detector's screen on/off now. */
    fun onDisplayPowerChange(on: Boolean) {}
    fun onBacklightChange(on: Boolean) {}
    fun onOrientationChange(orientation: DeviceOrientationUi) {}
    /** New event sources; null = leave that one unchanged. */
    fun onDeviceSignalsChange(sound: Set<DeviceSignal>?, vibration: Set<DeviceSignal>?) {}
    /** A detector alarm level in app units (µSv/h, µSv, cps); the UI already validated it. */
    fun onDeviceAlarmLevelChange(quantity: DeviceAlarmQuantity, level: Int, value: Double) {}
    fun onDeviceDoseUnitChange(unit: DeviceDoseUnitUi) {}
    fun onDeviceCountUnitChange(unit: DeviceCountUnitUi) {}
    fun onDeviceLanguageChange(language: String) {}
    /** The user confirmed turning the detector off (the dialog explained it can't be turned on remotely). */
    fun onPowerOff() {}
    /** Save the detector's settings as a JSON file (share sheet / SAF). */
    fun onExportDeviceSettings() {}
    /** Pick a settings file; the host reads it and fills [DeviceUiState.restorePreview]. */
    fun onImportDeviceSettings() {}
    /** Restore the previewed file; [includeCalibration] only after the extra confirmation. */
    fun onConfirmRestore(includeCalibration: Boolean) {}
    fun onDismissRestore() {}
    fun onDismissRestoreResult() {}
    /** Developer mode: write a raw register (the user confirmed the risk in the dialog). */
    fun onWriteRegister(address: Long, value: Long) {}
}

/** Diagnostics screen side effects. */
@Stable
interface DiagnosticsActions {
    fun onBack() {}
    /** Copy [text] (the filtered log) to the clipboard. */
    fun onCopyLog(text: String) {}
    fun onClearLog() {}
    fun onShareCapture(name: String) {}
    fun onExportCapture(name: String) {}
    fun onDeleteCapture(name: String) {}
    fun onCaptureChange(enabled: Boolean) {}
    fun onExportDebugBundle() {}
    /** Save the bug-report ZIP to Downloads, then open the prefilled GitHub bug form. */
    fun onReportOnGitHub() {}
    fun onSimulatorChange(enabled: Boolean) {}
    fun onDeveloperModeChange(enabled: Boolean) {}
    /** Developer option: the simulator spikes on its own (demo hotspots); off by default. */
    fun onSimulatorHotspotsChange(enabled: Boolean) {}
    /** Developer tool: the simulator goes silent for a while to exercise the no-data watchdog. */
    fun onSimulateLinkLoss() {}
    /** Developer tool (debug builds): the simulator reports a short, strong dose spike to reach the alarm levels. */
    fun onSimulateDoseSpike() {}
    fun onExperimentalDetectorsChange(enabled: Boolean) {}
    /** Share a bug report ZIP that includes the stored crash reports. */
    fun onShareCrashReports() {}
    fun onDeleteCrashReports() {}
    fun onCrashPromptChange(enabled: Boolean) {}
    /** Developer tool: throws an uncaught exception to test crash reporting. */
    fun onCrashNow() {}
}

/** Setup checklist / onboarding side effects. */
@Stable
interface PermissionsActions : TtsGuidanceActions {
    /** Fix [item]: request the permission or open the relevant system screen. */
    fun onFix(item: SetupItem) {}
    /** Re-check statuses (call on resume too). */
    fun onRefresh() {}
    fun onSafetyAccepted() {}
    fun onFinished() {}
    fun onBack() {}
}

@Stable
interface AboutActions {
    fun onBack() {}
    fun onOpenUrl(url: String) {}
    fun onOpenSafety() {}
    fun onOpenFeedback(link: app.fieldtick.model.feedback.FeedbackLink) {}
}

/** Integrations screen side effects (local broadcasts + MQTT / Home Assistant). */
@Stable
interface IntegrationsActions {
    fun onBack() {}
    fun onBroadcastChange(config: BroadcastSettingsUi) {}
    fun onMqttChange(config: MqttSettingsUi) {}
    fun onMqttUsernameChange(username: String) {}
    fun onMqttPasswordChange(password: String) {}
    fun onMqttCustomCaChange(pem: String) {}
    fun onTestBroadcast() {}
    fun onTestMqttConnection() {}
    fun onForgetMqtt() {}
    fun onRequestLocalNetworkPermission() {}
    fun onRefreshApps() {}
}

/** No-op implementations, handy for previews and tests. */
object NoSettingsActions : SettingsActions
object NoDeviceActions : DeviceActions
object NoDiagnosticsActions : DiagnosticsActions
object NoPermissionsActions : PermissionsActions
object NoAboutActions : AboutActions
object NoIntegrationsActions : IntegrationsActions
