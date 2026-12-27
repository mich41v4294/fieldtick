package app.fieldtick.sessions.ui

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import app.fieldtick.model.AlarmLevel
import app.fieldtick.sessions.fixtures.FakeData
import app.fieldtick.sessions.model.SessionDetailUiState
import app.fieldtick.sessions.model.TimelineEvent
import app.fieldtick.sessions.model.TimelineKind
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h900dp-xhdpi")
class TimelineAndProfileEmptyTest {
    @get:Rule val rule = createComposeRule()

    @Test fun deviceEventNamesAreLocalizedAndNeverShownRaw() {
        val events = listOf(
            TimelineEvent(1, 1_000, TimelineKind.DEVICE_EVENT, AlarmLevel.NONE, detail = "DOSE_RATE_ALARM1"),
            TimelineEvent(2, 2_000, TimelineKind.DEVICE_EVENT, AlarmLevel.NONE, detail = "SOME_FUTURE_EVENT_7"),
            TimelineEvent(3, 3_000, TimelineKind.ALARM, AlarmLevel.WARNING, detail = "DOSE_RATE_ALARM2"),
            TimelineEvent(4, 4_000, TimelineKind.OTHER, AlarmLevel.NONE, detail = null),
        )
        rule.setContent {
            ShotFrame { SessionDetailScreen(SessionDetailUiState(header = FakeData.jachymovHeader, chart = FakeData.chart, events = events), object : SessionDetailActions {}) }
        }
        rule.onNodeWithText("Timeline").performScrollTo()
        rule.onNodeWithText("Detector dose rate alarm, level 1").assertExists()
        rule.onNodeWithText("Detector dose rate alarm, level 2").assertExists()
        assertThat(rule.onAllNodesWithText("DOSE_RATE_ALARM1", substring = true, ignoreCase = true).fetchSemanticsNodes()).isEmpty()
        assertThat(rule.onAllNodesWithText("SOME_FUTURE", substring = true, ignoreCase = true).fetchSemanticsNodes()).isEmpty()
        assertThat(rule.onAllNodesWithText("Dose rate alarm1", substring = true, ignoreCase = true).fetchSemanticsNodes()).isEmpty()
    }

    @Test fun everyKnownDeviceEventNameHasALabel() {
        val names = listOf(
            "DOSE_RATE_ALARM1", "DOSE_RATE_ALARM2", "DOSE_RATE_OFFSCALE", "DOSE_ALARM1", "DOSE_ALARM2", "DOSE_OFFSCALE",
            "COUNT_RATE_ALARM1", "COUNT_RATE_ALARM2", "COUNT_RATE_OFFSCALE", "TEMPERATURE_TOO_LOW", "TEMPERATURE_TOO_HIGH",
            "BATTERY_EMPTY_ALARM", "LOW_BATTERY_SHUTDOWN", "POWER_ON", "POWER_OFF", "SETTINGS_CHANGED", "DOSE_RESET",
            "SPECTRUM_RESET", "CHARGE_START", "CHARGE_STOP", "USER_EVENT", "TEXT_MESSAGE", "MEMORY_SNAPSHOT",
        )
        names.forEach { assertThat(DeviceEventLabels.resFor(it)).isNotNull() }
        assertThat(DeviceEventLabels.resFor("nonsense")).isNull()
    }

    @Test fun missingAltitudeShowsAnEmptyStateNotZeros() {
        rule.setContent {
            ShotFrame { SessionDetailScreen(SessionDetailUiState(header = FakeData.jachymovHeader, chart = FakeData.chart, profile = null, hasTrack = true), object : SessionDetailActions {}) }
        }
        rule.onNodeWithText("Elevation not recorded").performScrollTo().assertExists()
        assertThat(rule.onAllNodesWithText("barometer", substring = true, ignoreCase = true).fetchSemanticsNodes().map { it }.size).isEqualTo(1) // only the hint line
    }
}
