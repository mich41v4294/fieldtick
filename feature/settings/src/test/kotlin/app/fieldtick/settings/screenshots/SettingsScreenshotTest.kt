package app.fieldtick.settings.screenshots

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onFirst
import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.AppSettings
import app.fieldtick.model.DisplayConfig
import app.fieldtick.settings.BackupProgressUi
import app.fieldtick.settings.BackupUiState
import app.fieldtick.settings.FolderIssue
import app.fieldtick.settings.LocalBackupTask
import app.fieldtick.settings.PendingRestoreUi
import app.fieldtick.settings.NoAboutActions
import app.fieldtick.settings.NoDeviceActions
import app.fieldtick.settings.NoDiagnosticsActions
import app.fieldtick.settings.NoPermissionsActions
import app.fieldtick.settings.NoSettingsActions
import app.fieldtick.settings.WatchLinkStatus
import app.fieldtick.settings.WatchLinkUiState
import app.fieldtick.settings.ui.AboutScreen
import app.fieldtick.settings.ui.AlarmsSettingsScreen
import app.fieldtick.settings.ui.BackupSettingsScreen
import app.fieldtick.settings.ui.DeviceScreen
import app.fieldtick.settings.ui.DiagnosticsScreen
import app.fieldtick.settings.ui.DisplaySettingsScreen
import app.fieldtick.settings.ui.IntegrationsScreen
import app.fieldtick.settings.BroadcastSettingsUi
import app.fieldtick.settings.IntegrationsDiagnosticsUi
import app.fieldtick.settings.IntegrationsUiState
import app.fieldtick.settings.MqttSettingsUi
import app.fieldtick.settings.MqttStatusUi
import app.fieldtick.settings.NoIntegrationsActions
import app.fieldtick.settings.TestResultUi
import app.fieldtick.settings.ui.MapSettingsScreen
import app.fieldtick.settings.ui.PermissionsScreen
import app.fieldtick.settings.ui.SafetyScreen
import app.fieldtick.settings.ui.SettingsScreen
import app.fieldtick.settings.ui.SharingSettingsScreen
import app.fieldtick.settings.ui.PrivacySettingsScreen
import app.fieldtick.settings.PrivacyUiState
import app.fieldtick.settings.ui.SoundSettingsScreen
import app.fieldtick.settings.ui.WatchSettingsScreen
import app.fieldtick.settings.ui.WelcomeScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val TALL = "w400dp-h2000dp-xhdpi"
private const val VERY_TALL = "w400dp-h3000dp-xhdpi"
private const val ROOT = "w400dp-h1300dp-xhdpi"
private const val PHONE = "w412dp-h915dp-xhdpi"
private const val CS_TEST_ALARMS = "Otestovat alarmy"
/** The detector screen with every section. */
private const val DEVICE_TALL = "w400dp-h5200dp-xhdpi"

