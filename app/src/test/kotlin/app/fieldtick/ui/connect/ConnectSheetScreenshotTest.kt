package app.fieldtick.ui.connect

import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import app.fieldtick.audiopulse.android.InputKind
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.LinkState
import app.fieldtick.session.LinkProblem
import app.fieldtick.session.Target
import app.fieldtick.settings.FoundDetector
import app.fieldtick.settings.ScanUiState
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Roborazzi screenshots for the multi-transport Connect sheet (WP-E).
 * Record with `./gradlew --no-daemon --no-build-cache :app:testDebugUnitTest -Proborazzi.test.record=true --tests '*ConnectSheetScreenshotTest*'`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class ConnectSheetScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun shoot(
        name: String,
        state: ConnectUiState,
        bluetoothGranted: Boolean = true,
        micGranted: Boolean = true,
        dark: Boolean = false,
        sunlight: Boolean = false,
        glove: Boolean = false,
        qualifiers: String? = null,
    ) {
        qualifiers?.let { RuntimeEnvironment.setQualifiers(it) }
        if (dark) RuntimeEnvironment.setQualifiers("+night")
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val scheme = when {
                sunlight -> app.fieldtick.designsystem.sunlightColorScheme()
                dark -> FieldTickPalettes.dark
                else -> FieldTickPalettes.light
            }
            FieldTickTheme(
                display = DisplayConfig(dynamicColor = false, sunlightMode = sunlight, gloveMode = glove),
                darkTheme = dark,
                colorScheme = scheme,
            ) {
                CompositionLocalProvider(LocalInspectionMode provides true) {
                    Surface {
                        ConnectSheetContent(
                            state = state,
                            bluetoothGranted = bluetoothGranted,
                            micGranted = micGranted,
                        )
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(200)
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/connect_$name.png")
    }

    @Test fun bt_empty() = shoot(
        "bt_empty",
        ConnectUiState(selectedTab = ConnectTab.BLUETOOTH, searched = true),
    )

    @Test fun bt_permission_denied() = shoot(
        "bt_permission_denied",
        ConnectUiState(selectedTab = ConnectTab.BLUETOOTH, searched = false),
        bluetoothGranted = false,
    )

    @Test fun bt_devices_found() = shoot(
        "bt_devices_found",
        ConnectUiState(
            selectedTab = ConnectTab.BLUETOOTH,
            remembered = Target.Ble("AA:BB:CC:DD:EE:01", "RC-110-001234"),
            rememberedRssi = -54,
            scan = ScanUiState(
                devices = listOf(
                    FoundDetector("11:22:33:44:55:66", "AtomFast 8850", -67, "KB Radar", "atom"),
                    FoundDetector("11:22:33:44:55:77", "KC761B", -79, "DEEPACE", "kc761"),
                ),
            ),
            sppDevices = listOf(SppEndpointItem("98:D3:31:FB:12:34", "CurieBT-ESP32", bonded = true, matchedDriverName = "Generic Geiger")),
            searched = true,
        ),
    )

    @Test fun usb_locked() = shoot(
        "usb_locked",
        ConnectUiState(
            selectedTab = ConnectTab.USB,
            usbDeviceLocked = true,
            running = true,
            runningTarget = Target.Ble("AA:BB", "RC-110"),
            linkProblem = LinkProblem.UnlockRequired("Unlock phone to reconnect USB"),
        ),
    )

    @Test fun usb_disambiguation_dialog() {
        val ch340 = UsbEndpointItem("/dev/bus/usb/001/002", 0x1A86, 0x7523, setOf(0xFF), "WCH", "USB-SERIAL CH340", isAmbiguous = true)
        shoot(
            "usb_disambiguation",
            ConnectUiState(
                selectedTab = ConnectTab.USB,
                usbDevices = listOf(ch340),
                pendingUsbDisambiguation = ch340,
            ),
        )
    }

    @Test fun network_permission_and_manual() = shoot(
        "network",
        ConnectUiState(
            selectedTab = ConnectTab.NETWORK,
            networkPickerAvailable = true,
            networkPermissionGranted = false,
            networkDevices = listOf(LanEndpointItem("192.168.1.50", 7601, "KC761-LAN", LanProtocol.TCP, matchedDriverName = "KC761")),
            manualHost = "192.168.1.42",
            manualPort = "7601",
        ),
    )

    @Test fun audio_input() = shoot(
        "audio",
        ConnectUiState(
            selectedTab = ConnectTab.AUDIO,
            audioDevices = listOf(
                AudioEndpointItem(1, "usb-headset", "Google USB-C Adapter", InputKind.USB_HEADSET, listOf(48_000)),
                AudioEndpointItem(2, "builtin-mic", "Built-in microphone", InputKind.BUILT_IN_MIC, listOf(48_000)),
            ),
        ),
        micGranted = false,
    )

    @Test fun usb_dark_glove() = shoot(
        "usb_dark_glove",
        ConnectUiState(
            selectedTab = ConnectTab.USB,
            usbDevices = listOf(UsbEndpointItem("/dev/bus/usb/001/001", 0x0483, 0xF123, setOf(0xFF), "RadiaCode", "RC-110", matchedDriverId = "radiacode", matchedDriverName = "RadiaCode")),
            link = LinkState.CONNECTED,
        ),
        dark = true,
        glove = true,
    )

    @Test fun usb_sunlight() = shoot(
        "usb_sunlight",
        ConnectUiState(
            selectedTab = ConnectTab.USB,
            usbDevices = listOf(UsbEndpointItem("/dev/bus/usb/001/001", 0x0483, 0xF123, setOf(0xFF), "RadiaCode", "RC-110", matchedDriverId = "radiacode", matchedDriverName = "RadiaCode")),
            link = LinkState.CONNECTED,
        ),
        sunlight = true,
    )

    @Test fun usb_landscape() = shoot(
        "usb_landscape",
        ConnectUiState(
            selectedTab = ConnectTab.USB,
            usbDevices = listOf(UsbEndpointItem("/dev/bus/usb/001/001", 0x0483, 0xF123, setOf(0xFF), "RadiaCode", "RC-110", matchedDriverId = "radiacode", matchedDriverName = "RadiaCode")),
        ),
        qualifiers = "w891dp-h411dp-land-xxhdpi",
    )
}
