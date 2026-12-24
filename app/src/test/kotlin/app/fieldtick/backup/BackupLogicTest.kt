package app.fieldtick.backup

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.TimeZone

@OptIn(ExperimentalCoroutinesApi::class)
class BackupLogicTest {
    private val prague = TimeZone.getTimeZone("Europe/Prague")
    private val day = 24 * 60 * 60_000L

    /** 2026-12-23 13:05:00 UTC = 14:05 in Prague. */
    private val now = 1_798_031_100_000L

    @Test fun fileNameHasLocalDateTimeAndVersion() {
        assertThat(BackupNaming.fileName(now, "0.1.0", prague)).isEqualTo("FieldTick-backup-2026-12-23_1405-v0.1.0.zip")
        assertThat(BackupNaming.fileName(now, null, prague)).isEqualTo("FieldTick-backup-2026-12-23_1405.zip")
        // Odd version strings can't break out of the name.
        assertThat(BackupNaming.fileName(now, "1.0/../x beta", prague)).isEqualTo("FieldTick-backup-2026-12-23_1405-v1.0..xbeta.zip")
        assertThat(BackupNaming.folderFileName(now + 7_000, "0.1.0", prague)).isEqualTo("FieldTick-backup-2026-12-23_140507-v0.1.0.zip")
    }

    @Test fun onlyOurBackupsAreRecognised() {
        assertThat(BackupNaming.isOurs("FieldTick-backup-2026-12-23_1405-v0.1.0.zip")).isTrue()
        assertThat(BackupNaming.isOurs("FieldTick-backup-2026-12-23_140507.zip")).isTrue()
        assertThat(BackupNaming.isOurs("FieldTick-backup-2026-12-23_1405-v0.1.0 (1).zip")).isTrue()
        assertThat(BackupNaming.isOurs("holiday-photos.zip")).isFalse()
        assertThat(BackupNaming.isOurs("FieldTick-backup-notes.txt")).isFalse()
        assertThat(BackupNaming.isOurs(SafTreeFolder.PROBE_NAME)).isFalse()
    }

    @Test fun sameMinuteSharesAreUniqueAndRemainRetentionCandidates() {
        val first = BackupNaming.shareFileName(now, "0.1.0", prague)
        val second = BackupNaming.shareFileName(now, "0.1.0", prague)
        assertThat(first).isNotEqualTo(second)
        assertThat(BackupNaming.isOurs(first)).isTrue()
        assertThat(BackupNaming.isOurs(second)).isTrue()
        val old = "FieldTick-backup-2026-12-20_0300-v0.1.0.zip"
        assertThat(BackupNaming.toDelete(listOf(old, first, second), keep = 2)).containsExactly(old)
    }

    @Test fun retentionKeepsTheNewestAndNeverTouchesOtherFiles() {
        val names = listOf(
            "FieldTick-backup-2026-12-20_0300-v0.1.0.zip",
            "FieldTick-backup-2026-12-23_140507-v0.1.0.zip",
            "notes.txt",
            "FieldTick-backup-2026-12-21_030000-v0.1.0.zip",
            "FieldTick-backup-2026-12-23_1405-v0.1.0.zip", // manual save, same minute as the newest auto one
            "FieldTick-backup-2026-11-01_0300.zip",
        )
        assertThat(BackupNaming.toDelete(names, keep = 3)).containsExactly(
            "FieldTick-backup-2026-12-20_0300-v0.1.0.zip",
            "FieldTick-backup-2026-11-01_0300.zip",
        )
        assertThat(BackupNaming.toDelete(names, keep = 10)).isEmpty()
        // keep is at least 1: the backup just written always stays.
        assertThat(BackupNaming.toDelete(names, keep = 0)).hasSize(4)
    }

    @Test fun reminder() {
        fun r(last: Long?, first: Long?, data: Boolean = true, days: Int = 7) = BackupReminders.reminder(last, first, data, now, days)
        assertThat(r(now - 6 * day, null)).isNull()
        assertThat(r(now - 9 * day, null)).isEqualTo(BackupReminder(9))
        assertThat(r(now - 9 * day, null, days = 14)).isNull()
        assertThat(r(now - 9 * day, null, days = 0)).isNull()
        // Never backed up: the clock starts at first use.
        assertThat(r(null, now - 2 * day)).isNull()
        assertThat(r(null, now - 8 * day)).isEqualTo(BackupReminder(null))
        assertThat(r(null, null)).isNull()
        // Nothing recorded yet: no nagging on a fresh install.
        assertThat(r(null, now - 80 * day, data = false)).isNull()
        assertThat(r(now - 80 * day, null, data = false)).isNull()
    }

    @Test fun copyReportsProgressAndHonoursCancellation() = runTest {
        val data = ByteArray(1_000_000) { it.toByte() }
        val out = ByteArrayOutputStream()
        val seen = mutableListOf<Float?>()
        val n = copyWithProgress(ByteArrayInputStream(data), out, data.size.toLong()) { seen += it }
        assertThat(n).isEqualTo(data.size.toLong())
        assertThat(out.toByteArray()).isEqualTo(data)
        assertThat(seen.last()).isEqualTo(1f)
        assertThat(seen.filterNotNull()).isInOrder()

        // A slow source: cancel while copying.
        val started = CompletableDeferred<Unit>()
        val slow = object : InputStream() {
            override fun read(): Int = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                started.complete(Unit)
                Thread.sleep(1)
                return len
            }
        }
        val job = async(kotlinx.coroutines.Dispatchers.IO) { copyWithProgress(slow, ByteArrayOutputStream(), null) }
        started.await()
        job.cancel()
        job.join()
        assertThat(job.isCancelled).isTrue()
    }
}
