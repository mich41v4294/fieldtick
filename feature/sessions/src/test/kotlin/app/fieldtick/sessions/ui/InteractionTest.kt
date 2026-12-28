package app.fieldtick.sessions.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.sessions.fixtures.FakeData
import app.fieldtick.sessions.model.ExportTarget
import app.fieldtick.sessions.model.FindDetailUiState
import app.fieldtick.sessions.model.FindOrder
import app.fieldtick.sessions.model.FindsUiState
import app.fieldtick.sessions.model.SessionDetailUiState
import app.fieldtick.sessions.model.SessionExportFormat
import app.fieldtick.sessions.model.RockOrder
import app.fieldtick.sessions.model.RockRankingUiState
import app.fieldtick.sessions.model.SessionsDisplay
import app.fieldtick.sessions.model.SessionsUiState
import app.fieldtick.sessions.model.TripShareOptions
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
class InteractionTest {
    @get:Rule val rule = createComposeRule()

    private class RecordingSessions : SessionsActions {
        val deleted = mutableListOf<Pair<Long, Boolean>>()
        val queries = mutableListOf<String>()
        override fun onDelete(id: Long, deleteFinds: Boolean) { deleted += id to deleteFinds }
        override fun onQueryChange(query: String) { queries += query }
    }

    /** Triggers the row's "Delete" custom accessibility action (same path TalkBack users take). */
    private fun deleteViaAccessibility(title: String) {
        val row = rule.onAllNodesWithText(title, substring = true).onFirst()
        val actions = row.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        rule.runOnUiThread { actions.first { it.label == "Delete" }.action() }
        rule.waitForIdle()
    }

    @Test fun deleteWithUndoNeverCallsDelete() {
        val a = RecordingSessions()
        rule.setContent { ShotFrame { SessionsScreen(SessionsUiState(FakeData.sessions), a) } }
        deleteViaAccessibility("Příbram")
        rule.onNodeWithText("Delete this session?").assertExists()
        rule.onNodeWithText("Delete").performClick()
        rule.onNodeWithText("Session deleted").assertExists()
        rule.onAllNodesWithText("Příbram", substring = true).fetchSemanticsNodes().let { assertThat(it).isEmpty() }
        rule.onNodeWithText("Undo").performClick()
        rule.waitForIdle()
        rule.onAllNodesWithText("Příbram", substring = true).onFirst().assertExists()
        rule.mainClock.advanceTimeBy(15_000)
        assertThat(a.deleted).isEmpty()
    }

    @Test fun deleteCommitsAfterSnackbarTimeoutWithFindsChoice() {
        val a = RecordingSessions()
        rule.setContent { ShotFrame { SessionsScreen(SessionsUiState(FakeData.sessions), a) } }
        deleteViaAccessibility("Halda Jáchymov")
        rule.onNodeWithText("Also delete its finds and photos").performClick()
        rule.onNodeWithText("Delete").performClick()
        rule.mainClock.advanceTimeBy(12_000)
        rule.waitForIdle()
        assertThat(a.deleted).containsExactly(1L to true)
    }

    @Test fun pendingDeleteIsCommittedWhenScreenLeaves() {
        val a = RecordingSessions()
        var show by mutableStateOf(true)
        rule.setContent {
            ShotFrame {
                if (show) SessionsScreen(SessionsUiState(FakeData.sessions), a) else Text("gone")
            }
        }
        deleteViaAccessibility("Příbram")
        rule.onNodeWithText("Delete").performClick()
        rule.waitForIdle()
        show = false
        rule.waitForIdle()
        assertThat(a.deleted).containsExactly(2L to false)
    }

    @Test fun activeSessionCannotBeDeleted() {
        val a = RecordingSessions()
        rule.setContent { ShotFrame { SessionsScreen(SessionsUiState(FakeData.sessions), a) } }
        deleteViaAccessibility("Walk")
        rule.onNodeWithText("Stop the recording before deleting it").assertExists()
        rule.mainClock.advanceTimeBy(12_000)
        assertThat(a.deleted).isEmpty()
    }

    @Test fun searchForwardsQuery() {
        val a = RecordingSessions()
        rule.setContent { ShotFrame { SessionsScreen(SessionsUiState(FakeData.sessions), a) } }
        rule.onNodeWithText("Search sessions").performTextInput("vojna")
        assertThat(a.queries).contains("vojna")
    }

