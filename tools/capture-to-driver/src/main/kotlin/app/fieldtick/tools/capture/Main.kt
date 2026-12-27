package app.fieldtick.tools.capture

import app.fieldtick.capture.CaptureFormatException
import app.fieldtick.capture.CaptureZipReader
import java.io.File
import kotlin.system.exitProcess

/** `--capture=<zip> --name=<Name> [--output=<dir>] [--root=<repo>]`; see build.gradle.kts. */
fun main(args: Array<String>) {
    val opts = args.filter { it.startsWith("--") && '=' in it }.associate { it.removePrefix("--").substringBefore('=') to it.substringAfter('=') }
    val capture = opts["capture"]?.takeIf { it.isNotBlank() }
    val name = opts["name"]?.takeIf { it.isNotBlank() }
    if (capture == null || name == null) {
        System.err.println("usage: ./gradlew :tools:capture-to-driver:generateDriver -Pcapture=<capture.zip> -Pname=<ExampleEx100> [-Poutput=<module dir>]")
        exitProcess(2)
    }
    val root = File(opts["root"] ?: ".")
    val file = File(capture).let { if (it.isAbsolute) it else File(root, capture).takeIf { f -> f.exists() } ?: it }
    if (!file.isFile) { System.err.println("capture file not found: $capture"); exitProcess(2) }
    val archive = try { CaptureZipReader.read(file) } catch (e: CaptureFormatException) { System.err.println("not a usable capture: ${e.message}"); exitProcess(1) }
    if (archive.version == 1) println("note: this is a v1 guide report without raw frames; only the manifest facts can be used")
    val module = try { DriverGenerator.generate(archive, name) } catch (e: IllegalArgumentException) { System.err.println(e.message); exitProcess(2) }
    val out = opts["output"]?.let { File(it).let { f -> if (f.isAbsolute) f else File(root, it) } } ?: File(root, "core/${module.names.module}")
    if (out.exists() && out.list()?.isNotEmpty() == true) { System.err.println("refusing to overwrite a non-empty directory: $out"); exitProcess(1) }
    module.writeTo(out)
    println("Generated ${module.files.size} files in $out")
    println("Read ${out.resolve("GENERATED.md")} for the next steps.")
}
