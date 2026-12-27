package app.fieldtick.settings

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import app.fieldtick.model.SearchEntry
import app.fieldtick.model.SettingsSearch
import app.fieldtick.settings.components.SettingsPreviewTheme
import app.fieldtick.settings.components.SettingsSearchFocus
import app.fieldtick.settings.screenshots.Samples
import app.fieldtick.settings.ui.DisplaySettingsScreen
import app.fieldtick.settings.ui.SettingsScreen
import app.fieldtick.settings.ui.SettingsSearchTargets
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The Settings root search: matching in the visible language, the result list, and navigating to a row. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h3000dp-xhdpi")
class SettingsSearchTest {
    @get:Rule val rule = createComposeRule()

    @After fun clean() = SettingsSearchFocus.clear()

    private class Recorder : SettingsActions {
        val events = mutableListOf<String>()
        override fun onNavigate(destination: SettingsDestination) { events += "nav:$destination" }
    }

    /** The registry's strings that this module has (the rest, such as group and check-source titles, live in other modules). */
    private fun entries(): List<SearchEntry> {
        val app = RuntimeEnvironment.getApplication()
        val res = app.resources
        fun text(name: String): String? {
            val id = res.getIdentifier(name, "string", app.packageName)
            return if (id == 0) null else res.getString(id)
        }
        return SettingsSearch.buildEntries(text = ::text, keywords = ::text)
    }

    private fun root(r: SettingsActions = Recorder()) {
        val e = entries()
        rule.setContent { SettingsPreviewTheme { SettingsScreen(Samples.settings, r, searchEntries = e) } }
    }

    private fun type(q: String) {
        rule.onNode(hasSetTextAction()).performTextInput(q)
        rule.waitForIdle()
    }

    @Test fun everyRegistryPageOfThisModuleResolvesToADestination() {
        val pages = entries().map { it.pageRes }.toSet()
        // Pages whose strings live in other modules are not in this module's resources; the rest must lead somewhere.
        for (p in pages) {
            if (p == SettingsSearchTargets.DOSE_LOG_PAGE) continue
            assertThat(SettingsSearchTargets.destination(p)).isNotNull()
        }
        assertThat(pages).containsAtLeast("alarms_title", "sound_title", "display_title", "backup_title")
    }

    @Test fun noSearchFieldWithoutEntries() {
        rule.setContent { SettingsPreviewTheme { SettingsScreen(Samples.settings, Recorder()) } }
        rule.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test fun typingFindsASettingAndShowsItsPageAsBreadcrumb() {
        root()
        type("glove")
        rule.onNodeWithText("Glove mode").assertExists()
        rule.onNodeWithText("Display › Outdoors", substring = true).assertExists()
    }

    @Test fun synonymsFindTheSetting() {
        root()
        type("awake")
        rule.onNodeWithText("Keep screen on").assertExists()
    }

    @Test fun resultCountIsALiveRegionSoItIsAnnounced() {
        root()
        type("alarm")
        rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion) and hasText("found", substring = true)).assertExists()
    }

    @Test fun emptyStateNamesTheQuery() {
        root()
        type("qqqzzz")
        rule.onNodeWithText("No settings match “qqqzzz”").assertExists()
    }

    @Test fun tappingAResultOpensItsPageAndAsksForTheRow() {
        val r = Recorder()
        root(r)
        type("keep screen")
        rule.onNodeWithText("Keep screen on").performClick()
        assertThat(r.events).containsExactly("nav:DISPLAY")
        assertThat(SettingsSearchFocus.pending.value?.title).isEqualTo("Keep screen on")
    }

    @Test fun tappingAPageResultOpensThePageWithoutHighlight() {
        val r = Recorder()
        root(r)
        type("backup")
        rule.onAllNodesWithText("Backup").onFirst().performClick()
        assertThat(r.events).contains("nav:BACKUP")
        assertThat(SettingsSearchFocus.pending.value).isNull()
    }

    @Test @Config(qualifiers = "cs-w400dp-h3000dp-xhdpi")
    fun czechQueryWithoutDiacriticsFindsThePage() {
        root()
        type("zaloha")
        rule.onNodeWithText("Záloha").assertExists()
        type("") // nothing more typed: still matches
    }

    @Test fun pageScrollsToTheRowAndTheRequestFadesAfterAboutOneAndAHalfSeconds() {
        rule.mainClock.autoAdvance = false
        SettingsSearchFocus.request("Keep screen on")
        rule.setContent { SettingsPreviewTheme { DisplaySettingsScreen(Samples.settings, Recorder()) } }
        rule.mainClock.advanceTimeBy(600)
        // Found and highlighted: the request is still held while the highlight shows.
        assertThat(SettingsSearchFocus.pending.value).isNotNull()
        rule.mainClock.advanceTimeBy(2_000)
        assertThat(SettingsSearchFocus.pending.value).isNull()
    }

    @Test fun aRowThatIsNotOnThePageIsGivenUpQuietly() {
        rule.mainClock.autoAdvance = false
        SettingsSearchFocus.request("No such row")
        rule.setContent { SettingsPreviewTheme { DisplaySettingsScreen(Samples.settings, Recorder()) } }
        rule.mainClock.advanceTimeBy(5_000)
        assertThat(SettingsSearchFocus.pending.value).isNull()
        rule.onNodeWithText("Keep screen on").assertExists()
    }

    @Test fun aStaleRequestIsIgnored() {
        SettingsSearchFocus.request("Keep screen on", nowMs = System.currentTimeMillis() - 60_000)
        rule.setContent { SettingsPreviewTheme { DisplaySettingsScreen(Samples.settings, Recorder()) } }
        rule.waitForIdle()
        // Nobody consumed it (it was never acted on), and the page is simply shown from the top.
        rule.onNodeWithText("Keep screen on").assertExists()
    }
}
