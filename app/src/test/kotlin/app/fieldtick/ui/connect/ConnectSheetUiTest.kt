package app.fieldtick.ui.connect

import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.fieldtick.audiopulse.android.InputKind
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.TransportKind
import app.fieldtick.session.LinkProblem
import app.fieldtick.session.Target
import app.fieldtick.settings.FoundDetector
import app.fieldtick.settings.ScanUiState
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class ConnectSheetUiTest {
    @get:Rule val compose = createComposeRule()

    private fun render(
        state: ConnectUiState,
        bluetoothGranted: Boolean = true,
        micGranted: Boolean = true,
        actions: ConnectSheetActions = ConnectSheetActions(),
    ) {
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), colorScheme = FieldTickPalettes.light) {
                CompositionLocalProvider(LocalInspectionMode provides true) {
                    Surface {
                        ConnectSheetContent(
                            state = state,
                            bluetoothGranted = bluetoothGranted,
                            micGranted = micGranted,
                            actions = actions,
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun `all five transport tabs have Tab role and are one tap away`() {
        val clicked = mutableListOf<ConnectTab>()
        render(
            state = ConnectUiState(selectedTab = ConnectTab.BLUETOOTH),
            actions = ConnectSheetActions(onSelectTab = { clicked += it }),
        )
        for (tab in ConnectTab.entries) {
            val tag = "connect_tab_${tab.name.lowercase()}"
            compose.onNodeWithTag(tag).assertExists()
        }
        compose.onNodeWithTag("connect_tab_bluetooth").assertIsSelected()
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab) and androidx.compose.ui.test.hasTestTag("connect_tab_usb")).performClick()
        assertThat(clicked).containsExactly(ConnectTab.USB)
    }

    @Test fun `bluetooth empty and permission-denied states render properly`() {
        var allowClicked = false
        render(
            state = ConnectUiState(selectedTab = ConnectTab.BLUETOOTH, searched = true),
            bluetoothGranted = false,
            actions = ConnectSheetActions(onAllowBluetooth = { allowClicked = true }),
        )
        compose.onNodeWithTag("bt_permission_card").assertIsDisplayed()
        compose.onNodeWithTag("bt_empty_state").assertIsDisplayed()
        compose.onNodeWithText("Allow").performClick()
        assertThat(allowClicked).isTrue()
    }

    @Test fun `bluetooth device-found state invokes picker`() {
        val dev = FoundDetector("AA:BB:CC:DD:EE:FF", "RC-110-001234", -55, "RadiaCode", "radiacode")
        var picked: FoundDetector? = null
        render(
            state = ConnectUiState(
                selectedTab = ConnectTab.BLUETOOTH,
                scan = ScanUiState(devices = listOf(dev)),
                searched = true,
            ),
            actions = ConnectSheetActions(onPickBle = { picked = it }),
        )
        compose.onNodeWithText("RC-110-001234").assertIsDisplayed().performClick()
        assertThat(picked).isEqualTo(dev)
    }

    @Test fun `usb generic chip shows disambiguation dialog and picks driver`() {
        val ch340 = UsbEndpointItem(
            deviceId = "/dev/bus/usb/001/002",
            vendorId = 0x1A86,
            productId = 0x7523,
            interfaceClasses = setOf(0xFF),
            manufacturer = "WCH",
            product = "USB Serial",
            isAmbiguous = true,
        )
        var pickedDriver: String? = null
        render(
            state = ConnectUiState(
                selectedTab = ConnectTab.USB,
                usbDevices = listOf(ch340),
                pendingUsbDisambiguation = ch340,
            ),
            actions = ConnectSheetActions(onUsbDisambigPick = { pickedDriver = it }),
        )
        compose.onNodeWithTag("usb_battery_notice").assertIsDisplayed()
        compose.onNodeWithTag("usb_disambig_dialog").assertIsDisplayed()
        compose.onNodeWithTag("usb_choice_radpro").performClick()
        assertThat(pickedDriver).isEqualTo("radpro")
    }

    @Test fun `usb locked banner is displayed when phone is locked`() {
        render(
            state = ConnectUiState(
                selectedTab = ConnectTab.USB,
                usbDeviceLocked = true,
            ),
        )
        compose.onNodeWithTag("usb_locked_banner").assertIsDisplayed()
        compose.onNodeWithTag("usb_battery_notice").assertIsDisplayed()
    }

    @Test fun `network tab shows permission rationale and manual connect button`() {
        var allowClicked = false
        var submitClicked = false
        render(
            state = ConnectUiState(
                selectedTab = ConnectTab.NETWORK,
                networkPickerAvailable = true,
                networkPermissionGranted = false,
                manualHost = "192.168.1.42",
                manualPort = "7601",
            ),
            actions = ConnectSheetActions(
                onAllowNetwork = { allowClicked = true },
                onSubmitManualNetwork = { submitClicked = true },
            ),
        )
        compose.onNodeWithTag("net_permission_card").assertIsDisplayed()
        compose.onNodeWithText("Allow").performClick()
        assertThat(allowClicked).isTrue()
        compose.onNodeWithTag("net_manual_connect").performClick()
        assertThat(submitClicked).isTrue()
    }

    @Test fun `audio tab shows mic rationale and open setup button`() {
        var setupOpened = false
        render(
            state = ConnectUiState(
                selectedTab = ConnectTab.AUDIO,
                audioDevices = listOf(AudioEndpointItem(1, "usb-headset", "USB-C Adapter", InputKind.USB_HEADSET, listOf(48_000))),
            ),
            micGranted = false,
            actions = ConnectSheetActions(onOpenAudioSetup = { setupOpened = true }),
        )
        compose.onNodeWithTag("audio_permission_card").assertIsDisplayed()
        compose.onNodeWithTag("audio_open_setup").performClick()
        assertThat(setupOpened).isTrue()
    }

    @Test fun `link problem banner surfaces all five LinkProblem variants`() {
        val variants = listOf(
            LinkProblem.MtuTooSmall("KC761", 185, 23),
            LinkProblem.PermissionDenied(TransportKind.LAN, "denied"),
            LinkProblem.UnlockRequired("locked"),
            LinkProblem.Detached("unplugged"),
            LinkProblem.NetworkUnavailable,
        )
        val state = androidx.compose.runtime.mutableStateOf(
            ConnectUiState(
                running = true,
                runningTarget = Target.Simulator,
                linkProblem = variants.first(),
            ),
        )
        render(state = state.value)
        for (problem in variants) {
            compose.runOnIdle { state.value = state.value.copy(linkProblem = problem) }
            compose.waitForIdle()
            compose.onNodeWithTag("link_problem_banner").assertIsDisplayed()
        }
    }
}
