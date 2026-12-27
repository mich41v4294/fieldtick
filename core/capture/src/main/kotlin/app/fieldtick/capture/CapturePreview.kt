package app.fieldtick.capture

/** One line of the review text; [highlights] are the character ranges that were redacted (to be drawn marked). */
data class PreviewLine(val text: String, val highlights: List<IntRange> = emptyList())

data class PreviewFile(
    val name: String,
    val group: ShareGroup?,
    val sizeBytes: Int,
    /** First [CapturePreviewBuilder.maxLines] lines; [totalLines] tells how many there are. */
    val lines: List<PreviewLine>,
    val totalLines: Int,
)

/** Per-group summary for the checkboxes on the review screen. [itemCount] is frames, markers, characteristics, ... */
data class GroupPreview(
    val group: ShareGroup,
    val optional: Boolean,
    val included: Boolean,
    val itemCount: Int,
    val sizeBytes: Int,
    val files: List<String>,
    /** What the redactor replaced inside this group, by kind. */
    val removed: Map<String, Int> = emptyMap(),
)

/** Things that are never collected, so the review screen can list them. The UI maps these to strings. */
enum class NotIncluded { PHONE_LOCATION, PHOTOS, CONTACTS_AND_ACCOUNTS, OWNER_NAME, DETECTOR_COMMANDS }

/** Everything the review screen shows. Built from the same [PreparedCapture] the ZIP is written from. */
data class CapturePreview(
    val groups: List<GroupPreview>,
    val files: List<PreviewFile>,
    /** Uncompressed size of what would be shared. */
    val totalBytes: Int,
    /** Removed from the shared content, by kind (address, serial, ip, host, email, coordinates, name). */
    val removed: RedactionReport,
    val outcome: CaptureOutcome,
    val truncated: Set<String>,
    val notIncluded: List<NotIncluded> = NotIncluded.entries,
) {
    fun file(name: String): PreviewFile? = files.firstOrNull { it.name == name }
}

object CapturePreviewBuilder {
    const val maxLines = 200

    fun build(
        data: CaptureData,
        include: Set<ShareGroup>,
        hasher: IdHasher,
        options: RedactionOptions = RedactionOptions(),
    ): CapturePreview {
        val chosen = include + ShareGroup.entries.filter { !it.optional }
        val shared = CaptureExporter.prepare(data, chosen, hasher, options)
        val everything = CaptureExporter.prepare(data, ShareGroup.entries.toSet(), hasher, options)
        val groups = ShareGroup.entries.mapNotNull { g ->
            val files = everything.files.filter { it.group == g }
            val items = itemCount(g, everything.data)
            if (files.isEmpty() && items == 0 && g.optional.not()) return@mapNotNull null
            if (files.isEmpty() && items == 0) return@mapNotNull null
            GroupPreview(g, g.optional, g in chosen, items, files.sumOf { it.size }, files.map { it.name }, everything.report.byGroup[g].orEmpty())
        }
        val previews = shared.files.map { f ->
            val lines = f.text.lineSequence().filter { it.isNotEmpty() }.toList()
            PreviewFile(f.name, f.group, f.size, lines.take(maxLines).map { line(it) }, lines.size)
        }
        return CapturePreview(groups, previews, shared.files.sumOf { it.size }, shared.report, shared.data.outcome, shared.data.truncated)
    }

    private fun itemCount(g: ShareGroup, d: CaptureData): Int = when (g) {
        ShareGroup.ADVERTISEMENT -> d.advertisements.size
        ShareGroup.SERVICES -> (d.gatt?.services?.sumOf { it.characteristics.size } ?: 0) + (d.usb?.interfaces?.size ?: 0) + (d.lan?.probes?.size ?: 0)
        ShareGroup.DEVICE_INFO -> d.deviceInfo.size
        ShareGroup.RAW_FRAMES -> d.frames.size
        ShareGroup.MARKERS -> d.markers.size
        ShareGroup.NOTES -> if (d.notes.isNotBlank()) 1 else 0
        ShareGroup.READINGS, ShareGroup.LOGS, ShareGroup.APP_SETTINGS -> d.extras.count { it.group == g }
    }

    private val TOKEN = Regex("""(?:MAC|IP|HOST|serial|name|id)?#[0-9a-f]{8}|<redacted>|<coordinates>|<name>""")
    private val HEX_FIELD = Regex(""""hex":"([0-9a-f]*)"""")
    private val REDACTED_FIELD = Regex(""""redacted":\[(.*?)\]""")
    private val SPAN = Regex(""""off":(\d+),"len":(\d+)""")

    private fun line(text: String): PreviewLine {
        val marks = ArrayList<IntRange>()
        TOKEN.findAll(text).forEach { marks += it.range }
        val hex = HEX_FIELD.find(text)
        val spans = REDACTED_FIELD.find(text)
        if (hex != null && spans != null) {
            val start = hex.groups[1]!!.range.first
            SPAN.findAll(spans.groupValues[1]).forEach { m ->
                val off = m.groupValues[1].toInt()
                val len = m.groupValues[2].toInt()
                marks += (start + off * 2) until (start + (off + len) * 2)
            }
        }
        return PreviewLine(text, marks.sortedBy { it.first })
    }
}
