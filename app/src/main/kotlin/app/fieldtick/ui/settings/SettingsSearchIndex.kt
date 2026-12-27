package app.fieldtick.ui.settings

import android.content.res.Resources
import app.fieldtick.model.SearchEntry
import app.fieldtick.model.SettingsSearch

/**
 * The entries of the settings search, in the language of [resources]. The registry (`SettingsRegistry`) names its
 * titles, summaries and sections by string-resource name, and those strings live in several modules, so they are looked
 * up by name here, where all of them are merged (`res/raw/keep.xml` keeps them through resource shrinking).
 */
internal fun settingsSearchEntries(resources: Resources, packageName: String): List<SearchEntry> {
    fun text(name: String): String? {
        val id = resources.getIdentifier(name, "string", packageName)
        return if (id == 0) null else runCatching { resources.getString(id) }.getOrNull()
    }
    return SettingsSearch.buildEntries(text = ::text, keywords = ::text)
}
