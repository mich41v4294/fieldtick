package app.fieldtick.readme.detectors

import java.io.File

/**
 * Everything a generator may read: the repository root and whether the optional "full" inputs
 * (files exported by Gradle tasks from the merged manifests, see [PermissionsSection]) are required.
 */
internal class DocsContext(val root: File, val full: Boolean) {
    fun file(path: String): File = File(root, path)
    fun text(path: String): String {
        val f = file(path)
        require(f.isFile) { "Missing source file for docs generation: $path" }
        return f.readText()
    }
}

/** One generated region. [render] is a pure function of repository files. */
internal interface Section {
    val id: String
    /** Files (relative to the repository root) that contain this section's markers. */
    val files: List<String>
    val inline: Boolean get() = false
    /** Full sections need inputs that only CI produces; they are skipped unless `--full`. */
    val needsFull: Boolean get() = false
    fun render(ctx: DocsContext): String
}

internal class StaleDocsException(val stale: List<String>) : IllegalStateException(
    "Generated docs are stale: ${stale.joinToString(", ")}. Run ./gradlew generateDocs and commit the result.",
)

internal data class DocsResult(val changedFiles: List<String>, val sectionCount: Int)

/** Documentation files scanned for markers that no section owns (typos would silently never update). */
private fun markdownFiles(root: File): List<File> =
    root.walkTopDown()
        .onEnter { it.name != "build" && it.name != ".git" && it.name != ".gradle" && it.name != "node_modules" }
        .filter { it.isFile && it.extension == "md" }
        .toList()

/**
 * Render every section into its files. In check mode nothing is written and a [StaleDocsException] lists
 * the files that would change.
 */
internal fun runDocs(ctx: DocsContext, sections: List<Section>, check: Boolean): DocsResult {
    val active = sections.filter { !it.needsFull || ctx.full }
    val owned = sections.map { it.id }.toSet()
    require(owned.size == sections.size) { "Duplicate section ids: ${sections.groupBy { it.id }.filter { it.value.size > 1 }.keys}" }
    for (md in markdownFiles(ctx.root)) {
        val unknown = Markers.idsIn(md.readText()) - owned
        require(unknown.isEmpty()) { "${md.relativeTo(ctx.root).invariantSeparatorsPath} has markers without a generator: $unknown" }
    }
    val pending = linkedMapOf<String, String>()
    for (section in active) {
        val body = section.render(ctx)
        for (path in section.files) {
            val current = pending[path] ?: ctx.text(path)
            pending[path] = Markers.replace(current, section.id, body, section.inline, path)
        }
    }
    val changed = pending.filter { (path, text) -> ctx.file(path).readText() != text }.keys.toList()
    if (check && changed.isNotEmpty()) throw StaleDocsException(changed)
    if (!check) changed.forEach { ctx.file(it).writeText(pending.getValue(it)) }
    return DocsResult(changed, active.size)
}

/** Strict evaluator for the `const val` initialisers the docs read: integers joined by `*`, other constants. */
internal object KotlinConsts {
    fun read(source: String, name: String, file: String = "source"): Long {
        val m = Regex("""const\s+val\s+${Regex.escape(name)}\s*(?::\s*\w+)?\s*=\s*([^\n]+)""").find(source)
            ?: error("$file: constant $name not found")
        val expr = m.groupValues[1].substringBefore("//").trim()
        return eval(expr, source, file, name)
    }

    private fun eval(expr: String, source: String, file: String, name: String): Long {
        val terms = expr.split('*').map { it.trim() }
        require(terms.all { it.isNotEmpty() }) { "$file: cannot evaluate $name = $expr" }
        return terms.fold(1L) { acc, term ->
            val number = term.replace("_", "").removeSuffix("L").removeSuffix("l")
            val value = when {
                number.matches(Regex("\\d+")) -> number.toLong()
                term.matches(Regex("[A-Z][A-Z0-9_]*")) -> read(source, term, file)
                else -> error("$file: unsupported constant expression for $name: '$expr' (term '$term')")
            }
            acc * value
        }
    }

    fun bytes(value: Long): String = when {
        value % (1L shl 30) == 0L -> "${value shr 30} GiB"
        value % (1L shl 20) == 0L -> "${value shr 20} MiB"
        value % (1L shl 10) == 0L -> "${value shr 10} KiB"
        else -> "$value bytes"
    }
}
