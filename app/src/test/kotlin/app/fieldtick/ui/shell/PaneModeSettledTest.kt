package app.fieldtick.ui.shell

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Regression: rotating Settings › Alarms (a lazy list row with a Material Slider) between one and two panes crashed
 * with a NullPointerException in Compose's `LookaheadDelegate.getAlignmentLinesOwner`, because NavDisplay swapped scenes
 * through an AnimatedContent. The shell now drops the display for the one composition after the pane count changes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class PaneModeSettledTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun staysSettledWhilePaneCountIsUnchanged() {
        var twoPane by mutableStateOf(false)
        val seen = mutableListOf<Boolean>()
        rule.setContent { seen += rememberPaneModeSettled(twoPane) }
        rule.waitForIdle()
        assertThat(seen.distinct()).containsExactly(true)
    }

    @Test
    fun dropsOneCompositionWhenPaneCountChangesThenSettles() {
        var twoPane by mutableStateOf(false)
        val seen = mutableListOf<Boolean>()
        rule.setContent { seen += rememberPaneModeSettled(twoPane) }
        rule.waitForIdle()
        seen.clear()

        twoPane = true
        rule.waitForIdle()

        // The first composition for the new layout reports "not settled" (NavDisplay is left out), the next one settles.
        assertThat(seen.first()).isFalse()
        assertThat(seen.last()).isTrue()

        seen.clear()
        twoPane = false
        rule.waitForIdle()
        assertThat(seen.first()).isFalse()
        assertThat(seen.last()).isTrue()
    }
}
