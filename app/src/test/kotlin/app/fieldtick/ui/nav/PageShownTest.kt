package app.fieldtick.ui.nav

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.NavDisplay
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A page that closes itself right after it opens (a deleted find) must not crash `NavDisplay`. navigation3 1.2.2 crashes
 * ("Key AnimatedSceneKey(...) is missing in the map") when the close lands in the frame the opening transition ends: 17
 * frames after the shell's tab cross-fade starts, 13 after its back transition. The page waits for [LocalAwaitPageShown]
 * first, so every delay, those frames included, ends on the page underneath.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class PageShownTest(private val frames: Int, private val reveal: String) {
    @get:Rule val compose = createComposeRule()

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{1}, closes after {0} frames")
        fun params(): List<Array<Any>> = listOf("tab jump", "back").flatMap { reveal -> (0..30).map { arrayOf<Any>(it, reveal) } }
    }

    @Test fun `a page closing itself while it opens lands on the page below`() {
        // Shown by a cross-tab jump (Settings → Records › find, one change of the shown stack, as AppNavigator.navigateIn
        // does it), or uncovered by back from a page above it (a group page under its settings when the group is gone).
        val stack = if (reveal == "back") mutableStateListOf("live", "records", "find", "top") else mutableStateListOf("live", "settings")
        val provider = withPageShown<String> { key ->
            NavEntry(key) {
                if (key == "find") {
                    val awaitShown = LocalAwaitPageShown.current
                    LaunchedEffect(Unit) {
                        repeat(frames) { withFrameNanos { } }
                        awaitShown()
                        stack.removeAt(stack.lastIndex)
                    }
                }
                Text(key)
            }
        }
        compose.setContent {
            NavDisplay(
                backStack = stack,
                onBack = { stack.removeAt(stack.lastIndex) },
                // The shell's tab switch and back.
                transitionSpec = { fadeIn(tween(220, delayMillis = 60)) togetherWith fadeOut(tween(90)) },
                popTransitionSpec = { fadeIn(tween(220)) togetherWith (slideOutHorizontally(tween(260)) { it / 6 } + fadeOut(tween(200))) },
                entryProvider = provider,
            )
        }
        compose.waitForIdle()
        compose.runOnIdle { if (reveal == "back") stack.removeAt(stack.lastIndex) else { stack.removeAt(1); stack += listOf("records", "find") } }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertThat(stack).containsExactly("live", "records").inOrder()
        compose.onNodeWithText("records").assertExists()
    }
}