/**
 * Screenshot tests for every screen and key states. Record with
 * `./gradlew :feature:settings:testDebugUnitTest -Proborazzi.test.record=true`.
 * Curated shots go to feature/settings/screenshots/, the rest to build/outputs/roborazzi/.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TALL)
class SettingsScreenshotTest {
    @get:Rule val rule = createComposeRule()

    // --- Root -------------------------------------------------------------------------------
    @Config(qualifiers = ROOT)
    @Test fun root_en() = rule.shoot("settings_root_en", curated = true) { SettingsScreen(Samples.settings, NoSettingsActions, onOpenRecords = {}) }

    @Config(qualifiers = "cs-$ROOT")
    @Test fun root_cs() = rule.shoot("settings_root_cs", curated = true) { SettingsScreen(Samples.settings, NoSettingsActions, onOpenRecords = {}) }

    @Config(qualifiers = "sk-$TALL")
    @Test fun root_sk() = rule.shoot("settings_root_sk") { SettingsScreen(Samples.settings, NoSettingsActions, onOpenRecords = {}) }

    @Config(qualifiers = "w360dp-h1500dp-xhdpi")
    @Test fun root_dark_narrow() = rule.shoot("settings_root_dark_360", dark = true) { SettingsScreen(Samples.settings, NoSettingsActions, onOpenRecords = {}) }

    @Config(qualifiers = "w400dp-h1600dp-xhdpi")
    @Test fun root_sunlight_glove_largefont() = rule.shoot("settings_root_sunlight_glove_font130", curated = true, sunlight = true, glove = true, fontScale = 1.3f) {
        SettingsScreen(Samples.settings.copy(settings = AppSettings(display = DisplayConfig(gloveMode = true, sunlightMode = true))), NoSettingsActions, onOpenRecords = {})
    }

    // --- Alarms -----------------------------------------------------------------------------
    @Config(qualifiers = "w400dp-h3300dp-xhdpi")
    @Test fun alarms_en() = rule.shoot("alarms_en", curated = true) { AlarmsSettingsScreen(Samples.settings, NoSettingsActions) }

    @Config(qualifiers = "cs-w400dp-h3300dp-xhdpi")
    @Test fun alarms_cs() = rule.shoot("alarms_cs", curated = true) { AlarmsSettingsScreen(Samples.settings, NoSettingsActions) }

    // The detector-dependent rows (bottom of Alarms) for different detectors: availability comes from capabilities.
    private fun detectorShot(name: String, d: app.fieldtick.settings.DetectorContextUi, scrollTo: String = "Test alarms") = rule.shoot(name, curated = true, before = {
        onNode(androidx.compose.ui.test.hasScrollAction()).performScrollToNode(androidx.compose.ui.test.hasText(scrollTo, substring = true))
    }) { AlarmsSettingsScreen(Samples.settings.copy(detector = d), NoSettingsActions) }

    @Config(qualifiers = PHONE)
    @Test fun alarms_detector_radiacode() = detectorShot("alarms_detector_radiacode_en", Samples.detectorRadiacode)

    @Config(qualifiers = PHONE)
    @Test fun alarms_detector_raysid() = detectorShot("alarms_detector_raysid_en", Samples.detectorRaysid)

    @Config(qualifiers = PHONE)
    @Test fun alarms_detector_cps_only() = detectorShot("alarms_detector_cps_only_en", Samples.detectorCpsOnly)

    @Config(qualifiers = PHONE)
    @Test fun alarms_detector_none() = detectorShot("alarms_detector_none_en", app.fieldtick.settings.DetectorContextUi())

    @Config(qualifiers = PHONE)
    @Test fun alarms_detector_partial() = detectorShot("alarms_detector_partial_en", Samples.detectorPartial)

    @Config(qualifiers = "cs-$PHONE")
    @Test fun alarms_detector_partial_cs() = detectorShot("alarms_detector_partial_cs", Samples.detectorPartial, scrollTo = CS_TEST_ALARMS)

    @Config(qualifiers = PHONE)
    @Test fun alarms_invalid_nsv() = rule.shoot("alarms_invalid_nsv") {
        val s = Samples.settings.copy(
            settings = AppSettings(
                alarm = AlarmConfig(doseRateNotice = 5.0, doseRateWarning = 2.0, hotspotSigma = 2.5),
                display = DisplayConfig(doseRateUnit = app.fieldtick.model.DoseRateUnit.NANO_SV_H),
            ),
        )
        AlarmsSettingsScreen(s, NoSettingsActions)
    }

    @Config(qualifiers = PHONE)
    // The dialog's field starts focused with its value selected; the selection handles' popups never idle in
    // Robolectric, so the clock is driven by hand only.
    @Test fun alarms_edit_dialog_cs() = rule.shoot("alarms_edit_dialog", dialog = true, idleAfterBefore = false, before = {
        mainClock.autoAdvance = false
        onNode(androidx.compose.ui.test.hasContentDescription("Edit Notice", substring = true)).performClick()
        repeat(5) {
            mainClock.advanceTimeBy(200)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
        }
    }) { AlarmsSettingsScreen(Samples.settings, NoSettingsActions) }

    // --- Sound ------------------------------------------------------------------------------
    @Config(qualifiers = VERY_TALL)
    @Test fun sound_en() = rule.shoot("sound_en", curated = true) { SoundSettingsScreen(Samples.settings, NoSettingsActions) }

    @Config(qualifiers = "cs-$VERY_TALL")
    @Test fun sound_cs() = rule.shoot("sound_cs") { SoundSettingsScreen(Samples.settings, NoSettingsActions) }

    @Config(qualifiers = PHONE)
    @Test fun sound_language_dialog() = rule.shoot("sound_language_dialog", dialog = true, before = {
        clickAfterScroll(this, "Language")
    }) { SoundSettingsScreen(Samples.settings, NoSettingsActions) }

    // --- Display / map / sharing -------------------------------------------------------------
    @Test fun display_dark() = rule.shoot("display_dark_en", curated = true, dark = true) { DisplaySettingsScreen(Samples.settings, NoSettingsActions) }

    @Config(qualifiers = "cs-$TALL")
    @Test fun display_cs() = rule.shoot("display_cs") { DisplaySettingsScreen(Samples.settings, NoSettingsActions) }

    @Test fun map_en() = rule.shoot("map_en") { MapSettingsScreen(Samples.settings, NoSettingsActions) }

    @Config(qualifiers = "cs-$TALL")
    @Test fun sharing_cs() = rule.shoot("sharing_cs") { SharingSettingsScreen(Samples.settings, NoSettingsActions) }

    @Test fun sharing_en() = rule.shoot("sharing_en") { SharingSettingsScreen(Samples.settings, NoSettingsActions) }

    // --- Privacy ------------------------------------------------------------------------------
    @Test fun privacy_en() = rule.shoot("privacy_en") { PrivacySettingsScreen(Samples.settings, NoSettingsActions) }

    @Test fun privacy_dark_font13() = rule.shoot("privacy_dark_font13", dark = true, fontScale = 1.3f) {
        PrivacySettingsScreen(Samples.settings.copy(privacy = PrivacyUiState(onlinePlaceSearch = false, rawCapture = true)), NoSettingsActions)
    }

    @Config(qualifiers = "cs-$TALL")
    @Test fun privacy_cs() = rule.shoot("privacy_cs") { PrivacySettingsScreen(Samples.settings, NoSettingsActions) }

    @Config(qualifiers = "sk-$TALL")
    @Test fun privacy_sk() = rule.shoot("privacy_sk") { PrivacySettingsScreen(Samples.settings, NoSettingsActions) }

    // --- Watch ------------------------------------------------------------------------------
    @Test fun watch_en() = rule.shoot("watch_en", curated = true) { WatchSettingsScreen(Samples.settings, NoSettingsActions) }

    @Test fun watch_faces_installed_en() = rule.shoot("watch_faces_installed_en") {
        WatchSettingsScreen(Samples.settings.copy(watch = Samples.watch.copy(installedFace = "Classic")), NoSettingsActions)
    }

    @Config(qualifiers = "cs-$TALL")
    @Test fun watch_faces_installed_cs() = rule.shoot("watch_faces_installed_cs") {
        WatchSettingsScreen(Samples.settings.copy(watch = Samples.watch.copy(installedFace = "Klasický")), NoSettingsActions)
    }

    @Config(qualifiers = "cs-$TALL")
    @Test fun watch_unavailable_cs() = rule.shoot("watch_unavailable_cs") {
        WatchSettingsScreen(Samples.settings.copy(watch = WatchLinkUiState(WatchLinkStatus.APP_NOT_INSTALLED, "Example Watch")), NoSettingsActions)
    }

    // --- Backup -----------------------------------------------------------------------------
    @Test fun backup_en() = rule.shoot("backup_en", curated = true) { BackupSettingsScreen(Samples.settings, NoSettingsActions) }

    @Test fun backup_fresh() = rule.shoot("backup_fresh") {
        BackupSettingsScreen(Samples.settings.copy(backup = BackupUiState()), NoSettingsActions)
    }

    @Test fun backup_due_en() = rule.shoot("backup_due_en", curated = true) {
        BackupSettingsScreen(Samples.settings.copy(backup = Samples.backupDue), NoSettingsActions)
    }

    @Config(qualifiers = "cs-$TALL")
    @Test fun backup_due_cs() = rule.shoot("backup_due_cs") {
        BackupSettingsScreen(Samples.settings.copy(backup = Samples.backupDue), NoSettingsActions)
    }

    @Config(qualifiers = PHONE)
    @Test fun backup_saving_glove() = rule.shoot("backup_saving_glove", glove = true) {
        BackupSettingsScreen(
            Samples.settings.copy(backup = Samples.backup.copy(progress = BackupProgressUi(LocalBackupTask.SAVE, 0.45f))),
            NoSettingsActions,
        )
    }

    @Test fun backup_folder_lost_dark() = rule.shoot("backup_folder_lost_dark", dark = true) {
        BackupSettingsScreen(Samples.settings.copy(backup = Samples.backup.copy(folderIssue = FolderIssue.ACCESS_LOST)), NoSettingsActions)
    }

    @Config(qualifiers = VERY_TALL)
    @Test fun backup_advanced_drive() = rule.shoot("backup_advanced_drive") {
        BackupSettingsScreen(Samples.settings.copy(backup = Samples.backupDrive), NoSettingsActions)
    }

    @Config(qualifiers = PHONE)
    @Test fun backup_restore_confirm() = rule.shoot("backup_restore_confirm", dialog = true, before = {
        clickAfterScroll(this, "Restore from file…")
    }) { BackupSettingsScreen(Samples.settings, NoSettingsActions) }

    @Test fun backup_restore_held_back() = rule.shoot("backup_restore_held_back") {
        BackupSettingsScreen(
            Samples.settings.copy(backup = Samples.backupDue, pendingRestore = PendingRestoreUi.BLOCKED, pendingRestoreBlockedAtMs = NOW - 2 * 3_600_000L),
            NoSettingsActions,
        )
    }

    /** A pending restore and an overdue backup at once: only the restore decision is shown on the root. */
    @Config(qualifiers = ROOT)
    @Test fun root_restore_pending_and_backup_due() = rule.shoot("settings_root_restore_pending") {
        SettingsScreen(Samples.settings.copy(backup = Samples.backupDue, pendingRestore = PendingRestoreUi.PENDING), NoSettingsActions, onOpenRecords = {})
    }

    @Config(qualifiers = ROOT)
    @Test fun root_backup_reminder() = rule.shoot("settings_root_backup_reminder") {
        SettingsScreen(Samples.settings.copy(backup = Samples.backupDue), NoSettingsActions, onOpenRecords = {})
    }

    // --- Device -----------------------------------------------------------------------------
    @Config(qualifiers = DEVICE_TALL)
    @Test fun device_en() = rule.shoot("device_en", curated = true) { DeviceScreen(Samples.device, NoDeviceActions) }

    @Config(qualifiers = "cs-$DEVICE_TALL")
    @Test fun device_cs() = rule.shoot("device_cs") { DeviceScreen(Samples.device, NoDeviceActions) }

    @Config(qualifiers = "sk-$DEVICE_TALL")
    @Test fun device_sk() = rule.shoot("device_sk") { DeviceScreen(Samples.device, NoDeviceActions) }

    @Config(qualifiers = DEVICE_TALL)
    @Test fun device_glove_dark() = rule.shoot("device_glove_dark_en", curated = true, glove = true, dark = true) {
        DeviceScreen(Samples.deviceDeveloper, NoDeviceActions)
    }

    @Config(qualifiers = VERY_TALL)
    @Test fun device_legacy() = rule.shoot("device_legacy_en") { DeviceScreen(Samples.deviceLegacy, NoDeviceActions) }

    @Config(qualifiers = PHONE)
    @Test fun device_restore_preview() = rule.shoot("device_restore_preview_en", curated = true, dialog = true) {
        DeviceScreen(Samples.device.copy(restorePreview = Samples.restorePreview), NoDeviceActions)
    }

    @Config(qualifiers = "cs-$PHONE")
    @Test fun device_restore_preview_cs() = rule.shoot("device_restore_preview_cs", dialog = true, before = {
        onNodeWithText("Obnovit i energetickou kalibraci").performClick()
    }) {
        DeviceScreen(Samples.device.copy(restorePreview = Samples.restorePreview), NoDeviceActions)
    }

    @Config(qualifiers = PHONE)
    @Test fun device_restore_result() = rule.shoot("device_restore_result_en", before = {
        onNode(androidx.compose.ui.test.hasScrollToNodeAction()).performScrollToNode(androidx.compose.ui.test.hasText("Settings restored: 2"))
    }) { DeviceScreen(Samples.deviceRestored, NoDeviceActions) }

    @Config(qualifiers = PHONE)
    @Test fun device_power_off_confirm() = rule.shoot("device_power_off_confirm_en", curated = true, dialog = true, before = {
        clickAfterScroll(this, "Turn the detector off")
    }) { DeviceScreen(Samples.device, NoDeviceActions) }

    @Config(qualifiers = PHONE)
    @Test fun device_alarm_level_dialog() = rule.shoot("device_alarm_level_dialog_en", dialog = true, idleAfterBefore = false, before = {
        onNode(androidx.compose.ui.test.hasScrollToNodeAction()).performScrollToNode(androidx.compose.ui.test.hasText("Count rate · level 1"))
        mainClock.autoAdvance = false
        onNodeWithText("Count rate · level 1").performClick()
        repeat(5) { mainClock.advanceTimeBy(200); org.robolectric.shadows.ShadowLooper.idleMainLooper() }
    }) { DeviceScreen(Samples.device, NoDeviceActions) }

    @Config(qualifiers = PHONE)
    @Test fun device_register_write_dialog() = rule.shoot("device_register_write_en", dialog = true, idleAfterBefore = false, before = {
        onNode(androidx.compose.ui.test.hasScrollToNodeAction()).performScrollToNode(androidx.compose.ui.test.hasText("Write a register"))
        mainClock.autoAdvance = false
        onNodeWithText("Write a register").performClick()
        repeat(5) { mainClock.advanceTimeBy(200); org.robolectric.shadows.ShadowLooper.idleMainLooper() }
    }) { DeviceScreen(Samples.deviceDeveloper, NoDeviceActions) }

    @Config(qualifiers = "cs-$PHONE")
    @Test fun device_pairing_cs() = rule.shoot("device_pairing_cs", curated = true) { DeviceScreen(Samples.devicePairing, NoDeviceActions) }

    @Config(qualifiers = PHONE)
    @Test fun device_reset_confirm() = rule.shoot("device_reset_dose_confirm", dialog = true, before = {
        clickAfterScroll(this, "Reset accumulated dose")
    }) { DeviceScreen(Samples.device, NoDeviceActions) }

    // --- Integrations -----------------------------------------------------------------------
    @Config(qualifiers = "w400dp-h3600dp-xhdpi")
    @Test fun integrations_en() = rule.shoot("integrations_en", curated = true) {
        IntegrationsScreen(sampleIntegrations(), NoIntegrationsActions)
    }

    @Config(qualifiers = "cs-w400dp-h3600dp-xhdpi")
    @Test fun integrations_cs() = rule.shoot("integrations_cs") {
        IntegrationsScreen(sampleIntegrations(), NoIntegrationsActions)
    }

    @Config(qualifiers = "sk-w400dp-h3600dp-xhdpi")
    @Test fun integrations_sk() = rule.shoot("integrations_sk") {
        IntegrationsScreen(sampleIntegrations(), NoIntegrationsActions)
    }

    @Config(qualifiers = "w400dp-h3600dp-xhdpi")
    @Test fun integrations_glove_dark() = rule.shoot("integrations_glove_dark", glove = true, dark = true) {
        IntegrationsScreen(
            sampleIntegrations().copy(
                gloveMode = true,
                localNetworkPermissionRequired = true,
                localNetworkPermissionGranted = false,
            ),
            NoIntegrationsActions,
        )
    }

    // --- Diagnostics ------------------------------------------------------------------------
    @Config(qualifiers = VERY_TALL)
    @Test fun diagnostics_en() = rule.shoot("diagnostics_en", curated = true) { DiagnosticsScreen(Samples.diagnostics, NoDiagnosticsActions) }

    // --- Onboarding -------------------------------------------------------------------------
    @Config(qualifiers = "cs-$TALL")
    @Test fun setup_cs() = rule.shoot("setup_cs", curated = true) {
        PermissionsScreen(Samples.permissions, NoPermissionsActions, showBack = false, onContinue = {})
    }

    @Test fun setup_en() = rule.shoot("setup_en") {
        PermissionsScreen(Samples.permissions, NoPermissionsActions, showBack = false, onContinue = {})
    }

    @Test fun safety_en() = rule.shoot("safety_en", curated = true) { SafetyScreen(onAccept = {}) }

    @Config(qualifiers = "sk-$TALL")
    @Test fun safety_sk() = rule.shoot("safety_sk") { SafetyScreen(onAccept = {}) }

    @Config(qualifiers = PHONE)
    @Test fun welcome_en() = rule.shoot("welcome_en", curated = true) { WelcomeScreen(onNext = {}) }

    /** Large font: "Get started" stays pinned at the bottom, the introduction scrolls above it. */
    @Config(qualifiers = PHONE)
    @Test fun welcome_font200() = rule.shoot("welcome_font200", fontScale = 2.0f) { WelcomeScreen(onNext = {}) }

    @Config(qualifiers = "sk-$PHONE")
    @Test fun welcome_sk_font150_dark() = rule.shoot("welcome_sk_font150_dark", dark = true, fontScale = 1.5f) { WelcomeScreen(onNext = {}) }

    // --- About ------------------------------------------------------------------------------
    @Config(qualifiers = VERY_TALL)
    @Test fun about_en() = rule.shoot("about_en") { AboutScreen(Samples.about, NoAboutActions) }
}

