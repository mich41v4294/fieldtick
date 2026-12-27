package app.fieldtick.settings.screenshots

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import app.fieldtick.settings.NoAboutActions
import app.fieldtick.settings.NoDeviceActions
import app.fieldtick.settings.NoDiagnosticsActions
import app.fieldtick.settings.NoPermissionsActions
import app.fieldtick.settings.NoSettingsActions
import app.fieldtick.settings.components.SettingsPreviewTheme
import app.fieldtick.settings.ui.AboutScreen
import app.fieldtick.settings.ui.AlarmsSettingsScreen
import app.fieldtick.settings.ui.BackupSettingsScreen
import app.fieldtick.settings.ui.DeviceScreen
import app.fieldtick.settings.ui.DiagnosticsScreen
import app.fieldtick.settings.ui.DisplaySettingsScreen
import app.fieldtick.settings.ui.LocalNowWallMs
import app.fieldtick.settings.ui.MapSettingsScreen
import app.fieldtick.settings.ui.PermissionsScreen
import app.fieldtick.settings.ui.PrivacySettingsScreen
import app.fieldtick.settings.ui.SafetyScreen
import app.fieldtick.settings.ui.SettingsScreen
import app.fieldtick.settings.ui.SharingSettingsScreen
import app.fieldtick.settings.ui.SoundSettingsScreen
import app.fieldtick.settings.ui.WatchSettingsScreen
import app.fieldtick.settings.ui.WelcomeScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * UI/UX audit capture (no assertions, no goldens): every settings page in the configuration named by env AUDIT_CFG
 * (CS_DARK_13 default), written as full-height PNGs to AUDIT_DIR.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h2400dp-xhdpi")
class SettingsAuditCaptureTest {
    @get:Rule val compose = createComposeRule()
    private val dir = java.io.File(System.getenv("AUDIT_DIR") ?: "build/auditshots").also { it.mkdirs() }

    private enum class Cfg(val tag: String, val loc: String, val w: Int, val dark: Boolean, val font: Float) {
        CS_DARK_13("cs_dark_f13", "cs", 360, true, 1.3f),
        EN_LIGHT("en_light_f10", "en", 360, false, 1.0f),
        SK_DARK_20("sk_dark_f20", "sk", 360, true, 2.0f),
        EN_EXPANDED("en_light_expanded", "en", 840, false, 1.0f),
        EN_LIGHT_20("en_light_f20", "en", 360, false, 2.0f),
    }

