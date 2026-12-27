package app.fieldtick.settings.screenshots

import app.fieldtick.model.AppSettings
import app.fieldtick.model.LinkState
import app.fieldtick.settings.AboutUiState
import app.fieldtick.settings.BackupEntry
import app.fieldtick.settings.BackupStatus
import app.fieldtick.settings.BackupTargetKind
import app.fieldtick.settings.BackupUiState
import app.fieldtick.settings.FolderBackupUi
import app.fieldtick.settings.FolderIssue
import app.fieldtick.settings.LastBackupUi
import app.fieldtick.settings.CaptureFile
import app.fieldtick.settings.DetectorIdentityUi
import app.fieldtick.settings.DetectorSummary
import app.fieldtick.settings.DeviceAlarmQuantity
import app.fieldtick.settings.DeviceAlarmRangeUi
import app.fieldtick.settings.DeviceControlsUi
import app.fieldtick.settings.DeviceCountUnitUi
import app.fieldtick.settings.DeviceDoseUnitUi
import app.fieldtick.settings.DeviceFeatures
import app.fieldtick.settings.DeviceOrientationUi
import app.fieldtick.settings.DeviceRestorePreviewUi
import app.fieldtick.settings.DeviceRestoreResultUi
import app.fieldtick.settings.RegisterWriteUi
import app.fieldtick.settings.RestoreRowAction
import app.fieldtick.settings.RestoreRowStatus
import app.fieldtick.settings.RestoreRowUi
import app.fieldtick.settings.DeviceUiState
import app.fieldtick.settings.DiagnosticsUiState
import app.fieldtick.settings.FoundDetector
import app.fieldtick.settings.LogLevel
import app.fieldtick.settings.LogLine
import app.fieldtick.settings.OfflineMapsSummary
import app.fieldtick.settings.PermissionsUiState
import app.fieldtick.settings.ScanUiState
import app.fieldtick.settings.SettingsUiState
import app.fieldtick.settings.SetupItem
import app.fieldtick.settings.SetupItemState
import app.fieldtick.settings.SetupStatus
import app.fieldtick.settings.TtsEngineOption
import app.fieldtick.settings.TtsGuidanceUi
import app.fieldtick.settings.TtsInstallOptionUi
import app.fieldtick.settings.TtsLanguageOption
import app.fieldtick.settings.TtsStore
import app.fieldtick.settings.TtsUiState
import app.fieldtick.settings.TtsVoiceLanguage
import app.fieldtick.settings.WatchLinkStatus
import app.fieldtick.settings.WatchLinkUiState
import app.fieldtick.settings.logic.DeviceSignal

/** Realistic sample states for screenshots. */
object Samples {
    private const val MIN = 60_000L
    private const val HOUR = 60 * MIN

    val ttsGuidanceSample = TtsGuidanceUi.InstallEngine(
        language = TtsVoiceLanguage.CS,
        installed = listOf("GrapheneOS Speech Services"),
        options = listOf(
            TtsInstallOptionUi("com.google.android.tts", "Speech Services by Google", TtsStore.PLAY),
            TtsInstallOptionUi("com.github.olga_yakovleva.rhvoice.android", "RHVoice", TtsStore.F_DROID),
            TtsInstallOptionUi("com.reecedunn.espeak", "eSpeak NG", TtsStore.F_DROID),
        ),
    )

    val tts = TtsUiState(
        ready = true,
        engines = listOf(
            TtsEngineOption("app.grapheneos.speechservices", "GrapheneOS Speech Services"),
            TtsEngineOption("com.github.olga_yakovleva.rhvoice.android", "RHVoice"),
        ),
        selectedEngine = null,
        languages = listOf(
            TtsLanguageOption("en-US", "English (United States)"),
            TtsLanguageOption("cs-CZ", "Čeština (Česko)", available = false),
            TtsLanguageOption("sk-SK", "Slovenčina (Slovensko)", available = false),
        ),
        guidance = ttsGuidanceSample,
        effectiveLanguage = "English",
    )

    val watch = WatchLinkUiState(
        status = WatchLinkStatus.CONNECTED,
        watchName = "Example Watch",
        lastPingRttMs = 84,
        lastSeenWallMs = NOW - 12_000,
        framesSent = 4210,
    )

    /** Default build: no OAuth client, backups go through the share sheet / a folder. */
    val backup = BackupUiState(
        last = LastBackupUi(NOW - 3 * HOUR, 48_200_000, BackupTargetKind.SHARE, "Drive"),
        folder = FolderBackupUi(folderName = "FieldTick backups", daily = true, afterSession = true, keep = 10, lastRunWallMs = NOW - 11 * HOUR),
    )

