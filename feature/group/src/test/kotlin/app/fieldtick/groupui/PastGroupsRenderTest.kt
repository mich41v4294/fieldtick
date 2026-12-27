@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.groupui

import android.graphics.Bitmap
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.LocalNowWallMs
import app.fieldtick.groupui.model.InviteUiState
import app.fieldtick.groupui.model.PastGroupUi
import app.fieldtick.groupui.model.PastReason
import app.fieldtick.groupui.ui.GroupDetailActions
import app.fieldtick.groupui.ui.GroupDetailScreen
import app.fieldtick.groupui.ui.GroupHomeScreen
import app.fieldtick.groupui.ui.InviteScreen
import app.fieldtick.groupui.vm.GroupDetailScreenState
import app.fieldtick.groupui.vm.GroupHomeUiState
import app.fieldtick.groupui.model.GroupSummaryUi
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/**
 * Past groups, the "Delete friends' data from this group?" question, the start-outing dialog text and the invite's approved line
 * (group fix round 1). Renders go to `build/group-fix-r1/` (no goldens); the assertions are the lasting part.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class PastGroupsRenderTest {
    @get:Rule val compose = createComposeRule()

    private fun content(dark: Boolean = false, body: @Composable () -> Unit) {
        compose.setContent {
            MaterialExpressiveTheme(colorScheme = if (dark) FieldTickPalettes.dark else FieldTickPalettes.light, motionScheme = MotionScheme.expressive()) {
                CompositionLocalProvider(LocalNowWallMs provides Samples.NOW) { body() }
            }
        }
        compose.waitForIdle()
    }

    private fun save(node: SemanticsNodeInteraction, name: String) {
        val bmp = node.captureToImage().asAndroidBitmap()
        val dir = File("build/group-fix-r1").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val removed = PastGroupUi("g2", "k2", "Ore hunters", PastReason.REMOVED, friendsData = true, decisionPending = true)
    private val left = PastGroupUi("g3", "k3", "Old walkers", PastReason.LEFT, friendsData = true)
    private val waiting = PastGroupUi("g5", "k5", "Spring trip", PastReason.LEFT, friendsData = true, deletePending = true)
    private val deleted = PastGroupUi(null, "k4", "Autumn crew", PastReason.DISSOLVED, friendsData = false)

    private val kept = mutableListOf<String>(); private val deletes = mutableListOf<String>(); private val opened = mutableListOf<String>()

    private fun home(dark: Boolean = false) = content(dark) {
        GroupHomeScreen(
            state = GroupHomeUiState(groups = listOf(GroupSummaryUi("g1", "Sunday walkers", 4)), loaded = true, pastGroups = listOf(removed, left, waiting, deleted)),
            onBack = {}, onCreate = {}, onJoin = {}, onOpenGroup = {}, onOpenSettings = {},
            onOpenPast = { opened += it }, onKeepFriendsData = { kept += it }, onDeleteFriendsData = { deletes += it },
        )
    }

    @Test fun removalBannerAsksAndPastGroupsAreListedReadOnly() {
        home()
        compose.onNodeWithText("You were removed from Ore hunters").assertExists()
        save(compose.onRoot(), "home_removed_banner_light")
        compose.onNodeWithText("Keep").performClick()
        assertThat(kept).containsExactly("g2")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Past groups"))
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Delete friends' data from Old walkers"))
        compose.onNodeWithText("You left · friends' data kept, read-only").assertExists()
        compose.onNodeWithText("You left · friends' data is deleted once a friend has your leave").assertExists()
        compose.onNodeWithText("Dissolved · friends' data deleted").assertExists()
        // a group whose deletion already waits, or whose data is gone, offers no delete button
        compose.onNodeWithText("Delete friends' data from Spring trip").assertDoesNotExist()
        compose.onNodeWithText("Delete friends' data from Autumn crew").assertDoesNotExist()
        save(compose.onRoot(), "home_past_groups_light")
        compose.onNodeWithText("Autumn crew").performClick()
        assertThat(opened).containsExactly("k4")
        // deleting from the list asks first
        compose.onNodeWithText("Delete friends' data from Old walkers").performClick()
        compose.onNodeWithText("Delete friends' data from this group?").assertExists()
        save(compose.onNode(isDialog()), "friends_data_dialog_light")
        compose.onAllNodesWithTextInDialog("Delete").performClick()
        assertThat(deletes).containsExactly("g3")
    }

    @Test fun czechDarkLargeFont() {
        RuntimeEnvironment.setQualifiers("+cs"); RuntimeEnvironment.setQualifiers("+night"); RuntimeEnvironment.setFontScale(1.5f)
        home(dark = true)
        compose.onNodeWithText("Byli jste odebráni ze skupiny Ore hunters").assertExists()
        save(compose.onRoot(), "home_removed_banner_cs_dark_font15")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Dřívější skupiny"))
        save(compose.onRoot(), "home_past_groups_cs_dark_font15")
    }

    @Test fun leavingAsksAboutFriendsDataBeforeTheActionRuns() {
        val answers = mutableListOf<Boolean>()
        content {
            GroupDetailScreen(
                state = GroupDetailScreenState(Samples.detail(), loaded = true),
                actions = GroupDetailActions(onLeaveGroup = { answers += it }),
                messages = emptyFlow(),
            )
        }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Leave group"))
        compose.onNodeWithText("Leave group").performClick()
        // the confirmation dialog's own button
        compose.onAllNodesWithTextInDialog("Leave group").performClick()
        compose.onNodeWithText("Delete friends' data from this group?").assertExists()
        assertThat(answers).isEmpty()
        compose.onNodeWithText("Keep").performClick()
        assertThat(answers).containsExactly(false)
    }

    @Test fun startDialogSaysWhatHappens() {
        // The dialog's text field keeps Compose from ever being idle under Robolectric (also with a manual clock), so the dialog's
        // text block is rendered on its own, inside a surface like the dialog's.
        content { startInfo(running = true) }
        compose.onNodeWithText("Your running survey becomes part of this outing: Records shows it with the group's tracks and finds.").assertExists()
        compose.onNodeWithText("Friends get a notification and can join. Your own survey is never slowed down by the group.").assertExists()
        save(compose.onRoot(), "start_dialog_text_running_light")
    }

    @Test fun startDialogTextCzechDarkLargeFont() {
        RuntimeEnvironment.setQualifiers("+cs"); RuntimeEnvironment.setQualifiers("+night"); RuntimeEnvironment.setFontScale(1.5f)
        content(dark = true) { startInfo(running = false) }
        compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.ft_grp_link_new)).assertExists()
        save(compose.onRoot(), "start_dialog_text_new_cs_dark_font15")
    }

    @Composable
    private fun startInfo(running: Boolean) {
        androidx.compose.material3.Surface(
            shape = androidx.compose.material3.MaterialTheme.shapes.extraLarge, color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = androidx.compose.ui.Modifier.padding(24.dp).width(312.dp),
        ) {
            androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(24.dp)) {
                androidx.compose.material3.Text(stringResource(R.string.ft_grp_start_outing), style = androidx.compose.material3.MaterialTheme.typography.headlineSmall)
                androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.height(16.dp))
                app.fieldtick.groupui.ui.StartOutingInfo(running)
            }
        }
    }

    @Test fun approvedJoinerWithoutANameStillReadsWell() {
        content { InviteScreen(InviteUiState.Approved(""), "Sunday walkers", {}, {}, {}) }
        compose.onNodeWithText("Your friend joined the group.").assertExists()
        save(compose.onRoot(), "invite_approved_unnamed_light")
    }

    @Test fun aVoidedTypedCodeSaysTheQrStillWorks() {
        content {
            InviteScreen(InviteUiState.Waiting("ft-grp1:" + "Ab3-".repeat(40), "ABCD2345", Samples.NOW + 540_000, true, true, typedCodeVoided = true), "Sunday walkers", {}, {}, {})
        }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("The typed code no longer works. Scanning the QR code still does."))
        compose.onNodeWithText("The typed code no longer works. Scanning the QR code still does.").assertExists()
        compose.onNodeWithText("ABCD-2345", substring = true).assertDoesNotExist()
        save(compose.onRoot(), "invite_typed_code_voided_light")
    }

    @Test fun aRemovedPhoneIsToldKindlyWhyItCannotJoin() {
        content {
            app.fieldtick.groupui.ui.JoinScreen(
                app.fieldtick.groupui.vm.JoinScreenState(displayName = "Ben", join = app.fieldtick.groupui.model.JoinUiState.Failed(app.fieldtick.groupui.model.JoinFailure.REMOVED)),
                {}, {}, {}, {}, { false }, {}, onRetry = {}, onOpenGroup = {},
            )
        }
        compose.onNodeWithText("This group's organizer removed this phone from the group, so it cannot join again. Ask them if you think it is a mistake.").assertExists()
        compose.onNodeWithText("Try again").assertDoesNotExist() // trying again cannot help
        save(compose.onRoot(), "join_removed_light")
    }

    @Test fun removedCzechDark() {
        RuntimeEnvironment.setQualifiers("+cs"); RuntimeEnvironment.setQualifiers("+night"); RuntimeEnvironment.setFontScale(1.5f)
        content(dark = true) {
            app.fieldtick.groupui.ui.JoinScreen(
                app.fieldtick.groupui.vm.JoinScreenState(displayName = "Ben", join = app.fieldtick.groupui.model.JoinUiState.Failed(app.fieldtick.groupui.model.JoinFailure.REMOVED)),
                {}, {}, {}, {}, { false }, {}, onRetry = {}, onOpenGroup = {},
            )
        }
        compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.ft_grp_join_err_removed)).assertExists()
        save(compose.onRoot(), "join_removed_cs_dark_font15")
    }

    @Test fun approveScreenSaysWhosePhone() {
        content { InviteScreen(InviteUiState.Request("Ben", 0xFF56B4E9.toInt(), "3281", Samples.NOW + 600_000), "Sunday walkers", {}, {}, {}) }
        compose.onNodeWithText("Check that Ben's phone shows the same code:").assertExists()
        save(compose.onRoot(), "invite_request_light")
    }
}

/** The single node with [text] inside the open dialog (the screen behind it may show the same label). */
private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTextInDialog(text: String): SemanticsNodeInteraction =
    onNode(hasText(text) and androidx.compose.ui.test.hasAnyAncestor(isDialog()))
