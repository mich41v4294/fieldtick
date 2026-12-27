package app.fieldtick.model.board

import java.util.Locale

/** CSV of a leaderboard set for sharing (Drive, e-mail, a spreadsheet). Numbers use a dot and no locale grouping. */
object LeaderboardCsv {
    const val HEADER = "board,rank,name,value,unit,find,find_dose_usv_h"

    private val units = mapOf(
        BoardKind.FAIR to "x_background", BoardKind.FINDS to "finds", BoardKind.HOTTEST to "usv_h", BoardKind.GROUND to "m2", BoardKind.WALK to "m",
    )

    /** Refuses a set that includes the viewer's Private finds: those are for the screen only. */
    fun render(set: BoardSet, title: String? = null, note: String? = null): String {
        require(!set.includesPrivate) { "A leaderboard with private finds must not be exported" }
        val sb = StringBuilder()
        if (title != null) sb.append("# ").append(title.replace('\n', ' ').replace('\r', ' ')).append("\r\n")
        // e.g. "3 finds left out of the find boards (not marked as shareable)": the reader knows the boards are not complete
        if (note != null) sb.append("# ").append(note.replace('\n', ' ').replace('\r', ' ')).append("\r\n")
        sb.append(HEADER).append("\r\n")
        for (b in set.boards) for (e in b.entries) {
            sb.append(b.kind.name.lowercase(Locale.ROOT)).append(',')
                .append(e.rank?.toString().orEmpty()).append(',')
                .append(cell(e.name)).append(',')
                .append(e.value?.let { number(b.kind, it) }.orEmpty()).append(',')
                .append(units.getValue(b.kind)).append(',')
                .append(cell(e.findName.orEmpty())).append(',')
                .append(e.doseMicroSvH?.let { String.format(Locale.ROOT, "%.3f", it) }.orEmpty())
                .append("\r\n")
        }
        return sb.toString()
    }

    private fun number(kind: BoardKind, v: Double): String = when (kind) {
        BoardKind.FINDS, BoardKind.GROUND, BoardKind.WALK -> String.format(Locale.ROOT, "%.0f", v)
        BoardKind.FAIR -> String.format(Locale.ROOT, "%.2f", v)
        BoardKind.HOTTEST -> String.format(Locale.ROOT, "%.3f", v)
    }

    /** RFC 4180 quoting, plus a leading apostrophe against spreadsheet formula injection (`=`, `+`, `-`, `@`). */
    internal fun cell(raw: String): String {
        var s = raw.replace('\n', ' ').replace('\r', ' ')
        if (s.isNotEmpty() && s[0] in "=+-@\t") s = "'$s"
        return if (s.any { it == ',' || it == '"' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
    }
}
