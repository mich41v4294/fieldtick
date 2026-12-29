package app.fieldtick.settings.screenshots

import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import app.fieldtick.model.SearchEntry
import app.fieldtick.model.SettingsSearch
import app.fieldtick.settings.NoSettingsActions
import app.fieldtick.settings.SettingsActions
import app.fieldtick.settings.SettingsDestination
import app.fieldtick.settings.components.SettingsPreviewTheme
import app.fieldtick.settings.components.SettingsSearchFocus
import app.fieldtick.settings.ui.AlarmsSettingsScreen
import app.fieldtick.settings.ui.DisplaySettingsScreen
import app.fieldtick.settings.ui.RESTORE_ITEM_TAG
import app.fieldtick.settings.ui.RESTORE_MENU_TAG
import app.fieldtick.settings.ui.SettingsScreen
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders of the settings search and "Restore defaults" (PNG to AUDIT_DIR, build/auditshots by default) plus the checks that
 * the restore flow asks the host exactly once and only after the confirmation.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h900dp-xhdpi")
class SettingsFeatureRendersTest {
    @get:Rule val compose = createComposeRule()
    private val dir = java.io.File(System.getenv("AUDIT_DIR") ?: "build/auditshots").also { it.mkdirs() }

    @After fun clean() = SettingsSearchFocus.clear()

    private fun entries(): List<SearchEntry> {
        val app = RuntimeEnvironment.getApplication()
        fun text(name: String): String? = app.resources.getIdentifier(name, "string", app.packageName).takeIf { it != 0 }?.let(app.resources::getString)
        return SettingsSearch.buildEntries(text = ::text, keywords = ::text)
    }

    private fun save(name: String, dialog: Boolean = false) {
        val node = if (dialog) compose.onNode(isDialog()) else compose.onRoot()
        val bmp = node.captureToImage().asAndroidBitmap()
        java.io.File(dir, "sf_$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun root(dark: Boolean = false) {
        val e = entries()
        compose.setContent { SettingsPreviewTheme(dark = dark) { SettingsScreen(Samples.settings, NoSettingsActions, onOpenRecords = {}, searchEntries = e) } }
        compose.waitForIdle()
    }

    private fun type(q: String) {
        compose.onNode(hasSetTextAction()).performTextInput(q)
        compose.waitForIdle()
    }

    @Test fun rootWithSearchField() { root(); save("root_en") }

    @Test fun resultsEn() { root(); type("sound"); save("results_en") }

    @Test fun synonymResultsEn() { root(); type("gloves"); save("results_synonym_en") }

    @Test fun emptyStateEn() { root(); type("qwertz"); save("empty_en") }

    @Test @Config(qualifiers = "cs-w360dp-h900dp-night-xhdpi")
    fun czechDiacriticInsensitiveDark() { root(dark = true); type("zaloha"); save("results_cs_dark") }

    @Test @Config(qualifiers = "sk-w360dp-h900dp-xhdpi")
    fun slovakEmptyState() { root(); type("xyzzy"); save("empty_sk") }

    @Test fun highlightedRowOnArrival() {
        compose.mainClock.autoAdvance = false
        SettingsSearchFocus.request("Keep screen on")
        compose.setContent { SettingsPreviewTheme { DisplaySettingsScreen(Samples.settings, NoSettingsActions) } }
        compose.mainClock.advanceTimeBy(700)
        save("highlight_display")
        compose.mainClock.advanceTimeBy(1_600)
        assertThat(SettingsSearchFocus.pending.value).isNull()
        save("highlight_faded")
    }

    private class Asks : SettingsActions {
        val pages = mutableListOf<SettingsDestination>()
        override fun onRestoreDefaults(page: SettingsDestination) { pages += page }
    }

    @Test fun restoreMenuThenConfirmationThenOneRequest() {
        val asks = Asks()
        compose.setContent { SettingsPreviewTheme { AlarmsSettingsScreen(Samples.settings, asks) } }
        compose.waitForIdle()
        compose.onNodeWithTag(RESTORE_MENU_TAG).performClick()
        compose.waitForIdle()
        save("restore_menu")
        compose.onNodeWithTag(RESTORE_ITEM_TAG).performClick()
        compose.waitForIdle()
        // Nothing is restored before the confirmation.
        assertThat(asks.pages).isEmpty()
        compose.onNodeWithText("Restore defaults for Alarms?").assertExists()
        compose.onNodeWithText("Your other settings stay as they are.", substring = true).assertExists()
        save("restore_dialog", dialog = true)
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertThat(asks.pages).isEmpty()

        compose.onNodeWithTag(RESTORE_MENU_TAG).performClick()
        compose.onNodeWithTag(RESTORE_ITEM_TAG).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Restore").performClick()
        compose.waitForIdle()
        assertThat(asks.pages).containsExactly(SettingsDestination.ALARMS)
    }

    @Test @Config(qualifiers = "cs-w360dp-h900dp-night-xhdpi")
    fun restoreDialogCzechDark() {
        compose.setContent { SettingsPreviewTheme(dark = true) { DisplaySettingsScreen(Samples.settings, NoSettingsActions) } }
        compose.onNodeWithTag(RESTORE_MENU_TAG).performClick()
        compose.onNodeWithTag(RESTORE_ITEM_TAG).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Obnovit výchozí hodnoty: Zobrazení?").assertExists()
        save("restore_dialog_cs_dark", dialog = true)
    }

    @Test @Config(qualifiers = "cs-w360dp-h900dp-xhdpi")
    fun connectionWatchdogCs() {
        val off = Samples.settings.let { it.copy(settings = it.settings.copy(alarm = it.settings.alarm.copy(connectionAlertsEnabled = false, connectionAlertsOnWatch = false))) }
        compose.setContent { SettingsPreviewTheme { AlarmsSettingsScreen(off, NoSettingsActions) } }
        compose.onNode(androidx.compose.ui.test.hasScrollToNodeAction())
            .performScrollToNode(androidx.compose.ui.test.hasText("Upozornit v telefonu při odpojení detektoru"))
        compose.waitForIdle()
        save("connection_watchdog_cs")
    }

    @Test @Config(qualifiers = "cs-w360dp-h900dp-xhdpi")
    fun peakLocatorUnavailableCs() {
        val off = Samples.settings.let { it.copy(settings = it.settings.copy(alarm = it.settings.alarm.copy(peakLocatorAvailable = false))) }
        compose.setContent { SettingsPreviewTheme { AlarmsSettingsScreen(off, NoSettingsActions) } }
        compose.onNode(androidx.compose.ui.test.hasScrollToNodeAction())
            .performScrollToNode(androidx.compose.ui.test.hasText("Hledač vrcholu a přesné hledání"))
        compose.waitForIdle()
        save("peak_locator_unavailable_cs")
    }
}
