package app.fieldtick.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.SemanticsNodeInteraction
import app.fieldtick.model.AppSettings
import app.fieldtick.settings.components.SettingsPreviewTheme
import app.fieldtick.settings.screenshots.Samples
import app.fieldtick.settings.ui.AlarmsSettingsScreen
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Coupled alarm sliders: while one is dragged, the neighbours it pushes must move with it (before the finger
 * lifts), and nothing is persisted until release.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h3000dp-xhdpi")
class LinkedSlidersLiveTest {
    @get:Rule val rule = createComposeRule()

    private val changes = mutableListOf<AppSettings>()
    private var ui by mutableStateOf(Samples.settings)

    private fun show() {
        rule.setContent {
            SettingsPreviewTheme {
                AlarmsSettingsScreen(ui, object : SettingsActions {
                    override fun onSettingsChange(settings: AppSettings) { changes += settings; ui = ui.copy(settings = settings) }
                })
            }
        }
    }

    private fun slider(desc: String): SemanticsNodeInteraction {
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription(desc))
        return rule.onNodeWithContentDescription(desc)
    }

    private fun SemanticsNodeInteraction.value(): Float =
        fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current

    private fun dragThenCheck(drive: String, follower: String, towardsEnd: Boolean, expectUp: Boolean) {
        show()
        val before = slider(follower).value()
        slider(drive).performTouchInput {
            down(Offset(width * (if (towardsEnd) 0.3f else 0.7f), centerY))
            moveTo(Offset(width * (if (towardsEnd) 1f else 0f), centerY))
        }
        rule.waitForIdle()
        val during = slider(follower).value()
        if (expectUp) assertThat(during).isGreaterThan(before) else assertThat(during).isLessThan(before)
        assertThat(changes).isEmpty()
        slider(drive).performTouchInput { up() }
        rule.waitForIdle()
        assertThat(changes).isNotEmpty()
        assertThat(slider(follower).value()).isEqualTo(during)
    }

    @Test fun watchdogWarnPushesAlarmWhileDragging() = dragThenCheck("Warn after", "Alarm after", towardsEnd = true, expectUp = true)

    @Test fun watchdogAlarmPullsWarnWhileDragging() = dragThenCheck("Alarm after", "Warn after", towardsEnd = false, expectUp = false)

    @Test fun relativeInterestingPushesHotWhileDragging() = dragThenCheck("Interesting", "Hot", towardsEnd = true, expectUp = true)

    @Test fun relativeHotPullsInterestingWhileDragging() = dragThenCheck("Hot", "Interesting", towardsEnd = false, expectUp = false)

    @Test fun doseNoticePushesWarningWhileDragging() = dragThenCheck("Notice", "Warning", towardsEnd = true, expectUp = true)
}