    @Test fun recordsTabRowSelectsPeerTabsAndHasNoBackArrow() {
        val selected = mutableListOf<RecordsTab>()
        val actions = object : FindsActions {
            override fun onTabSelected(tab: RecordsTab) { selected += tab }
        }
        rule.setContent { ShotFrame { FindsScreen(FindsUiState(FakeData.finds, FindOrder.SCORE), actions) } }
        // Peer tab roots have no back arrow (the Records destination is a bottom-bar tab).
        rule.onNodeWithContentDescription("Back").assertDoesNotExist()
        rule.onNodeWithText("Sessions").assertExists().performClick()
        rule.onNodeWithText("Rocks").assertExists().performClick()
        assertThat(selected).containsExactly(RecordsTab.SESSIONS, RecordsTab.ROCKS).inOrder()
    }

    @Test fun contactRankingShowsContactMetricInSelectedUnit() {
        val rock = FakeData.rockJachymov.copy(netMicroSvH = 1.84, netMicroSvHSigma = 0.06, contactMicroSvH = 2.0)
        rule.setContent {
            ShotFrame {
                RockRankingScreen(
                    RockRankingUiState(
                        rocks = listOf(rock), order = RockOrder.CONTACT_DOSE, onlyStandard = false,
                        display = SessionsDisplay(doseUnit = DoseRateUnit.NANO_SV_H),
                    ),
                    object : RockRankingActions {},
                )
            }
        }
        rule.onNodeWithText("Contact dose").assertExists()
        rule.onNodeWithText("2000", substring = true).assertExists()
        rule.onAllNodesWithText("nSv/h", substring = true).onFirst().assertExists()
        rule.onNodeWithText("1.84", substring = true).assertDoesNotExist()
    }

    @Test fun findWithoutRockOffersMeasurement() {
        var started = 0
        val actions = object : FindDetailActions {
            override fun onStartRockMeasurement() { started++ }
        }
        rule.setContent { ShotFrame { FindDetailScreen(FindDetailUiState(find = FakeData.findQuarry), actions) } }
        rule.onNodeWithText("Measure rock").performScrollTo().performClick()
        assertThat(started).isEqualTo(1)
    }

    @Test fun sessionLinkKeepsStableIdWhenSessionNameIsBlank() {
        var opened: Long? = null
        val actions = object : FindDetailActions {
            override fun onOpenSession(sessionId: Long) { opened = sessionId }
        }
        val find = FakeData.findQuarry.copy(sessionId = 42, sessionName = "")
        rule.setContent { ShotFrame { FindDetailScreen(FindDetailUiState(find = find), actions) } }
        rule.onNodeWithText("From session #42").performScrollTo().performClick()
        assertThat(opened).isEqualTo(42L)
    }

    @Test fun quickRockRemainsValidAndOffersGuidedMeasurement() {
        rule.setContent { ShotFrame { FindDetailScreen(FindDetailUiState(find = FakeData.findVojna), object : FindDetailActions {}) } }
        rule.onNodeWithText("Measure rock").performScrollTo().assertExists()
        rule.onNodeWithText("Settled").assertExists()
    }

    @Test fun compareTwoFindsShowsVerdict() {
        rule.setContent { ShotFrame { FindsScreen(FindsUiState(FakeData.finds, FindOrder.SCORE), object : FindsActions {}) } }
        rule.onNodeWithContentDescription("Compare").performClick()
        rule.onNodeWithText("Compare these").assertIsNotEnabled()
        rule.onAllNodesWithText("Smolinec s autunitem").onFirst().performClick()
        rule.onAllNodesWithText("Petrův vzorek – Krásno").onFirst().performClick()
        rule.onNodeWithText("Compare these").assertIsEnabled().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Too close to call").assertExists()
        rule.onNodeWithText("Different detectors: RC-110 vs RC-103").assertExists()
    }

