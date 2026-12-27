package app.fieldtick.model.crash

import java.io.File

enum class CrashKind { CRASH, ANR, NATIVE }

/** One stored record (a small UTF-8 text file in app-private storage). */
data class CrashRecord(
    val name: String,
    val timeMs: Long,
    val kind: CrashKind,
    val sizeBytes: Long,
    /** First line of the exception or the exit description, for list rows. */
    val summary: String,
)

/**
 * Crash records on disk: the newest [maxRecords] files, each at most [maxRecordBytes]. Pure java.io so the phone
 * and the watch share it. Nothing here touches the network; records leave the device only when the user shares a
 * bug report that includes them.
 */
class CrashStore(
    private val dir: File,
    private val maxRecords: Int = MAX_RECORDS,
    private val maxRecordBytes: Int = MAX_RECORD_BYTES,
) {
    /** Writes [text] as a new record and drops the oldest ones. Returns null if the disk refused it. */
    @Synchronized
    fun write(kind: CrashKind, timeMs: Long, summary: String, text: String): File? = runCatching {
        dir.mkdirs()
        val body = limit(text)
        var target = File(dir, fileName(timeMs, kind))
        var n = 1
        while (target.exists()) target = File(dir, fileName(timeMs, kind, n++))
        val tmp = File(dir, target.name + ".tmp")
        tmp.writeText("summary=" + CrashScrubber.message(summary, 200) + "\n" + body, Charsets.UTF_8)
        if (!tmp.renameTo(target)) { tmp.delete(); return null }
        prune()
        target
    }.getOrNull()

    @Synchronized
    fun list(): List<CrashRecord> = runCatching {
        dir.listFiles().orEmpty().mapNotNull { f -> parse(f) }.sortedByDescending { it.timeMs }
    }.getOrDefault(emptyList())

    @Synchronized
    fun read(name: String): String? {
        if (!isRecordName(name)) return null
        return runCatching { File(dir, name).takeIf { it.isFile }?.readText(Charsets.UTF_8) }.getOrNull()
    }

    /** True when a record of [kind] exists within [windowMs] of [timeMs] (de-duplicates exit info vs the handler). */
    fun hasNear(kind: CrashKind, timeMs: Long, windowMs: Long): Boolean =
        list().any { it.kind == kind && kotlin.math.abs(it.timeMs - timeMs) <= windowMs }

    /** Records newer than the last [markSeen]. */
    fun unseen(): List<CrashRecord> {
        val seen = seenUpTo()
        return list().filter { it.timeMs > seen }
    }

    /** The user has been told about every record stored so far. */
    @Synchronized
    fun markSeen() {
        runCatching {
            dir.mkdirs()
            val newest = list().maxOfOrNull { it.timeMs } ?: return
            File(dir, SEEN_FILE).writeText(maxOf(newest, seenUpTo()).toString())
        }
    }

    @Synchronized
    fun deleteAll() {
        runCatching { dir.listFiles().orEmpty().filter { isRecordName(it.name) || it.name.endsWith(".tmp") }.forEach { it.delete() } }
    }

    /** Newest-first concatenation, for the bug report. */
    fun combinedText(): String = list().joinToString("\n\n=====\n\n") { r -> "# " + r.name + "\n" + read(r.name).orEmpty() }

    private fun seenUpTo(): Long = runCatching { File(dir, SEEN_FILE).readText().trim().toLong() }.getOrDefault(0L)

    private fun prune() {
        dir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }.forEach { it.delete() }
        list().drop(maxRecords).forEach { File(dir, it.name).delete() }
    }

    private fun limit(text: String): String {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size <= maxRecordBytes) return text
        // Keep the head (stack trace) and mark the cut; cut on a char boundary.
        return String(bytes, 0, maxRecordBytes, Charsets.UTF_8).trimEnd('\uFFFD') + "\n[truncated]\n"
    }

    private fun parse(f: File): CrashRecord? {
        val m = NAME.matchEntire(f.name) ?: return null
        val kind = runCatching { CrashKind.valueOf(m.groupValues[2]) }.getOrNull() ?: return null
        val summary = runCatching { f.useLines { it.firstOrNull().orEmpty() } }.getOrDefault("").removePrefix("summary=")
        return CrashRecord(f.name, m.groupValues[1].toLong(), kind, f.length(), summary)
    }

    companion object {
        const val MAX_RECORDS = 5
        const val MAX_RECORD_BYTES = 48 * 1024
        const val SEEN_FILE = "seen.txt"
        private val NAME = Regex("""crash-(\d{13,})(?:-\d+)?-(CRASH|ANR|NATIVE)\.txt""")

        fun isRecordName(name: String): Boolean = NAME.matches(name)

        private fun fileName(timeMs: Long, kind: CrashKind, n: Int = 0): String =
            "crash-" + timeMs.toString().padStart(13, '0') + (if (n > 0) "-$n" else "") + "-" + kind.name + ".txt"
    }
}
