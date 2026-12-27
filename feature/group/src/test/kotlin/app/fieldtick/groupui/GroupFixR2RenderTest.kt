@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.groupui

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.LocalNowWallMs
import app.fieldtick.groupui.model.GroupStripUi
import app.fieldtick.groupui.model.InviteUiState
import app.fieldtick.groupui.model.JoinUiState
import app.fieldtick.groupui.model.OutingPhase
import app.fieldtick.groupui.model.OutingUi
import app.fieldtick.groupui.model.SyncUi
import app.fieldtick.groupui.ui.GroupDetailActions
import app.fieldtick.groupui.ui.GroupDetailScreen
import app.fieldtick.groupui.ui.GroupStrip
import app.fieldtick.groupui.ui.InviteScreen
import app.fieldtick.groupui.ui.JoinScreen
import app.fieldtick.groupui.vm.GroupDetailScreenState
import app.fieldtick.groupui.vm.JoinScreenState
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * States added by the round-2 fix pass: a join that finds nobody (E2E-6), the group's second running outing and who is on which
 * (split group), a join request from someone with a removed member's name (E2E-15) and a long group name in the title. Images go to
 * `build/outputs/r2fix` for viewing (no goldens).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class GroupFixR2RenderTest {
    @get:Rule val compose = createComposeRule()
    private val dir = java.io.File("build/outputs/r2fix").also { it.mkdirs() }

    private fun shoot(name: String, dark: Boolean = false, content: @Composable () -> Unit) {
        compose.setContent {
            MaterialExpressiveTheme(colorScheme = if (dark) FieldTickPalettes.dark else FieldTickPalettes.light, motionScheme = MotionScheme.expressive()) {
                CompositionLocalProvider(LocalNowWallMs provides Samples.NOW) { content() }
            }
        }
        compose.waitForIdle()
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        java.io.File(dir, "$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Composable
    private fun join(state: JoinScreenState, onCancel: () -> Unit = {}, onAgain: () -> Unit = {}) =
        JoinScreen(state, {}, {}, {}, {}, { true }, {}, onRetry = onCancel, onOpenGroup = {}, onSearchAgain = onAgain)

    @Test fun searchingHasCancel() {
        var cancelled = false
        shoot("join_searching") { join(JoinScreenState("Jana", code = "ABCD2345", join = JoinUiState.Connecting, viaCode = true), onCancel = { cancelled = true }) }
        compose.onNodeWithText("Cancel").assertHasClickAction().performClick()
        assertThat(cancelled).isTrue()
    }

    @Test fun aTypedCodeThatFindsNobodySaysCheckTheCode() {
        var again = false
        shoot("join_slow_code") { join(JoinScreenState("Jana", code = "ABCD2345", join = JoinUiState.Connecting, slow = true, viaCode = true), onAgain = { again = true }) }
        compose.onNodeWithText("No phone with this code nearby", substring = true).assertExists()
        compose.onNodeWithText("never count against the invitation", substring = true).assertExists()
        compose.onNodeWithText("Edit code").assertHasClickAction()
        compose.onNodeWithText("Try again").assertHasClickAction().performClick()
        assertThat(again).isTrue()
    }

    @Config(sdk = [35], qualifiers = "cs-w412dp-h915dp-night-xxhdpi")
    @Test fun aScannedInvitationThatFindsNobodyCsDark() = shoot("join_slow_qr_cs_dark", dark = true) {
        join(JoinScreenState("Jana", join = JoinUiState.Connecting, slow = true, viaCode = false))
    }

    private val south = OutingUi("o2", "South ridge", OutingPhase.ACTIVE, Samples.NOW - 1_800_000, "Jana", joined = false)
    private fun split() = Samples.detail().let { d ->
        d.copy(
            members = d.members.map { m -> m.copy(outingName = if (m.id == "m-jana") "South ridge" else "Hřebeny") },
            otherOutings = listOf(south),
        )
    }

    @Test fun aSplitGroupShowsBothOutingsAndAsksBeforeSwitching() {
        var joined: String? = null
        shoot("detail_split") { GroupDetailScreen(GroupDetailScreenState(split(), loaded = true), GroupDetailActions(onJoinOuting = { id, _ -> joined = id }), emptyFlow()) }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Also running: South ridge"))
        compose.onNodeWithText("Join this outing").performClick()
        compose.onNodeWithText("Switch to “South ridge”?").assertExists()
        compose.onNodeWithText("Switch").performClick()
        assertThat(joined).isEqualTo("o2")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("On “South ridge”", substring = true))
    }

    @Config(sdk = [35], qualifiers = "sk-w412dp-h915dp-night-xxhdpi")
    @Test fun aSplitGroupSkDark() = shoot("detail_split_sk_dark", dark = true) {
        GroupDetailScreen(GroupDetailScreenState(split(), loaded = true), GroupDetailActions(), emptyFlow())
    }

    @Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi", fontScale = 1.3f)
    @Test fun theStripMarksAFriendOnTheOtherOuting() = shoot("strip_split_font13") {
        GroupStrip(
            GroupStripUi("g1", "Sunday walkers", "Hřebeny", listOf(Samples.me, Samples.petr, Samples.jana.copy(outingName = "South ridge")), SyncUi(1, 2)),
            onOpenMember = {}, onOpenGroup = {},
        )
    }

    @Test fun aRequestWithARemovedMembersNameWarns() {
        shoot("invite_removed_name") {
            InviteScreen(InviteUiState.Request("Bravo", 0xFF56B4E9.toInt(), "482913", Samples.NOW + 300_000, sameNameRemoved = true), "Sunday walkers", {}, {}, {})
        }
        compose.onNodeWithText("A member named Bravo was removed from this group earlier", substring = true).assertExists()
    }

    @Config(sdk = [35], qualifiers = "cs-w412dp-h915dp-xxhdpi")
    @Test fun aLongGroupNameTakesTwoLinesAndIsReadWhole() {
        val long = "Pátrání po uranových haldách v Krušných horách a okolí Jáchymova"
        shoot("detail_long_title_cs") { GroupDetailScreen(GroupDetailScreenState(Samples.detail().copy(name = long), loaded = true), GroupDetailActions(), emptyFlow()) }
        compose.onNodeWithContentDescription(long).assertExists()
    }
}