    /** A build with an OAuth client and a connected account (advanced Drive sync). */
    val backupDrive = BackupUiState(
        last = LastBackupUi(NOW - 3 * HOUR, 48_200_000, BackupTargetKind.DRIVE),
        driveConfigured = true,
        account = "prospector@example.com",
        status = BackupStatus.SUCCEEDED,
        lastBackupWallMs = NOW - 3 * HOUR,
        backups = listOf(
            BackupEntry("1", "fieldtick-2026-12-23.zip", NOW - 3 * HOUR, 48_200_000),
            BackupEntry("2", "fieldtick-2026-12-20.zip", NOW - 75 * HOUR, 41_900_000),
            BackupEntry("3", "fieldtick-2026-12-13.zip", NOW - 243 * HOUR, 36_400_000),
        ),
        autoBackup = true,
    )

    /** Last backup 9 days ago, and the folder just picked was Google Drive (can't take automatic backups). */
    val backupDue = BackupUiState(
        last = LastBackupUi(NOW - 9 * 24 * HOUR, 41_900_000, BackupTargetKind.FILE, "Drive"),
        reminderDays = 9,
        folderIssue = FolderIssue.UNSUPPORTED,
        folderIssueName = "My Drive",
    )

    private val rcParts = listOf(
        app.fieldtick.settings.DetectorPartUi.DOSE_RATE_LEVELS, app.fieldtick.settings.DetectorPartUi.CLICKS_OFF,
        app.fieldtick.settings.DetectorPartUi.ALARM_SOUND, app.fieldtick.settings.DetectorPartUi.ALARM_VIBRATION,
    )

    /** As the app maps a RadiaCode RC-110 (every part of the backup alarm supported). */
    val detectorRadiacode = app.fieldtick.settings.DetectorContextUi(
        name = "RadiaCode RC-110", connected = true,
        backupAlarms = app.fieldtick.settings.FeatureStateUi(app.fieldtick.settings.FeatureAvailabilityUi.AVAILABLE, rcParts),
        backupLevelsMicroSvH = listOf(AppSettings().alarm.doseRateNotice, AppSettings().alarm.doseRateWarning),
        batteryAlarm = app.fieldtick.settings.FeatureStateUi(app.fieldtick.settings.FeatureAvailabilityUi.AVAILABLE, listOf(app.fieldtick.settings.DetectorPartUi.BATTERY_LEVEL)),
    )

    /** A Raysid: battery yes, no alarm levels of its own. */
    val detectorRaysid = app.fieldtick.settings.DetectorContextUi(
        name = "Raysid", connected = true,
        backupAlarms = app.fieldtick.settings.FeatureStateUi(app.fieldtick.settings.FeatureAvailabilityUi.UNSUPPORTED, missing = rcParts),
        batteryAlarm = app.fieldtick.settings.FeatureStateUi(app.fieldtick.settings.FeatureAvailabilityUi.AVAILABLE, listOf(app.fieldtick.settings.DetectorPartUi.BATTERY_LEVEL)),
    )

    /** A counter that only reports cps (MultiGeiger). */
    val detectorCpsOnly = app.fieldtick.settings.DetectorContextUi(
        name = "MultiGeiger (SBM-20)", connected = true,
        backupAlarms = app.fieldtick.settings.FeatureStateUi(app.fieldtick.settings.FeatureAvailabilityUi.UNSUPPORTED, missing = rcParts),
        batteryAlarm = app.fieldtick.settings.FeatureStateUi(app.fieldtick.settings.FeatureAvailabilityUi.UNSUPPORTED, missing = listOf(app.fieldtick.settings.DetectorPartUi.BATTERY_LEVEL)),
    )

    /** Alarm levels but no per-event sources or switches. */
    val detectorPartial = app.fieldtick.settings.DetectorContextUi(
        name = "Geiger X", connected = false,
        backupAlarms = app.fieldtick.settings.FeatureStateUi(
            app.fieldtick.settings.FeatureAvailabilityUi.PARTIAL, listOf(app.fieldtick.settings.DetectorPartUi.DOSE_RATE_LEVELS), rcParts.drop(1),
        ),
        backupLevelsMicroSvH = listOf(AppSettings().alarm.doseRateNotice, AppSettings().alarm.doseRateWarning),
        batteryAlarm = app.fieldtick.settings.FeatureStateUi(app.fieldtick.settings.FeatureAvailabilityUi.AVAILABLE),
    )

