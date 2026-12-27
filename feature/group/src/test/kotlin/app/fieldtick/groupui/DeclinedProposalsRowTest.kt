@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.groupui

import android.graphics.Bitmap
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.LocalNowWallMs
import app.fieldtick.groupui.ui.GroupDetailActions
import app.fieldtick.groupui.ui.GroupDetailScreen
import app.fieldtick.groupui.vm.GroupDetailScreenState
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

/**
 * "Declined sweep proposals (n)" on the group screen (e2e round 1: a member with no area of their own could not find the way back to
 * a proposal answered "Not now"). Renders go to `build/group-fix-r1/` (no goldens).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class DeclinedProposalsRowTest {
    @get:Rule val compose = createComposeRule()

    private var opened = 0

    private fun show(declined: Int, dark: Boolean = false) {
        compose.setContent {
            MaterialExpressiveTheme(colorScheme = if (dark) FieldTickPalettes.dark else FieldTickPalettes.light, motionScheme = MotionScheme.expressive()) {
                CompositionLocalProvider(LocalNowWallMs provides Samples.NOW) {
                    GroupDetailScreen(
                        state = GroupDetailScreenState(Samples.detail().copy(declinedProposals = declined), loaded = true),
                        actions = GroupDetailActions(onOpenProposals = { opened++ }),
                        messages = emptyFlow(),
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun save(name: String) {
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        val dir = File("build/group-fix-r1").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun theRowShowsTheCountAndOpensTheList() {
        show(declined = 2)
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Declined sweep proposals (2)"))
        compose.onNodeWithText("Declined sweep proposals (2)").assertExists()
        compose.onNodeWithText("Accept one later on the map").assertExists()
        save("group_detail_proposals_light")
        compose.onNodeWithText("Declined sweep proposals (2)").performClick()
        assertThat(opened).isEqualTo(1)
    }

    @Test fun noRowWithoutDeclinedProposals() {
        show(declined = 0)
        compose.onNodeWithText("Declined sweep proposals", substring = true).assertDoesNotExist()
    }

    @Test fun czechDark() {
        RuntimeEnvironment.setQualifiers("+cs"); RuntimeEnvironment.setQualifiers("+night")
        RuntimeEnvironment.setFontScale(1.5f)
        show(declined = 1, dark = true)
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Odmítnuté návrhy prohledání (1)"))
        compose.onNodeWithText("Odmítnuté návrhy prohledání (1)").assertExists()
        save("group_detail_proposals_cs_dark_font15")
    }
}
