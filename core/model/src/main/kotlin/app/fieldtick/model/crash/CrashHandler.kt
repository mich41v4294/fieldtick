package app.fieldtick.model.crash

/**
 * Uncaught-exception handler that writes a local crash record and then hands the exception to the previous handler,
 * so Android still shows its crash dialog and kills the process as usual.
 *
 * @param header device and app lines (version, Android version, model, process): no identifiers, no locations
 * @param logTail the app's own recent in-memory log lines, newest last; empty if none exists
 */
class CrashHandler(
    private val store: CrashStore,
    private val previous: Thread.UncaughtExceptionHandler?,
    private val header: () -> String,
    private val logTail: () -> List<String> = { emptyList() },
    private val clock: () -> Long = System::currentTimeMillis,
    private val logLines: Int = LOG_LINES,
) : Thread.UncaughtExceptionHandler {

    @Volatile private var handling = false

    override fun uncaughtException(t: Thread, e: Throwable) {
        // A crash inside the handler must never replace the original one.
        if (!handling) {
            handling = true
            try {
                store.write(CrashKind.CRASH, clock(), describe(e), buildRecord(t, e))
            } catch (_: Throwable) {
            }
        }
        previous?.uncaughtException(t, e)
    }

    internal fun buildRecord(t: Thread, e: Throwable): String = buildString {
        appendLine("FieldTick crash record")
        appendLine("kind=CRASH")
        appendLine("time=" + clock())
        appendLine(runCatching { header() }.getOrDefault("header unavailable").trim())
        appendLine("thread=" + CrashScrubber.message(t.name, 80))
        appendLine()
        appendLine("--- stack trace ---")
        append(stackTrace(e))
        val lines = runCatching { logTail() }.getOrDefault(emptyList()).takeLast(logLines)
        if (lines.isNotEmpty()) {
            appendLine()
            appendLine("--- app log (last ${lines.size} lines) ---")
            lines.forEach { appendLine(CrashScrubber.message(it, 400)) }
        }
    }

    companion object {
        const val LOG_LINES = 50
        private const val MAX_CAUSES = 6
        private const val MAX_FRAMES = 60

        fun install(
            store: CrashStore,
            header: () -> String,
            logTail: () -> List<String> = { emptyList() },
        ): CrashHandler {
            val handler = CrashHandler(store, Thread.getDefaultUncaughtExceptionHandler(), header, logTail)
            Thread.setDefaultUncaughtExceptionHandler(handler)
            return handler
        }

        fun describe(e: Throwable): String {
            val msg = CrashScrubber.message(e.message, 150)
            return e.javaClass.name + if (msg.isEmpty()) "" else ": $msg"
        }

        /** Class names, scrubbed messages and frames of the exception and its causes (no `printStackTrace`). */
        fun stackTrace(e: Throwable): String = buildString {
            var cur: Throwable? = e
            var depth = 0
            val seen = HashSet<Throwable>()
            while (cur != null && seen.add(cur) && depth < MAX_CAUSES) {
                appendLine((if (depth == 0) "" else "Caused by: ") + describe(cur))
                val frames = cur.stackTrace
                frames.take(MAX_FRAMES).forEach { appendLine("\tat $it") }
                if (frames.size > MAX_FRAMES) appendLine("\t... ${frames.size - MAX_FRAMES} more")
                cur = cur.cause
                depth++
            }
        }
    }
}
