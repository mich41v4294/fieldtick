package app.fieldtick.readme.store

import java.io.File
import java.util.Locale

/**
 * Facts the Play listing states, each read from its real source of truth at build time (never typed by hand):
 *  - detector models and families: `*driver-metadata.json` beside the drivers (`models` + `modelsSource`), simulators excluded,
 *    a model named by two drivers counted once;
 *  - UI languages: the `values-*` resource directories of the app;
 *  - LiDAR regions: the rows of the source table in docs/LIDAR_SOURCES.md;
 *  - version: `--version` (the release tag) or version.txt.
 * See tools/readme-composer/store-listing/README.md for the placeholder reference.
 */
internal class ListingFacts(
    val models: List<String>,
    val families: List<String>,
    val languageTags: List<String>,
    val lidarRegions: List<String>,
    val version: String,
) {
    val examples = EXAMPLES

    init {
        for (e in EXAMPLES) check(families.any { it.contains(e, ignoreCase = true) }) { "example detector '$e' is not in any driver metadata ($families)" }
        check(models.isNotEmpty() && lidarRegions.isNotEmpty() && languageTags.isNotEmpty()) { "empty listing facts" }
    }

    /** Placeholder name to value (numbers are kept as numbers so `{name#one|few|many}` can pick a plural form). */
    private fun value(name: String, locale: String): Any = when (name) {
        "detector_models" -> models.size
        "detector_families" -> families.size
        "detector_examples" -> join(examples, locale)
        "detector_list" -> families.joinToString(", ")
        "languages" -> join(languageTags.map { Locale.forLanguageTag(it).getDisplayLanguage(Locale.forLanguageTag(locale.substringBefore('-'))) }, locale)
        "languages_count" -> languageTags.size
        "lidar_regions" -> lidarRegions.size
        "version" -> version
        else -> error("unknown placeholder {$name} (documented placeholders: ${NAMES})")
    }

    private fun join(l: List<String>, locale: String): String {
        val and = when (locale.substringBefore('-')) { "cs" -> "a"; "sk" -> "a"; else -> "and" }
        return l.dropLast(1).joinToString(", ") + " $and " + l.last()
    }

    /** Czech and Slovak: 1 | 2-4 | 5+ (and 0); English: 1 | other. */
    private fun form(n: Int, forms: List<String>, locale: String): String {
        val lang = locale.substringBefore('-')
        return if (lang == "cs" || lang == "sk") {
            check(forms.size == 3) { "cs/sk plural placeholders need three forms (1 | 2-4 | 5+): $forms" }
            when { n == 1 -> forms[0]; n in 2..4 -> forms[1]; else -> forms[2] }
        } else {
            check(forms.size == 2) { "en plural placeholders need two forms (1 | other): $forms" }
            if (n == 1) forms[0] else forms[1]
        }
    }

    /** `{name}` is the value; `{name#form1|form2[|form3]}` is the number followed by the right plural form. */
    fun expand(text: String, locale: String): String = PLACEHOLDER.replace(text) { m ->
        val v = value(m.groupValues[1], locale)
        val forms = m.groupValues[2]
        if (forms.isEmpty()) v.toString() else {
            check(v is Int) { "{${m.groupValues[1]}} is not a number, it has no plural forms" }
            "$v ${form(v, forms.split('|'), locale)}"
        }
    }.also { check(!Regex("\\{[A-Za-z_]+[#}]").containsMatchIn(it)) { "malformed placeholder left in: $it" } }

    companion object {
        val EXAMPLES = listOf("RadiaCode", "Raysid", "GQ GMC", "Rad Pro", "ScintiCore", "KC761")
        val NAMES = listOf("detector_models", "detector_families", "detector_examples", "detector_list", "languages", "languages_count", "lidar_regions", "version")
        val PLACEHOLDER = Regex("\\{([a-z_]+)(?:#([^{}]*))?\\}")

        fun load(root: File, version: String? = null): ListingFacts {
            val files = File(root, "core").walkTopDown().filter { it.isFile && it.name.endsWith("-driver-metadata.json") && "/build/" !in it.path }.toList()
            require(files.isNotEmpty()) { "no driver metadata under $root/core" }
            val families = sortedSetOf<String>(String.CASE_INSENSITIVE_ORDER)
            val models = linkedSetOf<String>()
            for (f in files) {
                val s = f.readText()
                if (Regex("\"simulator\"\\s*:\\s*true").containsMatchIn(s)) continue
                families += Regex("\"displayName\"\\s*:\\s*\"([^\"]+)\"").find(s)?.groupValues?.get(1) ?: error("no displayName in $f")
                Regex("\"models\"\\s*:\\s*\\[([^\\]]*)]").find(s)?.groupValues?.get(1)?.let { arr ->
                    Regex("\"((?:[^\"\\\\]|\\\\.)*)\"").findAll(arr).forEach { models += it.groupValues[1] }
                }
            }
            val langs = listOf("en") + File(root, "app/src/main/res").listFiles { d -> d.isDirectory && d.name.matches(Regex("values-[a-z]{2}")) }.orEmpty()
                .filter { File(it, "strings.xml").isFile }.map { it.name.removePrefix("values-") }.sorted()
            val lidar = File(root, "docs/LIDAR_SOURCES.md").readLines().dropWhile { !it.startsWith("| Country / area |") }.drop(2)
                .takeWhile { it.startsWith("|") }.map { it.split("|")[1].trim() }
            val ver = version ?: File(root, "version.txt").readText().trim()
            return ListingFacts(models.toList(), families.toList(), langs, lidar, ver.removePrefix("v"))
        }
    }
}