    val settings = SettingsUiState(
        detector = detectorRadiacode,
        settings = AppSettings(),
        tts = tts,
        watch = watch,
        backup = backup,
        detectorSummary = DetectorSummary("RC-110", "RC-110-000042", LinkState.CONNECTED, 82),
        setupIssues = 2,
        offlineMaps = OfflineMapsSummary(regions = 3, totalBytes = 412_000_000),
        appVersion = "0.3.0",
    )

    val device = DeviceUiState(
        link = LinkState.CONNECTED,
        identity = DetectorIdentityUi(
            model = "RC-110",
            serial = "RC-110-000042",
            firmware = "4.15",
            firmwareBuild = "Nov 18 2025",
            bootloader = "4.1",
            configSource = "device",
            address = "02:00:5E:10:00:01",
        ),
        batteryPct = 82,
        charging = false,
        temperatureC = 21.5,
        rssiDbm = -67,
        reconnects = 1,
        incompleteBuffers = 3,
        lastDataAgeMs = 400,
        controls = DeviceControlsUi(
            brightness = 6,
            displayOffSeconds = 15,
            soundOn = true,
            vibrationOn = true,
            soundSignals = DeviceSignal.ALARMS_ONLY + DeviceSignal.CLICKS + DeviceSignal.BUTTONS,
            vibrationSignals = DeviceSignal.ALARMS_ONLY,
            deviceAlarm1MicroSvH = 1.0, deviceAlarm2MicroSvH = 10.0,
            doseAlarm1MicroSv = 9_999_999.99, doseAlarm2MicroSv = 9_999_999.99,
            countAlarm1Cps = 20.0, countAlarm2Cps = 60.0,
            displayOn = true, backlightOn = true, orientation = DeviceOrientationUi.AUTO,
            doseUnit = DeviceDoseUnitUi.SIEVERT, countUnit = DeviceCountUnitUi.CPS, language = "en",
            vendorValues = mapOf("SOUND_VOL" to "3", "LEDS_ON" to "true", "DISP_CONTR" to "7", "CPS_FILTER" to "1", "ALARM_MODE" to "0"),
        ),
        companionAssociated = false,
        features = DeviceFeatures(
            displayOffChoices = listOf(5, 10, 15, 30, 120, 300),
            orientation = true, screenSwitch = true, backlightSwitch = true, alertSourceToggles = true,
            alarmLevels = mapOf(
                DeviceAlarmQuantity.DOSE_RATE to DeviceAlarmRangeUi(0.01, 400.0, 0.01),
                DeviceAlarmQuantity.DOSE to DeviceAlarmRangeUi(0.01, 1e7, 0.01),
                DeviceAlarmQuantity.COUNT_RATE to DeviceAlarmRangeUi(0.1, 50_000.0, 0.1),
            ),
            doseRateManagedByApp = true,
            units = true, languages = listOf("en", "ru"),
            backup = true, calibrationRestore = true, powerOff = true, registerWrite = true,
        ),
    )

    /** The detector as the app showed it before capability gating (legacy controls only). */
    val deviceLegacy = device.copy(features = DeviceFeatures())

    val deviceDeveloper = device.copy(
        developerMode = true,
        lastRegisterWrite = RegisterWriteUi(0x0521, "SOUND_VOL", before = 3, written = 5, readBack = 5, verified = true),
    )

    val restorePreview = DeviceRestorePreviewUi(
        source = "RC-110-000042",
        takenAtWallMs = 1_797_000_000_000L,
        rows = listOf(
            RestoreRowUi("alarm.dose_rate.1", "1", "0.4", RestoreRowAction.WRITE),
            RestoreRowUi("alarm.dose_rate.2", "10", "1.2", RestoreRowAction.WRITE),
            RestoreRowUi("alarm.dose.1", "9999999.99", "9999999.99", RestoreRowAction.UNCHANGED),
            RestoreRowUi("sound.sources", "BUTTONS,CLICKS,DOSE_RATE_ALARM_1", "DOSE_RATE_ALARM_1,DOSE_RATE_ALARM_2", RestoreRowAction.WRITE),
            RestoreRowUi("sound.on", "true", "true", RestoreRowAction.UNCHANGED),
            RestoreRowUi("display.brightness", "6", "3", RestoreRowAction.WRITE),
            RestoreRowUi("display.auto_off_s", "15", "120", RestoreRowAction.WRITE),
            RestoreRowUi("units.dose", "SIEVERT", "SIEVERT", RestoreRowAction.UNCHANGED),
            RestoreRowUi("device.language", "en", "en", RestoreRowAction.UNCHANGED),
            RestoreRowUi("alarm.count_rate.3", null, "100", RestoreRowAction.SKIP, note = "not supported by this detector"),
        ),
        calibrationOffered = true,
        calibrationRows = listOf(
            RestoreRowUi("calibration.a0", "5.5787", "5.61", RestoreRowAction.WRITE),
            RestoreRowUi("calibration.a1", "2.3397", "2.3401", RestoreRowAction.WRITE),
            RestoreRowUi("calibration.a2", "0.0003706", "0.0003706", RestoreRowAction.UNCHANGED),
        ),
    )

