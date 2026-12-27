package app.fieldtick.geosearch

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * Command line of the `generateGazetteer` Gradle task: `GazetteerTool <out.ftgz> <spec>...` where a spec is
 * `<dump file>[:<country,country>|*]` (a GeoNames `.zip` holding one `.txt`, or the plain `.txt`). Writes the binary
 * gazetteer and `<out>.meta` (input checksums and counts) so a rebuild from the same dumps is byte-identical.
 */
object GazetteerTool {
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size >= 2) { "usage: GazetteerTool <out> <dump[:CC,CC]>..." }
        val out = File(args[0])
        val builder = GazetteerBuilder()
        val meta = StringBuilder()
        for (spec in args.drop(1)) {
            val path = spec.substringBefore(':')
            val countries = spec.substringAfter(':', "*").let { if (it == "*") emptySet() else it.split(',').toSet() }
            val file = File(path)
            meta.append("source=").append(file.name).append(" sha256=").append(sha256(file)).append(" countries=").append(countries.ifEmpty { setOf("*") }.sorted().joinToString(",")).append('\n')
            var kept = 0
            open(file).bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    val cc = line.split('\t').getOrNull(8) ?: continue
                    if (countries.isNotEmpty() && cc !in countries) continue
                    if (builder.addGeoNamesLine(line)) kept++
                }
            }
            meta.append("  kept=").append(kept).append('\n')
        }
        val bytes = builder.build()
        out.parentFile?.mkdirs()
        out.writeBytes(bytes)
        meta.append("output=").append(out.name).append(" bytes=").append(bytes.size).append(" places=").append(Gazetteer.open(bytes).size).append('\n')
        File(out.path + ".meta").writeText(meta.toString())
        println(meta)
    }

    private fun open(f: File): InputStream = if (f.name.endsWith(".zip")) {
        val zip = ZipFile(f)
        // Country zips also carry readme.txt; the data file is the one named like the zip.
        val entry = zip.entries().asSequence().first { it.name == f.name.removeSuffix(".zip") + ".txt" }
        zip.getInputStream(entry)
    } else f.inputStream()

    private fun sha256(f: File): String =
        MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
}
