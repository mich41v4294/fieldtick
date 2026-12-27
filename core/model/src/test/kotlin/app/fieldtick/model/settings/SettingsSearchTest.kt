package app.fieldtick.model.settings

import app.fieldtick.model.SettingsRegistry
import app.fieldtick.model.SettingsSearch
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SettingsSearchTest {
    private val cs = mapOf(
        "settings_title" to "Nastavení",
        "backup_title" to "Záloha",
        "sound_title" to "Zvuk a řeč",
        "sound_announce_header" to "Hlasová hlášení",
        "sound_announce_enabled" to "Hlásit hodnoty hlasem",
        "display_title" to "Displej",
        "display_outdoor_header" to "Venku",
        "display_keep_on" to "Nevypínat displej",
        "display_keep_on_summary" to "Displej zůstane svítit, dokud běží měření.",
        "display_glove" to "Režim pro rukavice",
        "alarms_title" to "Alarmy",
        "alarms_ladder_header" to "Stupně alarmu",
        "alarms_level_notice" to "Upozornění",
    )
    private val sk = mapOf(
        "backup_title" to "Záloha",
        "sound_title" to "Zvuk a reč",
        "display_title" to "Displej",
        "display_keep_on" to "Nevypínať displej",
        "display_outdoor_header" to "Vonku",
        "alarms_title" to "Alarmy",
        "alarms_ladder_header" to "Stupne alarmu",
        "alarms_level_notice" to "Ľahké upozornenie",
    )
    private val keywords = mapOf(
        SettingsSearch.keywordRes("display.keepScreenOn") to "screen on, awake, stay on, svítit",
        SettingsSearch.keywordRes("display.gloveMode") to "gloves, rukavice",
        SettingsSearch.pageKeywordRes("backup_title") to "restore, export",
    )

    private fun entries(texts: Map<String, String>) =
        SettingsSearch.buildEntries(text = { texts[it] }, keywords = { keywords[it] })

    private fun titles(texts: Map<String, String>, q: String) =
        SettingsSearch.search(entries(texts), q).map { it.title }

    @Test fun normalizeStripsCaseDiacriticsAndNonBreakingSpaces() {
        assertThat(SettingsSearch.normalize("  Záloha ")).isEqualTo("zaloha")
        assertThat(SettingsSearch.normalize("ŘEČ")).isEqualTo("rec")
        assertThat(SettingsSearch.normalize("Ľahké upozornenie")).isEqualTo("lahke upozornenie")
        assertThat(SettingsSearch.normalize("ä ô ĺ ŕ ť ď ň")).isEqualTo("a o l r t d n")
        assertThat(SettingsSearch.normalize("10\u00A0µSv/h")).isEqualTo("10 µsv/h")
    }

    @Test fun czechQueriesIgnoreDiacriticsBothWays() {
        assertThat(titles(cs, "zaloha")).contains("Záloha")
        assertThat(titles(cs, "ZÁLOHA")).contains("Záloha")
        assertThat(titles(cs, "zvuk")).contains("Zvuk a řeč")
        assertThat(titles(cs, "rec")).contains("Zvuk a řeč")
        assertThat(titles(cs, "hlasem")).contains("Hlásit hodnoty hlasem")
        assertThat(titles(cs, "nevypinat")).contains("Nevypínat displej")
    }

    @Test fun slovakDiacriticsMatchPlainLetters() {
        assertThat(titles(sk, "lahke")).contains("Ľahké upozornenie")
        assertThat(titles(sk, "nevypinat")).contains("Nevypínať displej")
        assertThat(titles(sk, "rec")).contains("Zvuk a reč")
    }

    @Test fun synonymsFindTheSetting() {
        val en = mapOf("display_title" to "Display", "display_outdoor_header" to "Outdoors", "display_keep_on" to "Keep screen on", "display_glove" to "Glove mode")
        assertThat(titles(en, "awake")).containsExactly("Keep screen on")
        assertThat(titles(en, "gloves")).containsExactly("Glove mode")
        assertThat(titles(cs, "rukavice")).contains("Režim pro rukavice")
    }

    @Test fun pageKeywordsFindThePage() {
        assertThat(titles(cs, "restore")).containsExactly("Záloha")
    }

    @Test fun everyWordMustMatchAndMissesAreEmpty() {
        assertThat(titles(cs, "displej svitit")).isNotEmpty() // summary: "svítit"
        assertThat(titles(cs, "displej xyz")).isEmpty()
        assertThat(titles(cs, "   ")).isEmpty()
        assertThat(titles(cs, "")).isEmpty()
    }

    @Test fun titleHitsOutrankSummaryAndSectionHits() {
        val hits = SettingsSearch.search(entries(cs), "displej")
        // The page "Displej" and the row "Nevypínat displej" (title) come before the summary-only hit ("Displej zůstane...") .
        assertThat(hits.first().title).isEqualTo("Displej")
        assertThat(hits.first().isPage).isTrue()
    }

    @Test fun pageTitleOutranksItsSettings() {
        val hits = SettingsSearch.search(entries(cs), "alarmy")
        assertThat(hits.first().title).isEqualTo("Alarmy")
        // The settings of the page follow through the page name.
        assertThat(hits.map { it.title }).contains("Upozornění")
    }

    @Test fun settingsCarryTheirPageBreadcrumbAndPage() {
        val e = entries(cs).first { it.key == "display.keepScreenOn" }
        assertThat(e.pageRes).isEqualTo("display_title")
        assertThat(e.breadcrumb).containsExactly("Displej", "Venku").inOrder()
        assertThat(e.keywords).contains("awake")
    }

    @Test fun duplicatesAndMissingStringsAreDropped() {
        val e = entries(mapOf("alarms_title" to "Alarms", "alarms_battery_header" to "Battery", "alarms_battery_detector" to "Detector"))
        // Two registry keys (warning/critical) share the title "Detector": one entry. Everything unresolved is skipped.
        assertThat(e.count { it.title == "Detector" && it.pageRes == "alarms_title" }).isEqualTo(1)
        assertThat(e.none { it.title == "settings_title" }).isTrue()
    }

    @Test fun everyUserFacingSettingHasAPageAndNoInternalOnesLeak() {
        val everything = SettingsSearch.buildEntries(text = { it })
        val keys = everything.mapNotNull { it.key }.toSet()
        val listed = SettingsRegistry.all.filter { it.screen.size >= 2 }
        assertThat(listed.map { it.key }).containsAtLeastElementsIn(keys)
        // Rows that share a title on one page (warning/critical battery levels) are one search result.
        val titles = everything.filter { !it.isPage }.map { it.title }.toSet()
        assertThat(titles).containsAtLeastElementsIn(listed.map { it.titleRes }.distinct())
        // Internal state (no screen) is never searchable.
        assertThat(keys).doesNotContain("onboardingDone")
        assertThat(everything.map { it.pageRes }.toSet()).containsAtLeast("alarms_title", "sound_title", "display_title", "backup_title")
    }
}