    @Test fun zhavaMistaNeedsAcknowledgementAndOpensBlurredMap() {
        val urls = mutableListOf<String>()
        val privacy = mutableListOf<Boolean>()
        val actions = object : FindDetailActions {
            override fun onOpenUrl(url: String) { urls += url }
            override fun onSetPrivate(isPrivate: Boolean) { privacy += isPrivate }
        }
        rule.setContent { ShotFrame { FindDetailScreen(FindDetailUiState(find = FakeData.findJachymov, blurMeters = 1000), actions) } }
        rule.onNodeWithText("Open in Žhavá místa").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Copy summary & open map").assertIsNotEnabled()
        rule.onNodeWithText("I have checked that this place may be published").performClick()
        rule.onNodeWithText("Copy summary & open map").assertIsEnabled().performClick()
        rule.waitForIdle()
        assertThat(urls).hasSize(1)
        assertThat(urls.single()).startsWith("https://mapa.zhavamista.cz/?lat=")
        assertThat(urls.single()).doesNotContain("50.372912")
        assertThat(urls.single()).endsWith("zoom=14")
        // Opening the map never flips privacy by itself; the user is asked afterwards.
        assertThat(privacy).isEmpty()
        rule.onNodeWithText("Did you publish it?").assertExists()
        rule.onNodeWithText("Not yet").performClick()
        rule.waitForIdle()
        assertThat(privacy).isEmpty()
    }

    @Test fun zhavaMistaMarkPublishedOnlyWhenTheUserSaysSo() {
        val privacy = mutableListOf<Boolean>()
        val actions = object : FindDetailActions {
            override fun onSetPrivate(isPrivate: Boolean) { privacy += isPrivate }
        }
        rule.setContent { ShotFrame { FindDetailScreen(FindDetailUiState(find = FakeData.findJachymov, blurMeters = 1000), actions) } }
        rule.onNodeWithText("Open in Žhavá místa").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("I have checked that this place may be published").performClick()
        rule.onNodeWithText("Copy summary & open map").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Mark as shareable").performClick()
        rule.waitForIdle()
        assertThat(privacy).containsExactly(false)
    }

    @Test fun exactBlurAsksOnEveryShareAndRoundsWhenDeclined() {
        val urls = mutableListOf<String>()
        val actions = object : FindDetailActions {
            override fun onOpenUrl(url: String) { urls += url }
        }
        rule.setContent { ShotFrame { FindDetailScreen(FindDetailUiState(find = FakeData.findJachymov, blurMeters = 0), actions) } }
        rule.onNodeWithText("Open in Žhavá místa").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("I have checked that this place may be published").performClick()
        // Declined → rounded to 100 m.
        rule.onNodeWithText("Copy summary & open map").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Share the exact location?").assertExists()
        rule.onNodeWithText("Round to 100\u00A0m").performClick()
        rule.waitForIdle()
        assertThat(urls).hasSize(1)
        assertThat(urls.single()).doesNotContain("50.372912")
        assertThat(urls.single()).endsWith("zoom=16")
        // Asked again on the next share; confirmed → exact, for this share only.
        rule.onNodeWithText("Open in Žhavá místa").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("I have checked that this place may be published").performClick()
        rule.onNodeWithText("Copy summary & open map").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Share the exact location?").assertExists()
        rule.onNodeWithText("Share exact location").performClick()
        rule.waitForIdle()
        assertThat(urls).hasSize(2)
        assertThat(urls[1]).contains("50.37")
        assertThat(urls[1]).endsWith("zoom=17")
    }

    @Test fun exportSheetSharesChosenFormat() {
        val got = mutableListOf<Pair<SessionExportFormat, ExportTarget>>()
        rule.setContent { ShotFrame { ExportSheetContent(hasTrack = false, exporting = null, onExport = { f, t, _ -> got += f to t }) } }
        rule.onNodeWithContentDescription("Share CSV spreadsheet").performClick()
        rule.onNodeWithContentDescription("Share GPX").assertIsNotEnabled()
        assertThat(got).containsExactly(SessionExportFormat.CSV to ExportTarget.SHARE)
    }

    @Test fun bulkShareDialogNamesTheOlderFindsAndAnswersWithPills() {
        val got = mutableListOf<app.fieldtick.sessions.model.BulkShareChoice>()
        rule.setContent { ShotFrame { BulkShareDialog(app.fieldtick.sessions.model.BulkSharePrompt(olderCount = 3, total = 5)) { got += it } } }
        rule.onNodeWithText("3 finds from before this outing will be shared with the group, with exact positions.").assertExists()
        rule.onNodeWithText("Only new").performClick()
        rule.onNodeWithText("Share").performClick()
        rule.onNodeWithText("Cancel").performClick()
        assertThat(got).containsExactly(
            app.fieldtick.sessions.model.BulkShareChoice.ONLY_NEW, app.fieldtick.sessions.model.BulkShareChoice.SHARE_ALL, app.fieldtick.sessions.model.BulkShareChoice.CANCEL,
        ).inOrder()
    }

