@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.groupui

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.LocalNowWallMs
import app.fieldtick.groupui.model.InviteFailure
import app.fieldtick.groupui.model.InviteUiState
import app.fieldtick.groupui.model.JoinFailure
import app.fieldtick.groupui.model.JoinUiState
import app.fieldtick.groupui.model.SyncUi
import app.fieldtick.groupui.model.TransportKind
import app.fieldtick.groupui.model.TransportProblem
import app.fieldtick.groupui.model.TransportStatusUi
import app.fieldtick.groupui.ui.GroupDetailActions
import app.fieldtick.groupui.ui.GroupDetailScreen
import app.fieldtick.groupui.ui.InviteScreen
import app.fieldtick.groupui.ui.JoinScreen
import app.fieldtick.groupui.vm.GroupDetailScreenState
import app.fieldtick.groupui.vm.JoinScreenState
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Round-2 states of the group screens (invitation while group mode starts, a failed invitation with its way out, joining a group I
 * am in, the sync card's transport reasons) in en / cs / sk, light and dark. Images go to `build/outputs/r2shots` for viewing
 * (no goldens); the assertions check that every error offers an action.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class GroupScreensR2RenderTest {
    @get:Rule val compose = createComposeRule()
    private val dir = java.io.File("build/outputs/r2shots").also { it.mkdirs() }

    private fun shoot(name: String, dark: Boolean = false, content: @Composable () -> Unit) {
        compose.setContent {
            MaterialExpressiveTheme(colorScheme = if (dark) FieldTickPalettes.dark else FieldTickPalettes.light, motionScheme = MotionScheme.expressive()) {
                CompositionLocalProvider(LocalNowWallMs provides Samples.NOW) { content() }
            }
        }
        compose.waitForIdle()
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        java.io.File(dir, "r2_$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val radioOff = SyncUi(0, 3, 0, Samples.NOW - 300_000, listOf(
        TransportStatusUi(TransportKind.NEARBY, TransportProblem.NEEDS_PERMISSION), TransportStatusUi(TransportKind.LAN, TransportProblem.NO_NETWORK),
    ))

    @Test fun inviteStarting() = shoot("invite_starting") {
        InviteScreen(InviteUiState.Starting, "Sunday walkers", {}, {}, {})
    }

    @Test fun inviteFailedOffersANewInvitation() {
        shoot("invite_failed") { InviteScreen(InviteUiState.Failed(InviteFailure.UNKNOWN), "Sunday walkers", {}, {}, {}, onNewInvite = {}) }
        compose.onNodeWithText("New invitation").assertHasClickAction()
    }

    @Config(sdk = [35], qualifiers = "cs-w412dp-h915dp-night-xxhdpi")
    @Test fun inviteExpiredCsDark() {
        shoot("invite_expired_cs_dark", dark = true) { InviteScreen(InviteUiState.Expired, "Nedělní výlet", {}, {}, {}, onNewInvite = {}) }
        compose.onNodeWithText("Nová pozvánka").assertHasClickAction()
    }

    @Test fun joinAlreadyMember() {
        shoot("join_already_member") { JoinScreen(JoinScreenState("Jana", join = JoinUiState.Failed(JoinFailure.ALREADY_MEMBER)), {}, {}, {}, {}, { true }, {}, {}, {}) }
        compose.onNodeWithText("Done").assertHasClickAction()
    }

    @Config(sdk = [35], qualifiers = "sk-w412dp-h915dp-xxhdpi")
    @Test fun joinAlreadyMemberSk() = shoot("join_already_member_sk") {
        JoinScreen(JoinScreenState("Jana", join = JoinUiState.Failed(JoinFailure.ALREADY_MEMBER)), {}, {}, {}, {}, { true }, {}, {}, {})
    }

    @Test fun detailSaysWhyNobodyIsReachable() {
        var asked = false
        shoot("detail_transport_reasons") { GroupDetailScreen(GroupDetailScreenState(Samples.detail(sync = radioOff), loaded = true), GroupDetailActions(onAllowNearby = { asked = true }), emptyFlow()) }
        compose.onNodeWithText("Allow nearby devices").assertHasClickAction()
        compose.onNodeWithText("Not connected to Wi-Fi or a hotspot", substring = true).assertExists()
    }

    @Config(sdk = [35], qualifiers = "sk-w412dp-h915dp-night-xxhdpi")
    @Test fun detailTransportReasonsSkDark() = shoot("detail_transport_reasons_sk_dark", dark = true) {
        GroupDetailScreen(
            GroupDetailScreenState(Samples.detail(sync = SyncUi(0, 3, 0, null, listOf(TransportStatusUi(TransportKind.NEARBY, TransportProblem.RADIO_OFF), TransportStatusUi(TransportKind.LAN, TransportProblem.ISOLATED)))), loaded = true),
            GroupDetailActions(), emptyFlow(),
        )
    }

    @Config(sdk = [35], qualifiers = "cs-w412dp-h915dp-night-xxhdpi")
    @Test fun detailFailedCsDark() = shoot("detail_failed_cs_dark", dark = true) {
        GroupDetailScreen(GroupDetailScreenState(Samples.detail(iAmOrganizer = true), loaded = true, failed = true), GroupDetailActions(), emptyFlow())
    }
}
