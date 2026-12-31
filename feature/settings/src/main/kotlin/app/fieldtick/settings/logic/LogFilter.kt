package app.fieldtick.settings.logic

import app.fieldtick.codec.TimeText
import app.fieldtick.settings.LogLevel
import app.fieldtick.settings.LogLine
import java.util.Locale

/** Pure filtering/formatting of the diagnostics log. */
object LogFilter {
    /**
     * Lines at or above [minLevel] whose tag or message contains every whitespace-separated
     * word of [query] (case-insensitive). Newest first when [newestFirst].
     */
    fun apply(lines: List<LogLine>, query: String, minLevel: LogLevel, newestFirst: Boolean = true): List<LogLine> {
        val words = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        val filtered = lines.filter { l ->
            l.level >= minLevel && words.all { w ->
                l.message.lowercase(Locale.ROOT).contains(w) || l.tag.lowercase(Locale.ROOT).contains(w)
            }
        }
        return if (newestFirst) filtered.asReversed() else filtered
    }

    /** Plain-text export in chronological order, UTC timestamps, one line per entry. */
    fun toText(lines: List<LogLine>): String = lines.sortedBy { it.wallMs }.joinToString("\n") { l ->
        "${TimeText.isoUtcMillis(l.wallMs)} ${l.level.name.first()} ${l.tag}: ${l.message}"
    }
}
