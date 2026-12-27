package app.fieldtick.readme.detectors

private val INCLUDE = Regex("""include\("(:[^"]+)"\)""")
private val PROJECT_DEP = Regex("""\b(?:api|implementation|compileOnly|runtimeOnly)\(project\("(:[^"]+)"\)\)""")

/** Production module graph from settings.gradle.kts and each module's main dependency declarations. */
internal fun readModuleGraph(ctx: DocsContext): Map<String, List<String>> {
    val modules = INCLUDE.findAll(ctx.text("settings.gradle.kts")).map { it.groupValues[1] }.toList()
    return modules.filter { !it.startsWith(":tools:") }.associateWith { module ->
        val build = ctx.file(module.trim(':').replace(':', '/') + "/build.gradle.kts")
        if (!build.isFile) emptyList() else {
            PROJECT_DEP.findAll(build.readText()).map { it.groupValues[1] }.distinct().filter { !it.startsWith(":tools:") }.sorted().toList()
        }
    }
}

/** docs/MODULES.md: dependency table and a Mermaid graph. */
internal object ModuleGraphSection : Section {
    override val id = "module-graph"
    override val files = listOf("docs/MODULES.md")
    override fun render(ctx: DocsContext): String {
        val graph = readModuleGraph(ctx)
        fun node(m: String) = m.trim(':').replace(Regex("[^A-Za-z0-9]"), "_")
        return buildString {
            append("Generated from `settings.gradle.kts` and the `api`/`implementation`/`compileOnly`/`runtimeOnly` project ")
            append("dependencies of each module (test-only and tools modules left out; a dependency that only some build ")
            append("configurations use is still listed). Do not edit by hand; run `./gradlew generateDocs`.\n\n")
            append("```mermaid\ngraph LR\n")
            for ((module, deps) in graph) {
                append("  ${node(module)}[\"$module\"]\n")
                deps.forEach { append("  ${node(module)} --> ${node(it)}\n") }
            }
            append("```\n\n")
            append("| Module | Depends on |\n|---|---|\n")
            for ((module, deps) in graph) {
                append("| `$module` | ${if (deps.isEmpty()) "none" else deps.joinToString(", ") { "`$it`" }} |\n")
            }
        }
    }
}
