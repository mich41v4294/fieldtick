package app.fieldtick.crash

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import app.fieldtick.model.crash.CrashKind
import app.fieldtick.model.crash.CrashScrubber
import app.fieldtick.model.crash.CrashStore
import java.io.File
import java.io.InputStream

/** One entry of the system's exit history for this app (ApplicationExitInfo), reduced to what the record needs. */
class ExitEntry(
    val reason: Int,
    val timestampMs: Long,
    val description: String?,
    val importance: Int,
    val status: Int,
    val pssKb: Long,
    val rssKb: Long,
    /** ANR traces (a text stack dump); opened lazily, null for other reasons. */
    val trace: () -> InputStream?,
)

/**
 * On the next launch, turns the system's own record of how the previous processes died (API 30+) into crash records:
 * ANRs (with the ANR trace, size-capped), native crashes and Java crashes the handler could not record (e.g. killed
 * before it ran). Java crashes the handler already wrote are skipped.
 */
object ExitReasons {
    // ApplicationExitInfo.REASON_CRASH / REASON_CRASH_NATIVE / REASON_ANR (stable platform constants, API 30).
    const val REASON_CRASH = 4
    const val REASON_CRASH_NATIVE = 5
    const val REASON_ANR = 6

    const val MAX_TRACE_BYTES = 32 * 1024
    private val TERMINATION_SIGNALS = setOf(1, 2, 9, 15)
    private const val SEEN_FILE = "exit_seen.txt"
    /**
     * The system keeps 7 days of exit history across reinstalls and "clear data", so a fresh install must not report
     * crashes of its predecessor: on the first run only exits from the last minute count (a crash during the very first
     * launch, before this ran). Afterwards the stored "seen" timestamp is the lower bound.
     */
    const val FIRST_RUN_GRACE_MS = 60_000L
    private const val DUPLICATE_WINDOW_MS = 15_000L

    /** Reads the exit history and stores new entries. Safe to call on any thread; no-op below API 30. */
    fun collect(context: Context, store: CrashStore, dir: File, nowMs: Long = System.currentTimeMillis()) {
        if (Build.VERSION.SDK_INT < 30) return
        val am = context.getSystemService(ActivityManager::class.java) ?: return
        val infos = runCatching { am.getHistoricalProcessExitReasons(context.packageName, 0, 16) }.getOrDefault(emptyList())
        val entries = infos.map { i ->
            ExitEntry(
                reason = i.reason, timestampMs = i.timestamp, description = i.description, importance = i.importance,
                status = i.status, pssKb = i.pss, rssKb = i.rss,
                trace = { if (i.reason == ApplicationExitInfo.REASON_ANR) runCatching { i.traceInputStream }.getOrNull() else null },
            )
        }
        record(entries, store, File(dir, SEEN_FILE), nowMs)
    }

    /** Pure part of [collect]; returns how many records were written. */
    fun record(entries: List<ExitEntry>, store: CrashStore, seenFile: File, nowMs: Long): Int {
        val seen = runCatching { seenFile.readText().trim().toLong() }.getOrNull()
        val since = seen ?: (nowMs - FIRST_RUN_GRACE_MS)
        var written = 0
        for (e in entries.sortedBy { it.timestampMs }) {
            if (e.timestampMs <= since) continue
            val kind = when (e.reason) {
                REASON_ANR -> CrashKind.ANR
                REASON_CRASH_NATIVE -> CrashKind.NATIVE
                REASON_CRASH -> CrashKind.CRASH
                else -> continue
            }
            // A "native crash" whose signal is SIGHUP/SIGINT/SIGKILL/SIGTERM is somebody ending the process (kill -9, an
            // OEM task killer), not the app crashing: no prompt.
            if (kind == CrashKind.NATIVE && e.status in TERMINATION_SIGNALS) continue
            if (kind == CrashKind.CRASH && store.hasNear(CrashKind.CRASH, e.timestampMs, DUPLICATE_WINDOW_MS)) continue
            val summary = CrashScrubber.message(e.description, 150).ifEmpty { kind.name.lowercase() }
            val text = buildString {
                appendLine("FieldTick exit record")
                appendLine("kind=${kind.name}")
                appendLine("time=${e.timestampMs}")
                appendLine("reason=${e.reason} importance=${e.importance} status=${e.status} pssKb=${e.pssKb} rssKb=${e.rssKb}")
                appendLine("description=" + CrashScrubber.message(e.description, 300))
                if (kind == CrashKind.ANR) {
                    val trace = readCapped(e.trace)
                    if (trace.isNotEmpty()) {
                        appendLine()
                        appendLine("--- ANR trace (first ${MAX_TRACE_BYTES / 1024} KB, scrubbed) ---")
                        append(CrashScrubber.text(trace))
                    }
                }
            }
            if (store.write(kind, e.timestampMs, summary, text) != null) written++
        }
        entries.maxOfOrNull { it.timestampMs }?.let { newest ->
            runCatching { seenFile.parentFile?.mkdirs(); seenFile.writeText(maxOf(newest, seen ?: 0L).toString()) }
        } ?: runCatching { if (seen == null) { seenFile.parentFile?.mkdirs(); seenFile.writeText(nowMs.toString()) } }
        return written
    }

    private fun readCapped(open: () -> InputStream?): String = runCatching {
        open()?.use { s ->
            val buf = ByteArray(MAX_TRACE_BYTES)
            var n = 0
            while (n < buf.size) {
                val r = s.read(buf, n, buf.size - n)
                if (r < 0) break
                n += r
            }
            String(buf, 0, n, Charsets.UTF_8)
        }.orEmpty()
    }.getOrDefault("")
}
