@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.groupui

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.LocalNowWallMs
import app.fieldtick.groupui.model.GroupAvailability
import app.fieldtick.groupui.model.GroupSettingsUi
import app.fieldtick.groupui.model.GroupStripUi
import app.fieldtick.groupui.model.GroupSummaryUi
import app.fieldtick.groupui.model.InviteUiState
import app.fieldtick.groupui.model.JoinUiState
import app.fieldtick.groupui.model.SyncUi
import app.fieldtick.groupui.model.TransportKind
import app.fieldtick.groupui.model.TransportProblem
import app.fieldtick.groupui.model.TransportStatusUi
import app.fieldtick.groupui.ui.CreateGroupScreen
import app.fieldtick.groupui.ui.GroupDetailActions
import app.fieldtick.groupui.ui.GroupDetailScreen
import app.fieldtick.groupui.ui.GroupHomeScreen
import app.fieldtick.groupui.ui.GroupSettingsScreen
import app.fieldtick.groupui.ui.GroupStrip
import app.fieldtick.groupui.ui.InviteScreen
import app.fieldtick.groupui.ui.JoinScreen
import app.fieldtick.groupui.vm.CreateGroupUiState
import app.fieldtick.groupui.vm.GroupDetailScreenState
import app.fieldtick.groupui.vm.GroupHomeUiState
import app.fieldtick.groupui.vm.GroupSettingsScreenState
import app.fieldtick.groupui.vm.JoinScreenState
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Renders the group screens with synthetic data (invented names, no real coordinates). No goldens are stored here. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class GroupScreensScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun shoot(name: String, dark: Boolean = false, content: @Composable () -> Unit) {
        compose.setContent {
            MaterialExpressiveTheme(colorScheme = if (dark) FieldTickPalettes.dark else FieldTickPalettes.light, motionScheme = MotionScheme.expressive()) {
                CompositionLocalProvider(LocalNowWallMs provides Samples.NOW) { content() }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage(
            "build/outputs/roborazzi/group_$name.png",
            roborazziOptions = RoborazziOptions(recordOptions = RoborazziOptions.RecordOptions(resizeScale = 0.5)),
        )
    }

    @Test fun home() = shoot("home") {
        GroupHomeScreen(GroupHomeUiState(GroupAvailability.READY, listOf(GroupSummaryUi("g1", "Sunday walkers", 4, "Hřebeny", 2), GroupSummaryUi("g2", "Club", 6)), loaded = true), {}, {}, {}, {}, {})
    }

    @Test fun homeNoNearby() = shoot("home_no_nearby", dark = true) {
        GroupHomeScreen(GroupHomeUiState(GroupAvailability.READY, emptyList(), nearbyMissing = true, loaded = true), {}, {}, {}, {}, {})
    }

    @Test fun create() = shoot("create") {
        CreateGroupScreen(CreateGroupUiState("Sunday walkers", "Alex"), {}, {}, {}, {}, {}, {})
    }

    @Test fun detailMember() = shoot("detail") {
        GroupDetailScreen(GroupDetailScreenState(Samples.detail(), loaded = true), GroupDetailActions(), emptyFlow(), sessionRunning = true)
    }

    @Test fun detailOrganizerDark() = shoot("detail_organizer", dark = true) {
        GroupDetailScreen(
            GroupDetailScreenState(Samples.detail(iAmOrganizer = true, sync = SyncUi(0, 3, 0, null, listOf(TransportStatusUi(TransportKind.NEARBY, TransportProblem.NOT_AVAILABLE)))), loaded = true),
            GroupDetailActions(), emptyFlow(),
        )
    }

    @Test fun detailCatchingUp() = shoot("detail_catching_up") {
        GroupDetailScreen(GroupDetailScreenState(Samples.detail(withOuting = false, sync = SyncUi(2, 3, 120, Samples.NOW - 60_000)), loaded = true), GroupDetailActions(), emptyFlow())
    }

    @Test fun inviteWaiting() = shoot("invite_waiting") {
        InviteScreen(InviteUiState.Waiting("ft-grp1:" + "Ab3-".repeat(40), "ABCD2345", Samples.NOW + 540_000, true, true), "Sunday walkers", {}, {}, {})
    }

    @Test fun inviteRequest() = shoot("invite_request", dark = true) {
        InviteScreen(InviteUiState.Request("Jana", 0xFF009E73.toInt(), "4271", Samples.NOW + 500_000), "Sunday walkers", {}, {}, {})
    }

    @Test fun joinForm() = shoot("join") {
        JoinScreen(JoinScreenState("Jana", code = "ABCD2345"), {}, {}, {}, {}, { true }, {}, {}, {})
    }

    @Test fun joinWaiting() = shoot("join_waiting") {
        JoinScreen(JoinScreenState("Jana", join = JoinUiState.WaitingForApproval("4271", "Petr")), {}, {}, {}, {}, { true }, {}, {}, {})
    }

    @Test fun settings() = shoot("settings") {
        GroupSettingsScreen(GroupSettingsScreenState(GroupSettingsUi("Alex", notifyMemberAlarms = true), listOf(TransportStatusUi(TransportKind.NEARBY), TransportStatusUi(TransportKind.LAN))), {}, {})
    }

    @Config(sdk = [35], qualifiers = "cs-w412dp-h915dp-xxhdpi")
    @Test fun detailCsDark() = shoot("detail_cs_dark", dark = true) {
        GroupDetailScreen(GroupDetailScreenState(Samples.detail(), loaded = true), GroupDetailActions(), emptyFlow(), sessionRunning = true)
    }

    @Config(sdk = [35], qualifiers = "cs-w412dp-h915dp-xxhdpi")
    @Test fun homeCs() = shoot("home_cs") {
        GroupHomeScreen(GroupHomeUiState(GroupAvailability.READY, emptyList(), loaded = true), {}, {}, {}, {}, {})
    }

    @Test fun strip() = shoot("strip") {
        GroupStrip(
            GroupStripUi("g1", "Sunday walkers", "Hřebeny", listOf(Samples.me, Samples.petr, Samples.jana, Samples.tomas), SyncUi(3, 3, 0, Samples.NOW)),
            {}, {},
        )
    }
}