    private fun all(name: String, h: Int = 2600, content: @Composable () -> Unit) {
        val cfg = Cfg.valueOf(System.getenv("AUDIT_CFG") ?: "CS_DARK_13")
        RuntimeEnvironment.setQualifiers("${cfg.loc}-w${cfg.w}dp-h${h}dp-${if (cfg.dark) "night" else "notnight"}-xhdpi")
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
        compose.setContent {
            SettingsPreviewTheme(dark = cfg.dark, fontScale = cfg.font) { CompositionLocalProvider(LocalNowWallMs provides NOW, content = content) }
        }
        compose.waitForIdle()
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        java.io.File(dir, "set_${name}_${cfg.tag}.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun root() = all("root", 1800) { SettingsScreen(Samples.settings, NoSettingsActions, onOpenRecords = {}) }
    @Test fun alarms() = all("alarms", 3400) { AlarmsSettingsScreen(Samples.settings, NoSettingsActions) }
    @Test fun sound() = all("sound", 3000) { SoundSettingsScreen(Samples.settings, NoSettingsActions) }
    @Test fun display() = all("display", 3000) { DisplaySettingsScreen(Samples.settings, NoSettingsActions) }
    @Test fun map() = all("map", 2600) { MapSettingsScreen(Samples.settings, NoSettingsActions) }
    @Test fun sharing() = all("sharing", 2600) { SharingSettingsScreen(Samples.settings, NoSettingsActions) }
    @Test fun privacy() = all("privacy", 2600) { PrivacySettingsScreen(Samples.settings, NoSettingsActions) }
    @Test fun watch() = all("watch", 2600) { WatchSettingsScreen(Samples.settings, NoSettingsActions) }
    @Test fun backup() = all("backup", 2800) { BackupSettingsScreen(Samples.settings, NoSettingsActions) }
    @Test fun device() = all("device", 5600) { DeviceScreen(Samples.device, NoDeviceActions) }
    @Test fun diagnostics() = all("diagnostics", 3400) { DiagnosticsScreen(Samples.diagnostics, NoDiagnosticsActions) }
    @Test fun setup() = all("setup", 2400) { PermissionsScreen(Samples.permissions, NoPermissionsActions, showBack = false, onContinue = {}) }
    @Test fun safety() = all("safety", 1800) { SafetyScreen(onAccept = {}) }
    @Test fun welcome() = all("welcome", 900) { WelcomeScreen(onNext = {}) }
    @Test fun about() = all("about", 3000) { AboutScreen(Samples.about, NoAboutActions) }

    // ---- dialogs (captured from their own window) -------------------------------------------------------------------
    private fun dlg(name: String, content: @Composable () -> Unit) {
        val cfg = Cfg.valueOf(System.getenv("AUDIT_CFG") ?: "CS_DARK_13")
        RuntimeEnvironment.setQualifiers("${cfg.loc}-w${cfg.w}dp-h900dp-${if (cfg.dark) "night" else "notnight"}-xhdpi")
        // Text fields in a dialog show selection handles that never let the clock idle: advance it by hand.
        compose.mainClock.autoAdvance = false
        compose.setContent {
            SettingsPreviewTheme(dark = cfg.dark, fontScale = cfg.font) { CompositionLocalProvider(LocalNowWallMs provides NOW, content = content) }
        }
        repeat(5) { compose.mainClock.advanceTimeBy(200); org.robolectric.shadows.ShadowLooper.idleMainLooper() }
        val bmp = compose.onNode(androidx.compose.ui.test.isDialog()).captureToImage().asAndroidBitmap()
        java.io.File(dir, "dlg_${name}_${cfg.tag}.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun dlgConfirm() = dlg("confirm") { app.fieldtick.settings.components.ConfirmDialog("Smazat zálohu?", "Tuto akci nelze vrátit zpět. Záloha zmizí z telefonu i z Disku.", "Smazat", {}, {}) }
    @org.junit.Ignore("text-field dialogs never idle under Robolectric; see SettingsScreenshotTest (captureScreenRoboImage)")
    @Test fun dlgNumber() = dlg("number") { app.fieldtick.settings.components.NumberInputDialog("Limit dávky", "10", "\u00B5Sv", { it.replace(',', '.').toDoubleOrNull() }, { if (it < 0) "Musí být kladné" else null }, {}, {}, supporting = "Alarm zazní, když dávka za měření dosáhne této hodnoty.") }
    @org.junit.Ignore("text-field dialogs never idle under Robolectric; see SettingsScreenshotTest (captureScreenRoboImage)")
    @Test fun dlgNumberError() = dlg("number_error") { app.fieldtick.settings.components.NumberInputDialog("Limit dávky", "-3", "\u00B5Sv", { it.replace(',', '.').toDoubleOrNull() }, { if (it < 0) "Musí být kladné" else null }, {}, {}) }
    @org.junit.Ignore("text-field dialogs never idle under Robolectric; see SettingsScreenshotTest (captureScreenRoboImage)")
    @Test fun dlgText() = dlg("text") { app.fieldtick.settings.components.TextInputDialog("Název detektoru", "RC-110 modrý", {}, {}, supporting = "Zobrazí se v seznamu a v záznamech.") }
    @Test fun dlgChoice() = dlg("choice") { app.fieldtick.settings.components.ChoiceDialog("Jazyk hlášení", listOf("Čeština", "Slovenčina", "English", "Deutsch"), "Čeština", { it }, {}, {}) }
    @Test fun dlgPower() = dlg("power_off") { app.fieldtick.settings.ui.DeviceSettingsDialog(app.fieldtick.settings.ui.DeviceDialog.PowerOff, Samples.device, NoDeviceActions) {} }
    @Test fun dlgAutoOff() = dlg("auto_off") { app.fieldtick.settings.ui.DeviceSettingsDialog(app.fieldtick.settings.ui.DeviceDialog.AutoOff, Samples.device, NoDeviceActions) {} }
    @org.junit.Ignore("text-field dialogs never idle under Robolectric; see SettingsScreenshotTest (captureScreenRoboImage)")
    @Test fun dlgRegister() = dlg("register") { app.fieldtick.settings.ui.DeviceSettingsDialog(app.fieldtick.settings.ui.DeviceDialog.RegisterWrite, Samples.deviceDeveloper, NoDeviceActions) {} }
    @Test fun dlgRestore() = dlg("restore_preview") { app.fieldtick.settings.ui.RestorePreviewDialog(Samples.restorePreview, {}, {}) }
    @Test fun dlgLicences() = dlg("licences") { app.fieldtick.settings.ui.LicenceTextsDialog {} }
    @Test fun dlgPrivacyPolicy() = dlg("privacy_policy") { app.fieldtick.settings.ui.PrivacyPolicyDialog({}, {}) }
}
