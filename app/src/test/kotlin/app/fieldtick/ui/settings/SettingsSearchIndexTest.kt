package app.fieldtick.ui.settings

import android.app.Application
import app.fieldtick.model.SettingsRegistry
import app.fieldtick.model.SettingsSearch
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The settings search is built by string name; every name the registry uses must exist in the merged app resources. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SettingsSearchIndexTest {
    private val application get() = RuntimeEnvironment.getApplication()

    private fun id(name: String) = application.resources.getIdentifier(name, "string", application.packageName)

    @Test fun everyNameTheRegistryUsesResolves() {
        val problems = mutableListOf<String>()
        for (d in SettingsRegistry.all) {
            if (d.screen.isEmpty()) continue
            for (n in d.screen + listOfNotNull(d.titleRes, d.summaryRes)) if (id(n) == 0) problems += "${d.key}: $n"
        }
        for (p in SettingsSearch.EXTRA_PAGES) if (id(p) == 0) problems += "extra page: $p"
        assertWithMessage(problems.joinToString("\n")).that(problems).isEmpty()
    }

    @Test fun indexCoversEverySettingPageAndSection() {
        val entries = settingsSearchEntries(application.resources, application.packageName)
        val registryKeys = SettingsRegistry.all.filter { it.screen.size >= 2 }.map { it.key }
        assertThat(entries.mapNotNull { it.key }).containsAtLeastElementsIn(registryKeys.filter { k ->
            // two keys with one title on one page (warning/critical levels) are one result
            SettingsRegistry.all.count { d -> d.screen.size >= 2 && d.titleRes == SettingsRegistry.all.first { it.key == k }.titleRes && d.screen[1] == SettingsRegistry.all.first { it.key == k }.screen[1] } == 1
        })
        // Pages and section headers are searchable too, and keywords are attached.
        assertThat(entries.any { it.isPage && it.title == "Backup" }).isTrue()
        assertThat(SettingsSearch.search(entries, "awake").map { it.title }).contains("Keep screen on")
        assertThat(SettingsSearch.search(entries, "restore").map { it.pageRes }).contains("backup_title")
    }

    @Test fun everyKeywordStringIsForARealSettingOrPage() {
        val keys = SettingsRegistry.all.map { SettingsSearch.keywordRes(it.key) }.toSet()
        val pages = (SettingsRegistry.all.mapNotNull { it.screen.getOrNull(1) } + SettingsSearch.EXTRA_PAGES)
            .map { SettingsSearch.pageKeywordRes(it) }.toSet()
        val fields = Class.forName("app.fieldtick.settings.R\$string").fields.map { it.name }.filter { it.startsWith("search_kw_") }
        assertThat(fields).isNotEmpty()
        val orphans = fields.filter { it !in keys && it !in pages }
        assertWithMessage("keyword strings that no setting or page uses: $orphans").that(orphans).isEmpty()
    }
}
