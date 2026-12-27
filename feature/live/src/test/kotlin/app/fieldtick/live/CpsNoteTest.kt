package app.fieldtick.live

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.fieldtick.model.HeroValue
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w400dp-h800dp-xxhdpi")
class CpsNoteTest {
    @get:Rule val compose = createComposeRule()

    private val note = "Counts per second depend on the detector"

    @Test fun logic_showsOncePerSwitchToCps() {
        assertThat(cpsNoteAfter(HeroValue.DOSE_RATE, HeroValue.CPS, visible = false)).isTrue()
        assertThat(cpsNoteAfter(HeroValue.CPS, HeroValue.CPS, visible = false)).isFalse()
        assertThat(cpsNoteAfter(HeroValue.CPS, HeroValue.CPS, visible = true)).isTrue()
        assertThat(cpsNoteAfter(HeroValue.CPS, HeroValue.DOSE_RATE, visible = true)).isFalse()
        assertThat(cpsNoteAfter(HeroValue.DOSE_RATE, HeroValue.DOSE_RATE, visible = false)).isFalse()
    }

    @Test fun banner_notShownForDoseRate_shownOnSwitch_dismissedUntilNextSwitch() {
        var hero by mutableStateOf(HeroValue.DOSE_RATE)
        compose.setContent { MaterialTheme { CpsCompareBanner(hero) } }
        compose.onNodeWithText(note, substring = true).assertDoesNotExist()

        hero = HeroValue.CPS
        compose.waitForIdle()
        compose.onNodeWithText(note, substring = true).assertExists()

        compose.onNodeWithContentDescription("Dismiss").performClick()
        compose.onNodeWithText(note, substring = true).assertDoesNotExist()

        hero = HeroValue.DOSE_RATE
        compose.waitForIdle()
        hero = HeroValue.CPS
        compose.waitForIdle()
        compose.onNodeWithText(note, substring = true).assertExists()
    }

    @Test fun banner_notShownWhenAlreadyCpsAtLaunch() {
        compose.setContent { MaterialTheme { CpsCompareBanner(HeroValue.CPS) } }
        compose.onNodeWithText(note, substring = true).assertDoesNotExist()
    }
}
