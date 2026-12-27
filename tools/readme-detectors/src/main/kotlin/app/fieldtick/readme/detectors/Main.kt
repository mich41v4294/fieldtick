package app.fieldtick.readme.detectors

import java.io.File
import kotlin.system.exitProcess

private const val USAGE = "usage: Main <repository-root> [--check] [--full]"

/**
 * Regenerates (or, with `--check`, verifies) every generated documentation region.
 * `--full` adds the sections that need CI-produced inputs (merged manifests).
 */
fun main(args: Array<String>) {
    require(args.isNotEmpty()) { USAGE }
    val flags = args.drop(1)
    require(flags.all { it == "--check" || it == "--full" }) { USAGE }
    val check = "--check" in flags
    val root = File(args[0]).canonicalFile
    try {
        val result = runDocs(DocsContext(root, full = "--full" in flags), ALL_SECTIONS, check)
        val action = if (check) "checked" else if (result.changedFiles.isEmpty()) "unchanged" else "updated ${result.changedFiles}"
        println("Generated docs $action (${result.sectionCount} sections).")
    } catch (e: StaleDocsException) {
        System.err.println(e.message)
        exitProcess(1)
    }
}
