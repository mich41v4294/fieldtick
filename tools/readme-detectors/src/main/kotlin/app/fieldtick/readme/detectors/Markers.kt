package app.fieldtick.readme.detectors

/**
 * Generated-section markers shared by every generator:
 *
 * ```
 * <!-- BEGIN GENERATED: id -->
 * ...generated block...
 * <!-- END GENERATED: id -->
 * ```
 *
 * Inline sections (a number inside a sentence) put both markers on the same line with the value between them.
 * Exactly one ordered pair per id per file is allowed; everything outside the pair is left byte-for-byte intact.
 */
internal object Markers {
    private val ANY = Regex("<!-- (BEGIN|END) GENERATED: ([A-Za-z0-9._-]+) -->")

    fun begin(id: String) = "<!-- BEGIN GENERATED: $id -->"
    fun end(id: String) = "<!-- END GENERATED: $id -->"

    /** Ids that have a BEGIN or END marker in [text] (used to reject markers without a generator). */
    fun idsIn(text: String): Set<String> = ANY.findAll(text).map { it.groupValues[2] }.toSet()

    /** Replace the region of [id] in [text] with [body] (block form unless [inline]). */
    fun replace(text: String, id: String, body: String, inline: Boolean = false, file: String = "file"): String {
        val begin = begin(id)
        val end = end(id)
        val b = text.indexOf(begin)
        val e = text.indexOf(end)
        require(b >= 0 && e > b) { "$file must contain one ordered $begin / $end pair" }
        require(text.indexOf(begin, b + begin.length) < 0) { "$file has duplicate begin markers for '$id'" }
        require(text.indexOf(end, e + end.length) < 0) { "$file has duplicate end markers for '$id'" }
        val region = if (inline) begin + body + end else begin + "\n" + body.trim('\n') + "\n" + end
        return text.substring(0, b) + region + text.substring(e + end.length)
    }
}
