@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.groupui

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.LocalNowWallMs
import app.fieldtick.groupui.model.HistoryChoice
import app.fieldtick.groupui.model.InviteUiState
import app.fieldtick.groupui.ui.GroupDetailActions
import app.fieldtick.groupui.ui.GroupDetailScreen
import app.fieldtick.groupui.ui.InviteScreen
import app.fieldtick.groupui.vm.GroupDetailScreenState
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * group-orgs screens (GROUP_MODE.md 16): organizers in the member list, the organizer actions with their confirmation, the "last
 * organizer" guard and the history choice on the approval card, in en / cs / sk and dark. Images go to `build/outputs/orgshots`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class GroupOrgsRenderTest {
    @get:Rule val compose = createComposeRule()
    private val dir = java.io.File("build/outputs/orgshots").also { it.mkdirs() }

    private fun shoot(name: String, dark: Boolean = false, content: @Composable () -> Unit) {
        compose.setContent {
            MaterialExpressiveTheme(colorScheme = if (dark) FieldTickPalettes.dark else FieldTickPalettes.light, motionScheme = MotionScheme.expressive()) {
                CompositionLocalProvider(LocalNowWallMs provides Samples.NOW) { content() }
            }
        }
        compose.waitForIdle()
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        java.io.File(dir, "orgs_$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun twoOrganizers() = Samples.detail(iAmOrganizer = true).let { d -> d.copy(members = d.members.map { if (it.id == "m-petr") it.copy(isOrganizer = true) else it }) }

    @Test fun theLastOrganizerIsToldToHandOverInsteadOfLeaving() {
        shoot("last_organizer") { GroupDetailScreen(GroupDetailScreenState(Samples.detail(iAmOrganizer = true), loaded = true), GroupDetailActions(), emptyFlow()) }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("You are the only organizer", substring = true))
        assertThat(compose.onAllNodesWithText("Leave group").fetchSemanticsNodes()).isEmpty()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Organizers: Alex"))
    }

    @Test fun withTwoOrganizersAnyCanLeaveAndPromoteIsConfirmed() {
        var promoted: String? = null
        shoot("two_organizers") { GroupDetailScreen(GroupDetailScreenState(twoOrganizers(), loaded = true), GroupDetailActions(onPromote = { promoted = it }), emptyFlow()) }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Organizers: Alex, Petr"))
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Leave group"))
        compose.onNodeWithText("Leave group").assertHasClickAction()
        compose.onNode(hasScrollAction()).performScrollToNode(hasContentDescription("Actions for Jana"))
        compose.onNodeWithContentDescription("Actions for Jana").performClick()
        compose.onNodeWithText("Make organizer").performClick()
        compose.onNodeWithText("Make Jana an organizer?").assertExists()
        compose.onAllNodesWithText("Make organizer")[0].performClick()
        compose.waitForIdle()
        assertThat(promoted).isEqualTo("m-jana")
    }

    @Config(sdk = [35], qualifiers = "cs-w412dp-h915dp-night-xxhdpi")
    @Test fun organizersCsDark() = shoot("two_organizers_cs_dark", dark = true) {
        GroupDetailScreen(GroupDetailScreenState(twoOrganizers(), loaded = true), GroupDetailActions(), emptyFlow())
    }

    @Test fun theApprovalCardOffersTheHistoryChoice() {
        var chosen: HistoryChoice by mutableStateOf(HistoryChoice.None)
        shoot("approve_history") {
            InviteScreen(InviteUiState.Request("Jana", 0xFF009E73.toInt(), "4271", Samples.NOW + 300_000), "Sunday walkers", {}, {}, {},
                history = chosen, onHistory = { chosen = it })
        }
        compose.onNodeWithText("What can Jana see from before?").performScrollTo()
        compose.onNodeWithText("Only from now on").assertIsSelected()
        compose.onNodeWithText("The last 7 days").performScrollTo().performClick()
        compose.waitForIdle()
        assertThat(chosen).isEqualTo(HistoryChoice.Days(7))
        compose.onNodeWithText("Custom").performScrollTo().performClick()
        compose.waitForIdle()
        assertThat(chosen is HistoryChoice.Days || chosen is HistoryChoice.Outings).isTrue()
        compose.onNodeWithText("Outings").performScrollTo().performClick()
        compose.waitForIdle()
        assertThat(chosen).isInstanceOf(HistoryChoice.Outings::class.java)
    }

    @Config(sdk = [35], qualifiers = "sk-w412dp-h915dp-xxhdpi")
    @Test fun approvalHistorySk() = shoot("approve_history_sk") {
        var h by remember { mutableStateOf<HistoryChoice>(HistoryChoice.Days(30)) }
        InviteScreen(InviteUiState.Request("Jana", 0xFF009E73.toInt(), "4271", Samples.NOW + 300_000), "Nedeľní chodci", {}, {}, {}, history = h, onHistory = { h = it })
    }

    /** group-decisions: a member who is no organizer sees what the new member gets instead of the choice (approval card and invitation). */
    @Test fun aMemberSeesFromNowOnInsteadOfTheHistoryChoice() {
        shoot("approve_history_member") {
            InviteScreen(InviteUiState.Request("Jana", 0xFF009E73.toInt(), "4271", Samples.NOW + 300_000), "Sunday walkers", {}, {}, {},
                history = HistoryChoice.None, canShareHistory = false)
        }
        compose.onNodeWithText("New members see outings from now on").performScrollTo()
        compose.onNodeWithText("Only an organizer can share earlier outings. An outing that is running now is shared.").assertExists()
        assertThat(compose.onAllNodesWithText("What can Jana see from before?").fetchSemanticsNodes()).isEmpty()
        assertThat(compose.onAllNodesWithText("Everything").fetchSemanticsNodes()).isEmpty()
    }

    @Config(sdk = [35], qualifiers = "cs-w412dp-h915dp-night-xxhdpi")
    @Test fun aMemberWaitingInvitationCsDark() = shoot("invite_waiting_member_cs_dark", dark = true) {
        InviteScreen(InviteUiState.Waiting("ft-grp1:" + "A".repeat(60), "ABCD2345", Samples.NOW + 600_000, nearbyAvailable = true, lanAvailable = true),
            "Nedělní chodci", {}, {}, {}, history = HistoryChoice.None, canShareHistory = false)
    }

    /** group-decisions: removing an organizer says that it loses the role too (Remove / Cancel, the destructive one in the error colour). */
    @Test fun removingAnOrganizerHasItsOwnConfirmation() {
        var removed: String? = null
        shoot("remove_organizer") { GroupDetailScreen(GroupDetailScreenState(twoOrganizers(), loaded = true), GroupDetailActions(onRemoveMember = { removed = it }), emptyFlow()) }
        compose.onNode(hasScrollAction()).performScrollToNode(hasContentDescription("Actions for Petr"))
        compose.onNodeWithContentDescription("Actions for Petr").performClick()
        compose.onNodeWithText("Remove").performClick()
        compose.onNodeWithText("Petr is an organizer. Remove them as organizer and from the group?").assertExists()
        compose.onNodeWithText("Cancel").assertHasClickAction()
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        java.io.File(dir, "orgs_remove_organizer_dialog.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        compose.onAllNodesWithText("Remove")[0].performClick()
        compose.waitForIdle()
        assertThat(removed).isEqualTo("m-petr")
        // a member who is no organizer keeps the plain question
        compose.onNode(hasScrollAction()).performScrollToNode(hasContentDescription("Actions for Jana"))
        compose.onNodeWithContentDescription("Actions for Jana").performClick()
        compose.onNodeWithText("Remove").performClick()
        compose.onNodeWithText("Remove Jana?").assertExists()
    }

    @Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi", fontScale = 1.3f)
    @Test fun invitationWaitingWithHistoryLargeFont() = shoot("invite_waiting_history_font") {
        InviteScreen(InviteUiState.Waiting("ft-grp1:" + "A".repeat(60), "ABCD2345", Samples.NOW + 600_000, nearbyAvailable = true, lanAvailable = true),
            "Sunday walkers", {}, {}, {}, history = HistoryChoice.Outings(3))
    }
}
