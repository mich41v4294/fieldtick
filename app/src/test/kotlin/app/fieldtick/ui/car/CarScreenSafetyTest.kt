package app.fieldtick.ui.car

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.down
import androidx.compose.ui.test.up
import app.fieldtick.car.CarPhase
import app.fieldtick.car.CarSurveyState
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.model.DisplayConfig
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Driver-safety guarantees of the car screen: Mark spot is one touch, Stop drive needs a hold, and nothing moves when
 * the motion lock changes (the bug where the "passenger" row appeared under Stop while the car slowed, so that a tap on
 * Mark spot landed on Stop and ended the drive).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CarScreenSafetyTest {
    @get:Rule val rule = createComposeRule()

    private var marks = 0
    private var stops = 0
    private var ui by mutableStateOf(driving(locked = true))

    private fun driving(locked: Boolean, speed: Int? = 60) = CarScreenUi(
        state = CarSurveyState(phase = CarPhase.DRIVING, startBlock = null, doseRateMicroSvH = 0.3, speedKmh = speed, locked = locked),
    )

    private fun show() = rule.setContent {
        FieldTickTheme(display = DisplayConfig(), darkTheme = true) {
            CarScreen(ui, CarScreenActions(onMarkSpot = { marks++ }, onStop = { stops++ }))
        }
    }

    @Test fun markSpotIsOneTouch() {
        show()
        rule.onNodeWithTag(CarTags.MARK_SPOT).performClick()
        assertThat(marks).isEqualTo(1)
        assertThat(stops).isEqualTo(0)
    }

    @Test fun aTapOnStopDoesNotEndTheDrive() {
        show()
        rule.onNodeWithTag(CarTags.STOP).performClick()
        rule.mainClock.advanceTimeBy(2_000)
        assertThat(stops).isEqualTo(0)
    }

    @Test fun releasingBeforeTheHoldTimeDoesNotStop() {
        show()
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag(CarTags.STOP).performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(STOP_HOLD_MS - 300L)
        rule.onNodeWithTag(CarTags.STOP).performTouchInput { up() }
        rule.mainClock.advanceTimeBy(2_000)
        assertThat(stops).isEqualTo(0)
    }

    @Test fun holdingStopEndsTheDriveOnce() {
        show()
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag(CarTags.STOP).performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(STOP_HOLD_MS + 300L)
        rule.onNodeWithTag(CarTags.STOP).performTouchInput { up() }
        rule.mainClock.advanceTimeBy(500)
        assertThat(stops).isEqualTo(1)
    }

    @Test fun buttonsDoNotMoveWhenTheMotionLockChanges() {
        show()
        val markLocked = rule.onNodeWithTag(CarTags.MARK_SPOT).getUnclippedBoundsInRoot()
        val stopLocked = rule.onNodeWithTag(CarTags.STOP).getUnclippedBoundsInRoot()
        ui = driving(locked = false, speed = 0)
        rule.waitForIdle()
        assertThat(rule.onNodeWithTag(CarTags.MARK_SPOT).getUnclippedBoundsInRoot()).isEqualTo(markLocked)
        assertThat(rule.onNodeWithTag(CarTags.STOP).getUnclippedBoundsInRoot()).isEqualTo(stopLocked)
        // The passenger switch is available while standing, in the fixed top bar.
        rule.onNodeWithText("Passenger").assertIsDisplayed()
    }

    @Test fun buttonsDoNotMoveWhenSpeedAndChipsAppear() {
        show()
        val mark = rule.onNodeWithTag(CarTags.MARK_SPOT).getUnclippedBoundsInRoot()
        ui = driving(locked = true, speed = null)
        rule.waitForIdle()
        assertThat(rule.onNodeWithTag(CarTags.MARK_SPOT).getUnclippedBoundsInRoot()).isEqualTo(mark)
        ui = ui.copy(state = ui.state.copy(hotspotActive = true, tooFast = true, gpsLost = true))
        rule.waitForIdle()
        assertThat(rule.onNodeWithTag(CarTags.MARK_SPOT).getUnclippedBoundsInRoot()).isEqualTo(mark)
    }
}
