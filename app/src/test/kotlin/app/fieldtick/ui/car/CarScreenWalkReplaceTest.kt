package app.fieldtick.ui.car

import android.app.Application
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.fieldtick.car.CarPhase
import app.fieldtick.car.CarStartBlock
import app.fieldtick.car.CarSurveyState
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.model.DisplayConfig
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Car mode while a walk recording runs: the start button says it will stop the walk, and asks before doing so. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CarScreenWalkReplaceTest {
    @get:Rule val rule = createComposeRule()

    private var starts = 0
    private var confirms = 0

    private fun show(ui: CarScreenUi) = rule.setContent {
        FieldTickTheme(display = DisplayConfig(), darkTheme = true) {
            CarScreen(ui, CarScreenActions(onStart = { starts++ }, onConfirmReplace = { confirms++ }))
        }
    }

    private fun walk(locked: Boolean, confirm: Boolean = false) = CarScreenUi(
        state = CarSurveyState(phase = CarPhase.IDLE, startBlock = CarStartBlock.WALK_RECORDING_RUNNING, locked = locked),
        confirmReplace = confirm,
    )

    @Test fun walkRunningOffersStopWalkAndStartDrive() {
        show(walk(locked = false))
        rule.onNodeWithText("A walk recording is running.").assertExists()
        rule.onNodeWithTag(CarTags.START).assertIsEnabled()
        rule.onNodeWithText("Stop walk and start drive").assertExists()
        rule.onNodeWithTag(CarTags.START).performClick()
        assertThat(starts).isEqualTo(1)
    }

    @Test fun theConfirmationDialogReplacesTheWalk() {
        show(walk(locked = false, confirm = true))
        rule.onNodeWithText("Replace the running recording?").assertExists()
        rule.onNodeWithText("Stop walk, start drive").performClick()
        assertThat(confirms).isEqualTo(1)
    }

    @Test fun whileTheCarMovesTheStartStaysDisabledWithItsPlainLabel() {
        show(walk(locked = true))
        rule.onNodeWithTag(CarTags.START).assertIsNotEnabled()
        rule.onNodeWithText("Start drive").assertExists()
    }
}
