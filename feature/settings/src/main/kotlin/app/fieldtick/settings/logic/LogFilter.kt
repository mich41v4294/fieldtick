package app.fieldtick.settings.logic

import app.fieldtick.settings.LogLevel
import app.fieldtick.settings.LogLine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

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
    fun toText(lines: List<LogLine>): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }
        return lines.sortedBy { it.wallMs }.joinToString("\n") { l ->
            "${fmt.format(Date(l.wallMs))} ${l.level.name.first()} ${l.tag}: ${l.message}"
        }
    }
}