    @Test fun shareLinesNameLeftOutFriendFinds() {
        rule.setContent { ShotFrame { GroupShareLinesText(app.fieldtick.sessions.model.GroupShareLines(listOf("Jana"), listOf("Petr"), leftOutFinds = 2)) } }
        rule.onNodeWithText("2 friend finds left out (not marked as shareable)", substring = true).assertExists()
        rule.onNodeWithText("Left out: Petr", substring = true).assertExists()
    }

    @Test fun tripSheetDefaultsAreExactNoPhotosWithSpectra() {
        val got = mutableListOf<TripShareOptions>()
        rule.setContent { ShotFrame { TripShareContent(sessionCount = 1, defaultTitle = "Jáchymov", initialAuthor = "", onConfirm = { got += it }) } }
        rule.onNodeWithText("Share", useUnmergedTree = true).performClick()
        assertThat(got).containsExactly(TripShareOptions(title = "Jáchymov", author = "", includePhotos = false, includeSpectra = true, roundMeters = 0, target = ExportTarget.SHARE))
    }

    @Test fun tripSheetPassesAuthorRoundingPhotosAndSaveTarget() {
        val got = mutableListOf<TripShareOptions>()
        rule.setContent { ShotFrame { TripShareContent(sessionCount = 3, defaultTitle = "Trip 19 Dec", initialAuthor = "Petr", onConfirm = { got += it }) } }
        rule.onNodeWithText("Include photos").performScrollTo().performClick()
        rule.onNodeWithText("Include spectra").performScrollTo().performClick()
        rule.onNodeWithText("100\u00A0m").performScrollTo().performClick()
        rule.onNodeWithText("Save to…").performClick()
        assertThat(got).containsExactly(
            TripShareOptions(title = "Trip 19 Dec", author = "Petr", includePhotos = true, includeSpectra = false, roundMeters = 100, includeAreas = false, target = ExportTarget.SAVE),
        )
    }

    @Test fun tripSheetSavedAreasFollowThePositionsUntilTheUserDecides() {
        val got = mutableListOf<TripShareOptions>()
        rule.setContent { ShotFrame { TripShareContent(sessionCount = 1, defaultTitle = "T", initialAuthor = "", onConfirm = { got += it }) } }
        // For friends (exact positions) the areas are included; rounding for wider sharing drops them ...
        rule.onNodeWithText("100\u00A0m").performScrollTo().performClick()
        rule.onNodeWithText("Share", useUnmergedTree = true).performClick()
        // ... and an explicit choice sticks when the positions change again.
        rule.onNodeWithText("Include saved areas").performScrollTo().performClick()
        rule.onNodeWithText("Exact").performScrollTo().performClick()
        rule.onNodeWithText("Share", useUnmergedTree = true).performClick()
        assertThat(got.map { it.includeAreas }).containsExactly(false, true).inOrder()
        assertThat(got.map { it.roundMeters }).containsExactly(100, 0).inOrder()
    }

    @Test fun tripSheetStartsOnTheSettingsBlurAndOffersEveryLevel() {
        val got = mutableListOf<TripShareOptions>()
        rule.setContent { ShotFrame { TripShareContent(sessionCount = 1, defaultTitle = "T", initialAuthor = "", onConfirm = { got += it }, defaultBlurMeters = 500) } }
        // The Settings level is preselected; spectra and saved areas follow the rounded positions (off) until the user decides.
        rule.onNodeWithText("Share", useUnmergedTree = true).performClick()
        for (label in listOf("Exact", "100\u00A0m", "500\u00A0m", "1\u00A0km", "5\u00A0km")) rule.onNodeWithText(label).performScrollTo().assertExists()
        rule.onNodeWithText("5\u00A0km").performScrollTo().performClick()
        rule.onNodeWithText("Share", useUnmergedTree = true).performClick()
        rule.onNodeWithText("Exact").performScrollTo().performClick()
        rule.onNodeWithText("Share", useUnmergedTree = true).performClick()
        assertThat(got.map { it.roundMeters }).containsExactly(500, 5000, 0).inOrder()
        assertThat(got.map { it.includeAreas }).containsExactly(false, false, true).inOrder()
        assertThat(got.map { it.includeSpectra }).containsExactly(false, false, true).inOrder()
    }

