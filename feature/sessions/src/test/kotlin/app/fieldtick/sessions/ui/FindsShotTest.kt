package app.fieldtick.sessions.ui

import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.fieldtick.sessions.fixtures.FakeData
import app.fieldtick.sessions.model.FindComparator
import app.fieldtick.sessions.model.FindOrder
import app.fieldtick.sessions.model.FindsUiState
import app.fieldtick.sessions.model.SessionsDisplay
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h1000dp-xhdpi")
class FindsShotTest {
    @get:Rule val rule = createComposeRule()
    private val actions = object : FindsActions {}

    @Test fun leaderboard_score() = rule.snap("finds_leaderboard_score", curated = true) {
        FindsScreen(FindsUiState(FakeData.finds, FindOrder.SCORE), actions)
    }

    @Test fun leaderboard_newest_dark() = rule.snap("finds_leaderboard_dark", dark = true) {
        FindsScreen(FindsUiState(FakeData.finds, FindOrder.NEWEST), actions)
    }

    @Config(qualifiers = "cs-rCZ-w360dp-h800dp-xhdpi")
    @Test fun leaderboard_cs_360() = rule.snap("finds_leaderboard_cs_360", curated = true) {
        FindsScreen(FindsUiState(FakeData.finds, FindOrder.PEAK_DOSE), actions)
    }

    /** Slovak "Vrchol µSv/h" sort chip on a narrow phone. */
    @Config(qualifiers = "sk-rSK-w360dp-h800dp-xhdpi")
    @Test fun leaderboard_sk_360() = rule.snap("finds_leaderboard_sk_360") {
        FindsScreen(FindsUiState(FakeData.finds, FindOrder.PEAK_DOSE), actions)
    }

    @Test fun empty() = rule.snap("finds_empty") { FindsScreen(FindsUiState(emptyList()), actions) }

    @Config(qualifiers = "w412dp-h1200dp-xhdpi")
    @Test fun compare_friends_indistinguishable() = rule.snap("compare_rc110_vs_rc103", curated = true) {
        ComparisonContent(FindComparator.compare(FakeData.findJachymov, FakeData.findPetr), SessionsDisplay())
    }

    @Config(qualifiers = "w412dp-h1200dp-xhdpi")
    @Test fun compare_decisive() = rule.snap("compare_decisive") {
        ComparisonContent(FindComparator.compare(FakeData.findVojna, FakeData.findJachymov), SessionsDisplay())
    }

    @Config(qualifiers = "w412dp-h1100dp-xhdpi")
    @Test fun compare_peak_only() = rule.snap("compare_peak_only") {
        ComparisonContent(FindComparator.compare(FakeData.findQuarry, FakeData.findSmolnik), SessionsDisplay())
    }

    @Config(qualifiers = "w800dp-h400dp-land-xhdpi")
    @Test fun leaderboard_landscape() = rule.snap("finds_leaderboard_landscape") {
        FindsScreen(FindsUiState(FakeData.finds, FindOrder.RATIO), actions)
    }
}
