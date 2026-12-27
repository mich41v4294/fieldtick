package app.fieldtick.model

import java.text.Normalizer
import java.util.Locale

/**
 * One finding of the settings search: a setting row, a section header or a whole page. Text is already localized
 * (the host resolves the string-resource names of [SettingsRegistry] with the app's resources).
 *
 * @property pageRes string-resource name of the page title (`screen[1]` of the descriptor, e.g. `alarms_title`); the host
 *   maps it to a destination
 * @property key registry key of the setting, null for page and section-header entries
 * @property title the row title (what the row shows on its page, so the page can highlight it)
 * @property breadcrumb page title, then section header, e.g. ["Alarms", "Alert ladder"]; "Settings" is not repeated
 */
class SearchEntry(
    val pageRes: String,
    val key: String?,
    val title: String,
    val summary: String?,
    val keywords: List<String>,
    val breadcrumb: List<String>,
) {
    /** True for a whole page or a section header (nothing to highlight on arrival). */
    val isPage: Boolean get() = key == null
}

/**
 * Settings search: builds [SearchEntry]s from [SettingsRegistry] and matches a typed query against them, ignoring case
 * and diacritics ("zaloha" finds "Záloha"). Pure logic; the Settings root screen renders the result.
 */
object SettingsSearch {
    /** Pages that have no registry entry of their own (or that the registry only reaches through a sub-page). */
    val EXTRA_PAGES: List<String> = listOf(
        "backup_title", "device_title", "integrations_title", "settings_printers_title",
        "settings_notifications_title", "setup_title", "diag_title", "about_title",
    )

    /** Lower-case, no diacritics, one kind of space: the form both the query and the searched text are compared in. */
    fun normalize(text: String): String {
        val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD)
        val sb = StringBuilder(decomposed.length)
        for (c in decomposed) {
            when {
                Character.getType(c) == Character.NON_SPACING_MARK.toInt() -> Unit
                c == '\u00A0' || c == '\u202F' || c == '\u2060' -> sb.append(' ')
                // "ł", "đ", "ø" have no combining form; fold the ones the app's languages could meet.
                c == 'ł' || c == 'Ł' -> sb.append('l')
                c == 'đ' || c == 'Đ' -> sb.append('d')
                c == 'ø' || c == 'Ø' -> sb.append('o')
                else -> sb.append(c)
            }
        }
        return sb.toString().lowercase(Locale.ROOT).trim()
    }

    /** Resource name of the keywords string of a setting key, e.g. `display.keepScreenOn` -> `search_kw_display_keepScreenOn`. */
    fun keywordRes(key: String): String = "search_kw_" + key.replace('.', '_')

    /** Resource name of the keywords string of a page, e.g. `search_kw_page_backup_title`. */
    fun pageKeywordRes(pageRes: String): String = "search_kw_page_$pageRes"

    /**
     * Builds the entries. [text] resolves a string-resource name to its localized text (null = the string does not
     * exist in this build; the entry is left out). [keywords] resolves a keyword resource name to a comma-separated
     * list of synonyms, null = none.
     */
    fun buildEntries(
        text: (String) -> String?,
        keywords: (String) -> String? = { null },
        registry: List<SettingDescriptor> = SettingsRegistry.all,
    ): List<SearchEntry> {
        fun kw(name: String): List<String> = keywords(name).orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val out = ArrayList<SearchEntry>()
        val seen = HashSet<String>()
        fun add(e: SearchEntry) {
            // A page is one result; a setting and a section header of the same name on one page are one result too (the setting wins).
            val id = if (e.breadcrumb.size <= 1 && e.key == null) "page\u0000${e.pageRes}" else "${e.pageRes}\u0000${normalize(e.title)}"
            if (seen.add(id)) out += e
        }
        val listed = registry.filter { it.screen.size >= 2 }
        val pages = (listed.map { it.screen[1] } + EXTRA_PAGES).distinct()
        // Pages first, so a page title outranks the settings that merely sit on it.
        for (page in pages) {
            val title = text(page) ?: continue
            add(SearchEntry(page, null, title, null, kw(pageKeywordRes(page)), listOf(title)))
        }
        // Settings, then the section headers they sit under.
        for (d in listed) {
            val title = text(d.titleRes) ?: continue
            val crumbs = d.screen.drop(1).mapNotNull(text)
            add(
                SearchEntry(
                    pageRes = d.screen[1], key = d.key, title = title, summary = d.summaryRes?.let(text),
                    keywords = kw(keywordRes(d.key)), breadcrumb = crumbs,
                ),
            )
        }
        for (d in listed) {
            if (d.screen.size < 3) continue
            val header = text(d.screen[2]) ?: continue
            val page = text(d.screen[1]) ?: continue
            add(SearchEntry(d.screen[1], null, header, null, emptyList(), listOf(page, header)))
        }
        return out
    }

    /**
     * The entries that match [query], best first. Every word of the query must occur somewhere in the entry; a hit in the
     * title beats the keywords, which beat the summary, which beats the page and section names. An empty query matches nothing.
     */
    fun search(entries: List<SearchEntry>, query: String): List<SearchEntry> {
        val words = normalize(query).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val scored = ArrayList<Pair<Int, Int>>() // (score, index)
        entries.forEachIndexed { i, e ->
            val title = normalize(e.title)
            val kws = e.keywords.map(::normalize)
            val summary = e.summary?.let(::normalize).orEmpty()
            val crumbs = e.breadcrumb.joinToString(" ") { normalize(it) }
            var total = 0
            for (w in words) {
                val s = when {
                    title.startsWith(w) || title.contains(" $w") -> 0
                    title.contains(w) -> 1
                    kws.any { it.startsWith(w) || it.contains(" $w") } -> 2
                    kws.any { it.contains(w) } -> 3
                    summary.contains(w) -> 4
                    crumbs.contains(w) -> 5
                    else -> return@forEachIndexed
                }
                total += s
            }
            // Equal scores keep the build order: pages, then settings, then section headers.
            scored += total to i
        }
        return scored.sortedWith(compareBy({ it.first }, { it.second })).map { entries[it.second] }
    }
}