    @Test fun exportSheetOffersTheTripRowOnlyWhenWired() {
        var opened = 0
        rule.setContent { ShotFrame { ExportSheetContent(hasTrack = true, exporting = null, onExport = { _, _, _ -> }, onShareTrip = { opened++ }) } }
        rule.onNodeWithText("Share trip…").performClick()
        assertThat(opened).isEqualTo(1)
    }

    @Test fun exportSheetHasNoTripRowByDefault() {
        rule.setContent { ShotFrame { ExportSheetContent(hasTrack = true, exporting = null, onExport = { _, _, _ -> }) } }
        rule.onNodeWithText("Share trip…").assertDoesNotExist()
    }

    @Test fun longPressSelectsSessionsAndSharesThemAsOneTrip() {
        val shared = mutableListOf<List<Long>>()
        val a = object : SessionsActions {
            override fun onShareTrip(ids: List<Long>) { shared += ids }
        }
        rule.setContent { ShotFrame { SessionsScreen(SessionsUiState(FakeData.sessions), a) } }
        rule.onNodeWithText("Příbram – halda Vojna", substring = true).performTouchInput { longClick() }
        rule.onNodeWithText("1 selected").assertExists()
        // a tap now toggles instead of opening
        rule.onNodeWithText("Smolník – odval Pech", substring = true).performClick()
        rule.onNodeWithText("2 selected").assertExists()
        rule.onNodeWithContentDescription("Share trip").performClick()
        assertThat(shared).hasSize(1)
        assertThat(shared.single()).containsExactly(2L, 4L)
        rule.onNodeWithText("2 selected").assertDoesNotExist()
    }

    @Test fun cancelSelectionLeavesTheListUntouched() {
        val a = RecordingSessions()
        rule.setContent { ShotFrame { SessionsScreen(SessionsUiState(FakeData.sessions), a) } }
        rule.onNodeWithText("Příbram – halda Vojna", substring = true).performTouchInput { longClick() }
        rule.onNodeWithContentDescription("Cancel selection").performClick()
        rule.onNodeWithText("1 selected").assertDoesNotExist()
        rule.onAllNodesWithText("Příbram", substring = true).onFirst().assertExists()
    }

    @Test fun zhavaTrackExportGoesThroughBlurredCallback() {
        val blurred = mutableListOf<Pair<SessionExportFormat, Int>>()
        val exact = mutableListOf<SessionExportFormat>()
        val privacy = mutableListOf<Boolean>()
        val actions = object : SessionDetailActions {
            override fun onExportForSharing(format: SessionExportFormat, blurMeters: Int, exactConfirmed: Boolean, trim: app.fieldtick.export.ShareTrim) {
                assertThat(exactConfirmed).isFalse()
                blurred += format to blurMeters
            }
            override fun onSetPrivate(isPrivate: Boolean) { privacy += isPrivate }
            override fun onExport(format: SessionExportFormat, target: ExportTarget, trim: app.fieldtick.export.ShareTrim) { exact += format }
        }
        rule.setContent {
            ShotFrame {
                SessionDetailScreen(
                    SessionDetailUiState(
                        header = FakeData.jachymovHeader, chart = FakeData.chart, hottestLat = 50.37, hottestLon = 12.91,
                        display = app.fieldtick.sessions.model.SessionsDisplay(defaultBlurMeters = 500),
                    ),
                    actions,
                )
            }
        }
        rule.onNodeWithText("Share to Žhavá místa").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("I have checked that this place may be published").performScrollTo().performClick()
        rule.onNodeWithText("1. Export the track (.rctrk)").performScrollTo().performClick()
        assertThat(blurred).containsExactly(SessionExportFormat.RCTRK to 500)
        assertThat(exact).isEmpty()
        rule.onNodeWithText("3. Open the map and add the place").performClick()
        rule.waitForIdle()
        assertThat(privacy).isEmpty() // never flipped automatically
        rule.onNodeWithText("Did you publish it?").assertExists()
    }

    @Test fun sessionDetailRendersAndChartIsDescribed() {
        rule.setContent {
            ShotFrame {
                SessionDetailScreen(
                    SessionDetailUiState(header = FakeData.jachymovHeader, chart = FakeData.chart, events = FakeData.events),
                    object : SessionDetailActions {},
                )
            }
        }
        rule.onNode(hasContentDescription("Dose-rate chart", substring = true)).assertExists()
    }
}
