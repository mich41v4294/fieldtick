package app.fieldtick.readme.detectors

import app.fieldtick.model.SettingDescriptor
import app.fieldtick.model.SettingsRegistry

/** English strings of every module (`res/values/strings*.xml`), name -> distinct unescaped texts (one unless two modules clash). */
internal fun readEnglishStrings(ctx: DocsContext): Map<String, Set<String>> {
    val result = linkedMapOf<String, MutableSet<String>>()
    val tag = Regex("""<string\s+name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
    ctx.root.walkTopDown()
        .onEnter { it.name != "build" && it.name != ".git" && it.name != ".gradle" }
        .filter { it.isFile && it.extension == "xml" && it.parentFile.name == "values" && it.name.startsWith("strings") }
        .sortedBy { it.path }
        .forEach { f ->
            for (m in tag.findAll(f.readText())) {
                val name = m.groupValues[1]
                val text = unescapeAndroid(m.groupValues[2])
                result.getOrPut(name) { linkedSetOf() }.add(text)
            }
        }
    return result
}

private fun unescapeAndroid(raw: String): String = raw
    .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
    .replace("\\'", "'").replace("\\\"", "\"").replace("\\n", " ").replace("\\u00A0", " ").replace("\u00A0", " ")
    .replace(Regex("""\s+"""), " ").trim()

/** docs/SETTINGS.md: every user-facing setting with where to find it, its default and its description. */
internal object SettingsSection : Section {
    override val id = "settings"
    override val files = listOf("docs/SETTINGS.md")

    override fun render(ctx: DocsContext): String {
        val strings = readEnglishStrings(ctx)
        fun res(name: String, what: String): String {
            val texts = strings[name] ?: error("SettingsRegistry: string resource '$name' ($what) does not exist in any res/values/strings*.xml")
            require(texts.size == 1) { "SettingsRegistry: string resource '$name' ($what) has different English texts in different modules: $texts" }
            return texts.single()
        }
        val user = SettingsRegistry.all.filter { it.screen.isNotEmpty() }
        return buildString {
            append("Generated from the settings registry (`core/model` `SettingsRegistry`) and the English string resources; ")
            append("do not edit by hand. The registry is checked against the real defaults and stored keys by unit tests.\n\n")
            append("| Where | Setting | Default | Stored as | Description |\n|---|---|---|---|---|\n")
            for (d in user) {
                val path = d.screen.joinToString(" › ") { res(it, "screen of ${d.key}") }
                val title = res(d.titleRes, "title of ${d.key}")
                val summary = d.summaryRes?.let { res(it, "summary of ${d.key}") }?.replace(Regex("%\\d?\\$?[sd]"), "…") ?: "-"
                append("| ${esc(path)} | ${esc(title)} | ${esc(defaultText(d))} | `${d.key}` (${d.type.name.lowercase().replace('_', ' ')}) | ${esc(summary)} |\n")
            }
            val internal = SettingsRegistry.all.filter { it.screen.isEmpty() }
            append("\nInternal state (no screen): ")
            append(internal.joinToString(", ") { "`${it.key}`" })
            append(".\n")
        }
    }

    private fun esc(s: String) = s.replace("|", "\\|")

    private fun defaultText(d: SettingDescriptor): String {
        val v = d.default
        val text = when (v) {
            null -> "none (system default)"
            true -> "On"
            false -> "Off"
            is Set<*> -> v.joinToString(", ") { (it as? Enum<*>)?.name ?: it.toString() }
            is Enum<*> -> v.name
            is Double -> trimNumber(v)
            is Float -> v.toString().removeSuffix(".0")
            is String -> if (v.isEmpty()) "(empty)" else v
            else -> v.toString()
        }
        return if (d.unit.isNotEmpty() && v is Number) "$text ${d.unit}" else text
    }

    private fun trimNumber(v: Double): String = if (v == Math.rint(v)) v.toLong().toString() else v.toString()
}
