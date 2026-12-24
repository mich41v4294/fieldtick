package app.fieldtick.backup

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/** File names of backups FieldTick writes for the user (share, save, folder). */
object BackupNaming {
    const val PREFIX = "FieldTick-backup-"
    const val MIME = "application/zip"

    /** Matches names we created: `FieldTick-backup-2026-12-23_1405[-v0.1.0][ (1)].zip`. Retention only touches these. */
    private val OURS = Regex("""^FieldTick-backup-\d{4}-\d{2}-\d{2}_\d{4,6}.*\.zip$""")

    /**
     * `FieldTick-backup-2026-12-23_1405-v0.1.0.zip` in local time. The timestamp comes first, so sorting by
     * name is chronological (no need for the provider's often-missing last-modified column).
     */
    fun fileName(nowWallMs: Long, appVersion: String?, zone: TimeZone = TimeZone.getDefault()): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.ROOT).apply { timeZone = zone }.format(Date(nowWallMs))
        val version = appVersion?.filter { it.isLetterOrDigit() || it == '.' || it == '-' }?.take(24)?.trim('.', '-').orEmpty()
        return PREFIX + stamp + (if (version.isEmpty()) "" else "-v$version") + ".zip"
    }

    /**
     * A share copy gets a random suffix as well as the minute timestamp. Two shares started in the same
     * minute must both remain readable through their already-issued FileProvider URIs.
     */
    fun shareFileName(nowWallMs: Long, appVersion: String?, zone: TimeZone = TimeZone.getDefault()): String {
        val base = fileName(nowWallMs, appVersion, zone)
        val dot = base.lastIndexOf('.')
        val suffix = UUID.randomUUID().toString().take(8)
        return base.substring(0, dot) + "-$suffix" + base.substring(dot)
    }

    /** Same as [fileName] but with seconds, for the automatic folder backup (several runs in a minute stay distinct). */
    fun folderFileName(nowWallMs: Long, appVersion: String?, zone: TimeZone = TimeZone.getDefault()): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.ROOT).apply { timeZone = zone }.format(Date(nowWallMs))
        val version = appVersion?.filter { it.isLetterOrDigit() || it == '.' || it == '-' }?.take(24)?.trim('.', '-').orEmpty()
        return PREFIX + stamp + (if (version.isEmpty()) "" else "-v$version") + ".zip"
    }

    fun isOurs(name: String): Boolean = OURS.matches(name)

    /**
     * Names to delete so only the newest [keep] FieldTick backups stay. Other files are never touched.
     * Newest = greatest timestamp in the name (names sort chronologically).
     */
    fun toDelete(names: List<String>, keep: Int): List<String> {
        val ours = names.filter(::isOurs).sortedByDescending(::sortKey)
        return ours.drop(keep.coerceAtLeast(1))
    }

    /** The timestamp part, with seconds padded so `_1405` and `_140512` compare correctly. */
    private fun sortKey(name: String): String {
        val stamp = name.removePrefix(PREFIX).takeWhile { it.isDigit() || it == '-' || it == '_' }.trimEnd('-', '_')
        return stamp.padEnd("yyyy-MM-dd_HHmmss".length, '0') + name
    }
}

/** "Last backup 9 days ago" on the settings root and the backup screen. */
data class BackupReminder(
    /** Whole days since the last backup; null when there was never one. */
    val daysSinceLast: Int?,
)

object BackupReminders {
    private const val DAY_MS = 24 * 60 * 60_000L

    /**
     * A reminder when the last backup is older than [thresholdDays] (0 = reminders off). Without any backup the
     * clock starts at [firstSeenWallMs]; nothing is shown while there is nothing worth backing up ([hasData]).
     */
    fun reminder(lastWallMs: Long?, firstSeenWallMs: Long?, hasData: Boolean, nowWallMs: Long, thresholdDays: Int): BackupReminder? {
        if (thresholdDays <= 0 || !hasData) return null
        val threshold = thresholdDays * DAY_MS
        if (lastWallMs != null) {
            val age = nowWallMs - lastWallMs
            return if (age >= threshold) BackupReminder((age / DAY_MS).toInt()) else null
        }
        val since = firstSeenWallMs ?: return null
        return if (nowWallMs - since >= threshold) BackupReminder(null) else null
    }
}

/**
 * Copies [input] to [output] in chunks, reporting progress 0..1 against [totalBytes] (null progress when
 * unknown) and honouring coroutine cancellation between chunks.
 */
suspend fun copyWithProgress(input: InputStream, output: OutputStream, totalBytes: Long?, onProgress: (Float?) -> Unit = {}): Long {
    val buf = ByteArray(128 * 1024)
    var done = 0L
    var lastReported = -1
    while (true) {
        currentCoroutineContext().ensureActive()
        val n = input.read(buf)
        if (n < 0) break
        output.write(buf, 0, n)
        done += n
        if (totalBytes != null && totalBytes > 0) {
            val pct = ((done * 100) / totalBytes).toInt().coerceIn(0, 100)
            if (pct != lastReported) {
                lastReported = pct
                onProgress(pct / 100f)
            }
        }
    }
    output.flush()
    return done
}
