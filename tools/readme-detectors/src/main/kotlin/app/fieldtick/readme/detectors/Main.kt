package app.fieldtick.readme.detectors

import java.io.File
import kotlin.system.exitProcess

/** Usage: Main <repository-root> [--check]. */
fun main(args: Array<String>) {
    require(args.isNotEmpty()) { "usage: Main <repository-root> [--check]" }
    val check = args.drop(1).contains("--check")
    require(args.drop(1).all { it == "--check" }) { "usage: Main <repository-root> [--check]" }
    val root = File(args[0]).canonicalFile
    try {
        val result = generate(root, check)
        val action = if (check) "checked" else if (result.changed) "updated" else "unchanged"
        println("Supported detectors README $action (${result.detectorCount} drivers).")
    } catch (e: StaleReadmeException) {
        System.err.println(e.message)
        exitProcess(1)
    }
}