    val deviceRestored = device.copy(
        restoreResult = DeviceRestoreResultUi(listOf(
            RestoreRowUi("display.brightness", "6", "3", RestoreRowAction.WRITE, RestoreRowStatus.WRITTEN),
            RestoreRowUi("display.auto_off_s", "15", "120", RestoreRowAction.WRITE, RestoreRowStatus.WRITTEN),
            RestoreRowUi("display.orientation", "AUTO", "LEFT", RestoreRowAction.WRITE, RestoreRowStatus.FAILED),
            RestoreRowUi("alarm.count_rate.3", null, "100", RestoreRowAction.SKIP, RestoreRowStatus.SKIPPED),
        )),
    )

    val devicePairing = DeviceUiState(
        link = LinkState.SCANNING,
        scan = ScanUiState(
            scanning = true,
            devices = listOf(
                FoundDetector("02:00:5E:10:00:01", "RC-110-000042", -58),
                FoundDetector("52:43:01:B2:11:3C", "RC-103-012345", -81),
            ),
            connectingAddress = null,
        ),
    )

    val diagnostics = DiagnosticsUiState(
        log = listOf(
            LogLine(NOW - 65_000, LogLevel.INFO, "scan", "found RC-110-000042 rssi=-61"),
            LogLine(NOW - 63_000, LogLevel.DEBUG, "gatt", "connect TRANSPORT_LE autoConnect=false"),
            LogLine(NOW - 62_400, LogLevel.DEBUG, "gatt", "services discovered, mtu=247"),
            LogLine(NOW - 62_000, LogLevel.INFO, "session", "handshake ok fw 4.15 config=device"),
            LogLine(NOW - 61_000, LogLevel.INFO, "session", "drained 37 backlog records"),
            LogLine(NOW - 40_000, LogLevel.WARN, "watchdog", "no data for 5.2 s"),
            LogLine(NOW - 38_000, LogLevel.ERROR, "gatt", "status 8 (timeout), reconnecting in 1 s"),
            LogLine(NOW - 36_500, LogLevel.INFO, "session", "reconnected after 1 attempt"),
            LogLine(NOW - 2_000, LogLevel.DEBUG, "databuf", "rt=2 rare=0 dose=1 events=0"),
        ),
        recordCounts = mapOf("RealTimeData" to 2_418, "RawData" to 2_418, "DoseRateDB" to 241, "RareData" to 40, "Event" to 3),
        captures = listOf(
            CaptureFile("databuf-20261223-1302.bin", 1_840_000, NOW - 58 * MIN),
            CaptureFile("databuf-20261222-1611.bin", 912_000, NOW - 22 * HOUR),
        ),
        capturing = true,
        developerMode = true,
        simulatorEnabled = false,
        packetsPerSecond = 2.0,
    )

    val permissions = PermissionsUiState(
        listOf(
            SetupItemState(SetupItem.BLUETOOTH, SetupStatus.OK),
            SetupItemState(SetupItem.NOTIFICATIONS, SetupStatus.OK),
            SetupItemState(SetupItem.LOCATION, SetupStatus.OK),
            SetupItemState(SetupItem.BATTERY_OPTIMISATION, SetupStatus.NEEDS_ACTION),
            SetupItemState(SetupItem.LIVE_UPDATES, SetupStatus.RECOMMENDED),
            SetupItemState(SetupItem.WATCH_FULL_SCREEN_ALARMS, SetupStatus.UNKNOWN),
            SetupItemState(SetupItem.WATCH_APP, SetupStatus.OK),
            SetupItemState(SetupItem.TTS_LANGUAGE, SetupStatus.RECOMMENDED, tts = ttsGuidanceSample),
        ),
    )

    val about = AboutUiState(versionName = "0.3.0", versionCode = 3, buildType = "debug", gitSha = "2a9b8db7444ac7a69a62e")
}