/** The tracked fastlane texts are rendered from the templates in `tools/readme-composer/store-listing` (one directory per locale). */
internal object ListingText {
    val files = listOf("title.txt", "short_description.txt", "full_description.txt")

    fun render(templates: File, locale: String, facts: ListingFacts): Map<String, String> =
        files.associateWith { name -> facts.expand(File(templates, "$locale/$name").readText(), locale) }

    fun generate(templates: File, out: File, facts: ListingFacts) {
        for (locale in Listing.locales) for ((name, text) in render(templates, locale, facts)) {
            File(out, "$locale/$name").apply { parentFile.mkdirs() }.writeText(text)
        }
    }

    /** Problems: tracked texts differing from the rendering, literal counts, undocumented or missing placeholders. */
    fun check(templates: File, out: File, facts: ListingFacts): List<String> {
        val p = mutableListOf<String>()
        val literal = Regex("\\b\\d{1,3}\\s+(detector|model|detektor|modelů|modely|modelov|rodin|rodín|famil|region|oblast|krajin|languages|jazyk)", RegexOption.IGNORE_CASE)
        val used = mutableSetOf<String>()
        for (locale in Listing.locales) for (name in files) {
            val tpl = File(templates, "$locale/$name").readText()
            used += ListingFacts.PLACEHOLDER.findAll(tpl).map { it.groupValues[1] }
            literal.find(tpl)?.let { p += "$locale/$name template has a literal count '${it.value}': use a placeholder" }
            val rendered = try { facts.expand(tpl, locale) } catch (e: IllegalStateException) { p += "$locale/$name: ${e.message}"; continue }
            val f = File(out, "$locale/$name")
            if (!f.isFile || f.readText() != rendered) p += "${f.path} is stale: run ./gradlew generateStoreListing"
        }
        val captionTexts = Listing.tagline.map { it.key to it.value } + Listing.shots.flatMap { sh -> sh.captions.flatMap { (l, c) -> listOf(l to c.headline, l to c.sub) } }
        for ((locale, t) in captionTexts) {
            literal.find(t)?.let { p += "caption '$t' has a literal count '${it.value}': use a placeholder" }
            used += ListingFacts.PLACEHOLDER.findAll(t).map { it.groupValues[1] }
            try { facts.expand(t, locale) } catch (e: IllegalStateException) { p += "caption '$t' ($locale): ${e.message}" }
        }
        val readme = File(templates, "README.md")
        val documented = if (readme.isFile) Regex("^\\| `\\{([a-z_]+)[}#]", RegexOption.MULTILINE).findAll(readme.readText()).map { it.groupValues[1] }.toSet() else emptySet()
        (ListingFacts.NAMES.toSet() - documented).forEach { p += "placeholder {$it} is not documented in ${readme.path}" }
        (documented - ListingFacts.NAMES.toSet()).forEach { p += "${readme.path} documents {$it}, which does not exist" }
        (used - ListingFacts.NAMES.toSet()).forEach { p += "a template or caption uses unknown placeholder {$it}" }
        return p
    }
}
