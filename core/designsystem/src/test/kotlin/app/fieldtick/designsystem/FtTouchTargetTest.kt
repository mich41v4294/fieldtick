package app.fieldtick.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FtTouchTargetTest {
    @get:Rule val rule = createComposeRule()


    private fun unconstrained(glove: Boolean, width: Boolean) = rule.setContent {
        CompositionLocalProvider(LocalGloveMode provides glove) {
            Box(Modifier.testTag("t").ftTouchTarget(width = width))
        }
    }

    @Test fun normal_is_48() {
        unconstrained(glove = false, width = true)
        rule.onNodeWithTag("t").assertHeightIsEqualTo(48.dp).assertWidthIsEqualTo(48.dp)
    }

    @Test fun glove_is_56() {
        unconstrained(glove = true, width = true)
        rule.onNodeWithTag("t").assertHeightIsEqualTo(56.dp).assertWidthIsEqualTo(56.dp)
    }

    @Test fun height_only_leaves_width_free() {
        unconstrained(glove = false, width = false)
        rule.onNodeWithTag("t").assertHeightIsEqualTo(48.dp).assertWidthIsEqualTo(0.dp)
    }

    @Test fun min_touch_target_constants() {
        assertThat(FtSize.touch).isEqualTo(48.dp)
        assertThat(FtSize.touchGlove).isEqualTo(56.dp)
    }
}
