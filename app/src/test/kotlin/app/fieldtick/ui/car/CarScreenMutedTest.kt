package app.fieldtick.ui.car

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import app.fieldtick.car.CarPhase
import app.fieldtick.car.CarSurveyState
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DisplayConfig
import com.github.takahirom.roborazzi.captureRoboImage
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The car screen while the app-wide mute is on: a persistent warning with a one-tap Unmute, the alarm banner stays. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "cs-rCZ-w360dp-h760dp-xxhdpi")
class CarScreenMutedTest {
    @get:Rule val rule = createComposeRule()

    private fun ui(muted: Boolean, alarm: Boolean) = CarScreenUi(
        state = CarSurveyState(phase = CarPhase.DRIVING, startBlock = null, doseRateMicroSvH = 12.3, speedKmh = 48, locked = true, level = AlarmLevel.WARNING, muted = muted),
        alarm = if (alarm) CarAlarmUi(AlarmLevel.WARNING, "Dávkový příkon 12,3\u00A0\u03BCSv/h (limit\u00A010)", needsAcknowledge = true) else null,
    )

    @Test fun mutedShowsWarningThatUnmutesInOneTap() {
        var toggles = 0
        rule.setContent { FieldTickTheme(display = DisplayConfig(), darkTheme = true) { CarScreen(ui(muted = true, alarm = true), CarScreenActions(onToggleMute = { toggles++ })) } }
        rule.waitForIdle()
        rule.onNodeWithTag(CarTags.MUTED_BANNER).assertIsDisplayed()
        rule.onRoot().captureRoboImage("/private/tmp/claude-501/-Users-michal-Documents-repos-radiacode-app/bb40f54d-ecfd-441e-9546-ae26315d2b30/scratchpad/car-mute/car_muted_cs_360dp.png")
        rule.onNodeWithText("Zrušit ztlumení").performClick()
        assertThat(toggles).isEqualTo(1)
    }

    @Test fun notMutedShowsNoWarning() {
        rule.setContent { FieldTickTheme(display = DisplayConfig(), darkTheme = true) { CarScreen(ui(muted = false, alarm = false), CarScreenActions()) } }
        rule.waitForIdle()
        rule.onNodeWithTag(CarTags.MUTED_BANNER).assertDoesNotExist()
    }
}
