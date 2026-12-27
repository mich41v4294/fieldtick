package app.fieldtick.ui.audit

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import app.fieldtick.audiopulse.android.InputKind
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.feedback.BugReportContent
import app.fieldtick.model.DisplayConfig
import app.fieldtick.session.Target
import app.fieldtick.settings.FoundDetector
import app.fieldtick.settings.ScanUiState
import app.fieldtick.ui.connect.AudioEndpointItem
import app.fieldtick.ui.connect.ConnectSheetContent
import app.fieldtick.ui.connect.ConnectTab
import app.fieldtick.ui.connect.ConnectUiState
import app.fieldtick.ui.connect.ExperimentalHelpDialog
import app.fieldtick.ui.connect.LanEndpointItem
import app.fieldtick.ui.connect.LanProtocol
import app.fieldtick.ui.connect.SppEndpointItem
import app.fieldtick.ui.connect.UsbEndpointItem
import app.fieldtick.ui.onboarding.PermissionsExplainerScreen
import app.fieldtick.ui.onboarding.ReadyScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * UI/UX audit capture, no assertions and no goldens: Connect tabs, experimental-detector help, bug-report sheet, onboarding pages.
 * Env AUDIT_CFG (CS_DARK_13 | EN_LIGHT_20 | SK_DARK_20) picks the configuration, AUDIT_DIR the output folder.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class AuditCaptureTest {
    @get:Rule val compose = createComposeRule()
    private val dir = java.io.File(System.getenv("AUDIT_DIR") ?: "build/auditshots").also { it.mkdirs() }

    private enum class Cfg(val tag: String, val loc: String, val dark: Boolean, val font: Float) {
        CS_DARK_13("cs_dark_f13", "cs", true, 1.3f),
        EN_LIGHT_20("en_light_f20", "en", false, 2.0f),
        SK_DARK_20("sk_dark_f20", "sk", true, 2.0f),
    }

    private fun shoot(name: String, h: Int = 900, dialog: Boolean = false, content: @Composable () -> Unit) {
        val cfg = Cfg.valueOf(System.getenv("AUDIT_CFG") ?: "CS_DARK_13")
        RuntimeEnvironment.setQualifiers("${cfg.loc}-w360dp-h${h}dp-${if (cfg.dark) "night" else "notnight"}-xhdpi")
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, cfg.font), LocalInspectionMode provides true) {
                FieldTickTheme(
                    display = DisplayConfig(dynamicColor = false),
                    darkTheme = cfg.dark,
                    colorScheme = if (cfg.dark) FieldTickPalettes.dark else FieldTickPalettes.light,
                ) { Surface { content() } }
            }
        }
        compose.mainClock.advanceTimeBy(300)
        compose.waitForIdle()
        val node = if (dialog) compose.onNode(isDialog()) else compose.onRoot()
        val bmp = node.captureToImage().asAndroidBitmap()
        java.io.File(dir, "app_${name}_${cfg.tag}.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun connect(name: String, state: ConnectUiState, bt: Boolean = true, mic: Boolean = true) =
        shoot("connect_$name", 1800) { ConnectSheetContent(state = state, bluetoothGranted = bt, micGranted = mic) }

    @Test fun btEmpty() = connect("bt_empty", ConnectUiState(selectedTab = ConnectTab.BLUETOOTH, searched = true))
    @Test fun btDenied() = connect("bt_denied", ConnectUiState(selectedTab = ConnectTab.BLUETOOTH), bt = false)
    @Test fun btFound() = connect(
        "bt_found",
        ConnectUiState(
            selectedTab = ConnectTab.BLUETOOTH, remembered = Target.Ble("AA:BB:CC:DD:EE:01", "RC-110-001234"), rememberedRssi = -54,
            scan = ScanUiState(devices = listOf(FoundDetector("11:22:33:44:55:66", "AtomFast 8850", -67, "KB Radar", "atom"), FoundDetector("11:22:33:44:55:77", "KC761B", -79, "DEEPACE", "kc761"))),
            sppDevices = listOf(SppEndpointItem("98:D3:31:FB:12:34", "CurieBT-ESP32", bonded = true, matchedDriverName = "Generic Geiger")), searched = true,
        ),
    )
    @Test fun usb() = connect("usb", ConnectUiState(selectedTab = ConnectTab.USB, usbDevices = listOf(UsbEndpointItem("/dev/bus/usb/001/001", 0x0483, 0xF123, setOf(0xFF), "RadiaCode", "RC-110", matchedDriverId = "radiacode", matchedDriverName = "RadiaCode"))))
    @Test fun usbEmpty() = connect("usb_empty", ConnectUiState(selectedTab = ConnectTab.USB))
    @Test fun network() = connect(
        "network",
        ConnectUiState(
            selectedTab = ConnectTab.NETWORK, networkPickerAvailable = true, networkPermissionGranted = false,
            networkDevices = listOf(LanEndpointItem("192.168.1.50", 7601, "KC761-LAN", LanProtocol.TCP, matchedDriverName = "KC761")), manualHost = "192.168.1.42", manualPort = "7601",
        ),
    )
    @Test fun audio() = connect(
        "audio",
        ConnectUiState(selectedTab = ConnectTab.AUDIO, audioDevices = listOf(AudioEndpointItem(1, "usb-headset", "USB-C Adapter", InputKind.USB_HEADSET, listOf(48_000)), AudioEndpointItem(2, "builtin-mic", "Built-in microphone", InputKind.BUILT_IN_MIC, listOf(48_000)))),
        mic = false,
    )
    @Test fun simulator() = connect("simulator", ConnectUiState(selectedTab = ConnectTab.SIMULATOR))
    @Test fun experimentalHelp() = shoot("experimental_help", dialog = true) { ExperimentalHelpDialog({}, {}, {}) }
    @Test fun bugReport() = shoot("bug_report", 1400) {
        BugReportContent("FieldTick 0.1.0 (debug)\nAndroid 15, sample device\nConnected: RC-110, BLE\nLast error: none\nBackground location: allowed\nBattery optimisation: unrestricted", {}, {}, {})
    }
    @Test fun permissionsExplainer() = shoot("perm_explainer", 2400) { PermissionsExplainerScreen({}, {}) }
    @Test fun ready() = shoot("ready", 1000) { ReadyScreen({}, {}, {}) }
}
