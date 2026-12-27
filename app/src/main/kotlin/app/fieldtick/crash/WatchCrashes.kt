package app.fieldtick.crash

import app.fieldtick.model.crash.CrashScrubber
import app.fieldtick.wearbridge.WatchCrashReport

/** What asking the connected watch for its crash records produced. */
sealed interface WatchCrashFetch {
    /** No watch, watch out of range, no Data Layer, or a watch app too old to answer. */
    data object Unreachable : WatchCrashFetch

    data class Reply(val report: WatchCrashReport) : WatchCrashFetch
}

/** The phone's way to the watch's crash records (the Wear Data Layer; a fake in tests). Never uploads anything. */
interface WatchCrashSource {
    /** Asks the watch for its records, waiting at most about [WatchCrashFormat.TIMEOUT_MS]. Never throws. */
    suspend fun fetch(): WatchCrashFetch

    /** Asks the watch to delete its records; true once the watch confirmed. */
    suspend fun deleteAll(): Boolean
}

object NoWatchCrashes : WatchCrashSource {
    override suspend fun fetch(): WatchCrashFetch = WatchCrashFetch.Unreachable
    override suspend fun deleteAll(): Boolean = false
}

object WatchCrashFormat {
    const val TIMEOUT_MS = 3_000L

    /** One line for the bug report README. */
    fun readmeLine(f: WatchCrashFetch): String = when (f) {
        WatchCrashFetch.Unreachable -> "watch: not reachable\n"
        is WatchCrashFetch.Reply ->
            "watch: ${f.report.records.size} crash record(s) in watch-crashes.txt" + (if (f.report.truncated) " (cut to fit the transfer)" else "") + "\n"
    }

    /**
     * `watch-crashes.txt`: the watch's app/OS/model lines then its records. Everything is scrubbed again here
     * (the watch already scrubbed it, but the phone does not trust what arrives over the link).
     */
    fun text(report: WatchCrashReport): String = buildString {
        appendLine("# watch")
        appendLine("app=" + CrashScrubber.message(report.appVersion, 200))
        appendLine("os=" + CrashScrubber.message(report.osVersion, 200))
        appendLine("model=" + CrashScrubber.message(report.model, 200))
        if (report.truncated) appendLine("note=some records were cut to fit the transfer from the watch")
        if (report.records.isEmpty()) appendLine("no crash records on the watch")
        report.records.forEach { r ->
            appendLine()
            appendLine("=====")
            appendLine()
            appendLine("# " + CrashScrubber.message(r.name, 80))
            appendLine(CrashScrubber.text(r.text))
        }
    }
}