private fun sampleIntegrations() = IntegrationsUiState(
    broadcast = BroadcastSettingsUi(
        enabled = true,
        allowedPackages = setOf("net.dinglisch.android.taskerm", "io.homeassistant.companion.android"),
    ),
    mqtt = MqttSettingsUi(
        enabled = true,
        host = "homeassistant.local",
        port = 8883,
        usernameSet = true,
        passwordSet = true,
        clientId = "fieldtick-ft_demo",
        baseTopic = "fieldtick/ft_demo",
    ),
    status = IntegrationsDiagnosticsUi(
        broadcastEnabled = true,
        broadcastSentCount = 128,
        broadcastRateLimitedCount = 4,
        mqttState = MqttStatusUi.CONNECTED,
        mqttBrokerUri = "mqtts://homeassistant.local:8883",
        mqttPublishedCount = 124,
        mqttQueuedCount = 0,
        mqttDroppedCount = 0,
        mqttDiscoveryPublished = true,
    ),
    broadcastTestResult = TestResultUi(true, "Sent explicit broadcast to 2 target package(s)"),
    mqttTestResult = TestResultUi(true, "Connected to mqtts://homeassistant.local:8883 (42 ms)"),
)

private fun clickAfterScroll(rule: androidx.compose.ui.test.junit4.ComposeContentTestRule, text: String) {
    rule.onNode(androidx.compose.ui.test.hasScrollToNodeAction())
        .performScrollToNode(androidx.compose.ui.test.hasText(text))
    rule.onNodeWithText(text).performClick()
}
