@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.groupui

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.groupui.ui.LeaderboardActions
import app.fieldtick.groupui.ui.LeaderboardScreen
import app.fieldtick.groupui.vm.LeaderboardUiState
import app.fieldtick.model.board.BoardEntry
import app.fieldtick.model.board.BoardKind
import app.fieldtick.model.board.BoardSet
import app.fieldtick.model.board.Leaderboard
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The leaderboard's share action in the top bar and the explanation of "Fair comparison". */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class LeaderboardShareTest {
    @get:Rule val compose = createComposeRule()

    private fun e(rank: Int, name: String, mine: Boolean = false) =
        BoardEntry(rank, "k$rank", name, 0xFF009E73.toInt(), mine, true, 3.2 - rank * 0.4, "f$rank", "Find $rank", 0.31)

    private val set = BoardSet(BoardKind.entries.map { Leaderboard(it, listOf(e(1, "Petr"), e(2, "Alex", true), e(3, "Jana"))) }, 3, false)
    private val empty = BoardSet(BoardKind.entries.map { Leaderboard(it, emptyList()) }, 0, false)

    private class Calls : (String) -> Unit {
        val calls = mutableListOf<String>()
        override fun invoke(p1: String) { calls += p1 }
    }

    private fun show(set: BoardSet, calls: Calls = Calls(), dark: Boolean = false) {
        compose.setContent {
            MaterialExpressiveTheme(colorScheme = if (dark) FieldTickPalettes.dark else FieldTickPalettes.light, motionScheme = MotionScheme.expressive()) {
                LeaderboardScreen(
                    LeaderboardUiState(loaded = true, groupName = "Sunday walkers", canSwitchScope = true, set = set, outings = emptyList()),
                    LeaderboardActions(onShareCsv = { calls("csv") }, onShareImage = { calls("image") }),
                    emptyFlow(),
                )
            }
        }
        compose.waitForIdle()
    }

    private fun shot(name: String) {
        val dir = java.io.File(System.getenv("AUDIT_DIR") ?: "build/auditshots").also { it.mkdirs() }
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        java.io.File(dir, "lb_$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun topBarShareOpensTheExportOptionsAndKeepsTheRouteInCharge() {
        val calls = Calls()
        show(set, calls)
        shot("top_bar")
        compose.onNodeWithContentDescription("Share or export").assertIsEnabled().performClick()
        compose.waitForIdle()
        shot("menu")
        compose.onNodeWithText("CSV", substring = true).performClick()
        assertThat(calls.calls).containsExactly("csv")
        compose.onNodeWithContentDescription("Share or export").performClick()
        compose.onNodeWithText("image", substring = true, ignoreCase = true).performClick()
        assertThat(calls.calls).containsExactly("csv", "image").inOrder()
    }

    @Test fun shareIsDisabledWhileThereIsNothingToExport() {
        show(empty)
        compose.onNodeWithContentDescription("Share or export").assertIsNotEnabled()
    }

    @Test fun fairComparisonHasAnExplanation() {
        show(set)
        compose.onNode(hasContentDescription("What does “Fair comparison” mean?")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Each person is ranked by how many times", substring = true).assertExists()
        shot("fair_info")
    }

    @Test @Config(qualifiers = "cs-w360dp-h800dp-night-xhdpi")
    fun czechTopBarDark() {
        show(set, dark = true)
        compose.onNodeWithContentDescription("Sdílet nebo exportovat").assertExists()
        shot("top_bar_cs_dark")
    }
}
