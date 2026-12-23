package app.fieldtick.sessions.ui

import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.fieldtick.sessions.fixtures.FakeData
import app.fieldtick.sessions.model.SessionsUiState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h900dp-xhdpi")
class SessionsScreenShotTest {
    @get:Rule val rule = createComposeRule()
    private val actions = object : SessionsActions {}

    @Test fun list_light() = rule.snap("sessions_list_light", curated = true) {
        SessionsScreen(SessionsUiState(items = FakeData.sessions), actions)
    }

    @Test fun list_dark() = rule.snap("sessions_list_dark", curated = true, dark = true) {
        SessionsScreen(SessionsUiState(items = FakeData.sessions), actions)
    }

    @Config(qualifiers = "cs-rCZ-w360dp-h800dp-xhdpi")
    @Test fun list_cs_360() = rule.snap("sessions_list_cs_360") {
        SessionsScreen(SessionsUiState(items = FakeData.sessions, query = "", ), actions)
    }

    @Test fun list_empty() = rule.snap("sessions_empty") {
        SessionsScreen(SessionsUiState(items = emptyList()), actions)
    }

    @Test fun list_no_match() = rule.snap("sessions_no_match") {
        SessionsScreen(SessionsUiState(items = FakeData.sessions, query = "Krušné"), actions)
    }

    @Test fun list_search_folded() = rule.snap("sessions_search_jachymov") {
        SessionsScreen(SessionsUiState(items = FakeData.sessions, query = "jachymov"), actions)
    }

    @Test fun list_large_font() = rule.snap("sessions_list_font150", fontScale = 1.5f) {
        SessionsScreen(SessionsUiState(items = FakeData.sessions), actions)
    }
}
