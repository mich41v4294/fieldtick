package app.fieldtick.sessions.ui

import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.fieldtick.sessions.fixtures.FakeData
import app.fieldtick.sessions.fixtures.FakeMap
import app.fieldtick.sessions.model.FindDetailUiState
import app.fieldtick.sessions.model.RockOrder
import app.fieldtick.sessions.model.RockRankingUiState
import app.fieldtick.sessions.model.SessionsDisplay
import app.fieldtick.sessions.model.SpectrumHint
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h2400dp-xhdpi")
class FindDetailShotTest {
    @get:Rule val rule = createComposeRule()
    private val actions = object : FindDetailActions {}

    private val state = FindDetailUiState(
        find = FakeData.findJachymov,
        otherRocks = listOf(FakeData.rockShort),
        spectrum = SpectrumHint(7, "Uranium series likely (Bi-214 609 keV, Pb-214 352 keV)", 300.0),
        blurMeters = 500,
        placeName = "Jáchymov",
    )

    @Test fun detail_full() = rule.snap("find_detail_full", curated = true) {
        FindDetailScreen(state, actions, mapSlot = { FakeMap(it) })
    }

    @Test fun detail_dark() = rule.snap("find_detail_dark", dark = true) {
        FindDetailScreen(state, actions, mapSlot = { FakeMap(it) })
    }

    @Config(qualifiers = "cs-rCZ-w360dp-h1900dp-xhdpi")
    @Test fun detail_no_photo_no_gps_cs() = rule.snap("find_detail_cs_minimal") {
        FindDetailScreen(FindDetailUiState(find = FakeData.findSmolnik, blurMeters = 0), actions, mapSlot = { FakeMap(it) })
    }

    @Config(qualifiers = "sk-rSK-w360dp-h1900dp-xhdpi")
    @Test fun detail_sk() = rule.snap("find_detail_sk") {
        // Production text comes from rec_hint_* resources (app module); the fixture mimics the Slovak result.
        FindDetailScreen(state.copy(spectrum = SpectrumHint(7, "Uránový rad · stredná istota", 300.0)), actions, mapSlot = { FakeMap(it) })
    }

    /** Wide enough to show the add-photo tile next to one photo: labels must not be cut ("Take…"). */
    @Config(qualifiers = "w520dp-h1200dp-xhdpi")
    @Test fun detail_one_photo_add_tile() = rule.snap("find_detail_one_photo_add_tile") {
        FindDetailScreen(state.copy(find = FakeData.findJachymov.copy(photos = listOf(FakeData.photoJachymov))), actions, mapSlot = { FakeMap(it) })
    }

    @Config(qualifiers = "cs-rCZ-w360dp-h1900dp-xhdpi")
    @Test fun detail_one_photo_cs_360() = rule.snap("find_detail_one_photo_cs_360") {
        FindDetailScreen(state.copy(find = FakeData.findJachymov.copy(photos = listOf(FakeData.photoJachymov))), actions, mapSlot = { FakeMap(it) })
    }

    @Config(qualifiers = "w800dp-h400dp-land-xhdpi")
    @Test fun detail_landscape() = rule.snap("find_detail_landscape") {
        FindDetailScreen(state, actions, mapSlot = { FakeMap(it) })
    }

    @Config(qualifiers = "w412dp-h1300dp-xhdpi")
    @Test fun share_card_sheet() = rule.snap("share_card_sheet", curated = true) {
        ShareCardContent(FakeData.findJachymov.copy(isPrivate = false), SessionsDisplay(observerName = "Alex"), 500, "Jáchymov", onShare = {})
    }

    @Config(qualifiers = "cs-rCZ-w412dp-h1300dp-xhdpi")
    @Test fun share_card_sheet_cs_nophoto() = rule.snap("share_card_sheet_cs_nophoto") {
        ShareCardContent(FakeData.findQuarry, SessionsDisplay(), 100, null, onShare = {})
    }

    @Config(qualifiers = "w412dp-h1000dp-xhdpi")
    @Test fun rock_ranking() = rule.snap("rock_ranking", curated = true) {
        RockRankingScreen(RockRankingUiState(FakeData.rocks, RockOrder.SCORE), object : RockRankingActions {})
    }

    @Config(qualifiers = "w412dp-h1000dp-xhdpi")
    @Test fun rock_ranking_dark_settled() = rule.snap("rock_ranking_dark_settled", dark = true) {
        RockRankingScreen(RockRankingUiState(FakeData.rocks, RockOrder.RATIO, onlySettled = true, onlyStandard = false), object : RockRankingActions {})
    }

    @Config(qualifiers = "w412dp-h900dp-xhdpi")
    @Test fun rock_ranking_all_measurements() = rule.snap("rock_ranking_all", dark = true) {
        RockRankingScreen(RockRankingUiState(FakeData.rocks, RockOrder.SCORE, onlyStandard = false), object : RockRankingActions {})
    }

    @Config(qualifiers = "w412dp-h900dp-xhdpi")
    @Test fun rock_ranking_only_non_standard_hidden() = rule.snap("rock_ranking_hidden") {
        RockRankingScreen(RockRankingUiState(FakeData.rocks.filter { !it.compliant }, RockOrder.SCORE), object : RockRankingActions {})
    }

    @Config(qualifiers = "w412dp-h900dp-xhdpi")
    @Test fun rock_ranking_empty() = rule.snap("rock_ranking_empty") {
        RockRankingScreen(RockRankingUiState(emptyList()), object : RockRankingActions {})
    }
}
