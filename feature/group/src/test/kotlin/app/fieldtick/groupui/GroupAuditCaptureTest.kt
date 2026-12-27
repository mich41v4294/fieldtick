@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.groupui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.LocalNowWallMs
import app.fieldtick.groupui.model.GroupAvailability
import app.fieldtick.groupui.model.GroupSettingsUi
import app.fieldtick.groupui.model.GroupSummaryUi
import app.fieldtick.groupui.model.HistoryChoice
import app.fieldtick.groupui.model.InviteFailure
import app.fieldtick.groupui.model.InviteUiState
import app.fieldtick.groupui.model.JoinFailure
import app.fieldtick.groupui.model.JoinUiState
import app.fieldtick.groupui.model.PastGroupUi
import app.fieldtick.groupui.model.PastReason
import app.fieldtick.groupui.model.TransportKind
import app.fieldtick.groupui.model.TransportStatusUi
import app.fieldtick.groupui.ui.CreateGroupScreen
import app.fieldtick.groupui.ui.GroupDetailActions
import app.fieldtick.groupui.ui.GroupDetailScreen
import app.fieldtick.groupui.ui.GroupHomeScreen
import app.fieldtick.groupui.ui.GroupSettingsScreen
import app.fieldtick.groupui.ui.InviteScreen
import app.fieldtick.groupui.ui.JoinScreen
import app.fieldtick.groupui.ui.LeaderboardActions
import app.fieldtick.groupui.ui.LeaderboardScreen
import app.fieldtick.groupui.vm.CreateGroupUiState
import app.fieldtick.groupui.vm.GroupDetailScreenState
import app.fieldtick.groupui.vm.GroupHomeUiState
import app.fieldtick.groupui.vm.GroupSettingsScreenState
import app.fieldtick.groupui.vm.JoinScreenState
import app.fieldtick.groupui.vm.LeaderboardUiState
import app.fieldtick.model.board.BoardEntry
import app.fieldtick.model.board.BoardKind
import app.fieldtick.model.board.BoardSet
import app.fieldtick.model.board.Leaderboard
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * UI/UX audit capture (no assertions, no goldens): every group screen in cs dark at 360 dp / font 1.3 and in en light at expanded
 * width, so flaws such as bare text actions are visible. Images go to the audit folder given by AUDIT_DIR (or build/auditshots).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class GroupAuditCaptureTest {
    @get:Rule val compose = createComposeRule()
    private val dir = java.io.File(System.getenv("AUDIT_DIR") ?: "build/auditshots").also { it.mkdirs() }

    private enum class Cfg(val tag: String, val q: String, val dark: Boolean, val font: Float) {
        CS_DARK_13("cs_dark_f13", "cs-w360dp-h800dp-night-xhdpi", true, 1.3f),
        EN_LIGHT("en_light_f10", "en-w360dp-h800dp-notnight-xhdpi", false, 1.0f),
        SK_DARK_20("sk_dark_f20", "sk-w360dp-h800dp-night-xhdpi", true, 2.0f),
        EN_EXPANDED("en_light_expanded", "en-w840dp-h900dp-notnight-xhdpi", false, 1.0f),
        EN_LIGHT_20("en_light_f20", "en-w360dp-h800dp-notnight-xhdpi", false, 2.0f),
    }

    private fun capture(name: String, cfg: Cfg, dialog: Boolean = false, content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers(cfg.q)
        RuntimeEnvironment.setFontScale(cfg.font)
        compose.setContent {
            MaterialExpressiveTheme(colorScheme = if (cfg.dark) FieldTickPalettes.dark else FieldTickPalettes.light, motionScheme = MotionScheme.expressive()) {
                CompositionLocalProvider(LocalNowWallMs provides Samples.NOW) { Box(Modifier.fillMaxSize()) { content() } }
            }
        }
        compose.waitForIdle()
        val node = if (dialog) compose.onNode(isDialog()) else compose.onRoot()
        val bmp = node.captureToImage().asAndroidBitmap()
        java.io.File(dir, "grp_${name}_${cfg.tag}.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun all(name: String, dialog: Boolean = false, content: @Composable () -> Unit) = capture(name, Cfg.valueOf(System.getenv("AUDIT_CFG") ?: "CS_DARK_13"), dialog, content)

    private val removed = PastGroupUi("g2", "k2", "Ore hunters", PastReason.REMOVED, friendsData = true, decisionPending = true)
    private val left = PastGroupUi("g3", "k3", "Old walkers", PastReason.LEFT, friendsData = true)
    private val dissolved = PastGroupUi(null, "k4", "Autumn crew", PastReason.DISSOLVED, friendsData = false)
    private val twoOrg = Samples.detail(iAmOrganizer = true).let { d -> d.copy(members = d.members.map { if (it.id == "m-petr") it.copy(isOrganizer = true) else it }) }

    @Test fun home() = all("home") {
        GroupHomeScreen(GroupHomeUiState(GroupAvailability.READY, listOf(GroupSummaryUi("g1", "Sunday walkers", 4, "Hřebeny", 2), GroupSummaryUi("g2", "Club", 6)), loaded = true, pastGroups = listOf(removed, left, dissolved)), {}, {}, {}, {}, {})
    }
    @Test fun homeEmpty() = all("home_empty") { GroupHomeScreen(GroupHomeUiState(GroupAvailability.READY, emptyList(), loaded = true), {}, {}, {}, {}, {}) }
    @Test fun create() = all("create") { CreateGroupScreen(CreateGroupUiState("Sunday walkers", "Alex"), {}, {}, {}, {}, {}, {}) }
    @Test fun detailMember() = all("detail_member") { GroupDetailScreen(GroupDetailScreenState(Samples.detail(), loaded = true), GroupDetailActions(), emptyFlow(), sessionRunning = true) }
    @Test fun detailOrganizers() = all("detail_orgs") { GroupDetailScreen(GroupDetailScreenState(twoOrg, loaded = true), GroupDetailActions(), emptyFlow()) }
    @Test fun detailNoOuting() = all("detail_no_outing") { GroupDetailScreen(GroupDetailScreenState(Samples.detail(iAmOrganizer = true, withOuting = false), loaded = true), GroupDetailActions(), emptyFlow()) }
    @Test fun inviteWaiting() = all("invite_waiting") { InviteScreen(InviteUiState.Waiting("ft-grp1:" + "Ab3-".repeat(40), "ABCD2345", Samples.NOW + 540_000, true, true), "Sunday walkers", {}, {}, {}) }
    @Test fun inviteRequest() = all("invite_request") { InviteScreen(InviteUiState.Request("Jana", 0xFF009E73.toInt(), "4271", Samples.NOW + 500_000), "Sunday walkers", {}, {}, {}, history = HistoryChoice.Days(7), onHistory = {}) }
    @Test fun inviteExpired() = all("invite_expired") { InviteScreen(InviteUiState.Expired, "Sunday walkers", {}, {}, {}, onNewInvite = {}) }
    @Test fun inviteFailed() = all("invite_failed") { InviteScreen(InviteUiState.Failed(InviteFailure.UNKNOWN), "Sunday walkers", {}, {}, {}, onNewInvite = {}) }
    @Test fun joinForm() = all("join_form") { JoinScreen(JoinScreenState("Jana", code = "ABCD2345"), {}, {}, {}, {}, { true }, {}, {}, {}) }
    @Test fun joinSearching() = all("join_searching") { JoinScreen(JoinScreenState("Jana", code = "ABCD2345", join = JoinUiState.Connecting, viaCode = true), {}, {}, {}, {}, { true }, {}, {}, {}) }
    @Test fun joinSlow() = all("join_slow") { JoinScreen(JoinScreenState("Jana", code = "ABCD2345", join = JoinUiState.Connecting, slow = true, viaCode = true), {}, {}, {}, {}, { true }, {}, {}, {}) }
    @Test fun joinWaiting() = all("join_waiting") { JoinScreen(JoinScreenState("Jana", join = JoinUiState.WaitingForApproval("4271", "Petr")), {}, {}, {}, {}, { true }, {}, {}, {}) }
    @Test fun joinRemoved() = all("join_removed") { JoinScreen(JoinScreenState("Jana", join = JoinUiState.Failed(JoinFailure.REMOVED)), {}, {}, {}, {}, { true }, {}, {}, {}) }
    @Test fun joinAlready() = all("join_already") { JoinScreen(JoinScreenState("Jana", join = JoinUiState.Failed(JoinFailure.ALREADY_MEMBER)), {}, {}, {}, {}, { true }, {}, {}, {}) }
    @Test fun joinWrongCode() = all("join_wrong_code") { JoinScreen(JoinScreenState("Jana", code = "ABCD2345", join = JoinUiState.Failed(JoinFailure.WRONG_CODE)), {}, {}, {}, {}, { true }, {}, {}, {}) }
    @Test fun settings() = all("settings") { GroupSettingsScreen(GroupSettingsScreenState(GroupSettingsUi("Alex", notifyMemberAlarms = true), listOf(TransportStatusUi(TransportKind.NEARBY), TransportStatusUi(TransportKind.LAN))), {}, {}) }
    @Test fun leaderboard() = all("leaderboard") {
        fun e(rank: Int, name: String, mine: Boolean = false) = BoardEntry(rank, "k$rank", name, 0xFF009E73.toInt(), mine, true, 3.2 - rank * 0.4, "f$rank", "Find $rank", 0.31)
        val set = BoardSet(BoardKind.entries.map { Leaderboard(it, listOf(e(1, "Petr"), e(2, "Alex", true), e(3, "Jana"))) }, 3, false)
        LeaderboardScreen(LeaderboardUiState(loaded = true, groupName = "Sunday walkers", canSwitchScope = true, set = set, outings = emptyList()), LeaderboardActions(), emptyFlow())
    }
}
