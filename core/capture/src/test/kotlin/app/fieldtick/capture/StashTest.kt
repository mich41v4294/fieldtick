package app.fieldtick.capture

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit

class StashTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = 1_000_000L
    private val scheduled = ArrayList<Triple<String, Long, String>>()
    private val cancelled = ArrayList<String>()
    private var n = 0
    private fun stash() = CaptureStash(tmp.newFolder("stash"), { now }, reminders = object : CaptureReminderHook {
        override fun schedule(captureId: String, atMs: Long, title: String) { scheduled += Triple(captureId, atMs, title) }
        override fun cancel(captureId: String) { cancelled += captureId }
    }, newId = { "id${++n}" })
    private val day = TimeUnit.DAYS.toMillis(1)

    @Test fun `saved capture lists with 30 day expiry and a reminder five days before`() {
        val s = stash()
        val c = s.save(byteArrayOf(1, 2, 3), "  Example EX-100 ", CaptureTransport.BLE)
        assertThat(c.expiresAtMs).isEqualTo(now + 30 * day)
        assertThat(c.reminderAtMs).isEqualTo(now + 25 * day)
        assertThat(c.title).isEqualTo("Example EX-100")
        assertThat(scheduled.single()).isEqualTo(Triple("id1", now + 25 * day, "Example EX-100"))
        assertThat(s.list().single().sizeBytes).isEqualTo(3)
        assertThat(s.get("id1")!!.file.readBytes()).isEqualTo(byteArrayOf(1, 2, 3))
    }

    @Test fun `expired captures are deleted on list and their reminder cancelled`() {
        val s = stash()
        s.save(byteArrayOf(1), "a", CaptureTransport.USB)
        now += 29 * day
        assertThat(s.list()).hasSize(1)
        now += 2 * day
        assertThat(s.list()).isEmpty()
        assertThat(cancelled).contains("id1")
    }

    @Test fun `reminders due once`() {
        val s = stash()
        s.save(byteArrayOf(1), "a", CaptureTransport.BLE)
        assertThat(s.remindersDue()).isEmpty()
        now += 26 * day
        assertThat(s.remindersDue().map { it.id }).containsExactly("id1")
        s.markReminded("id1")
        assertThat(s.remindersDue()).isEmpty()
        assertThat(s.get("id1")!!.reminded).isTrue()
    }

    @Test fun `delete removes both files and ignores path tricks`() {
        val s = stash()
        s.save(byteArrayOf(1), "a", CaptureTransport.BLE)
        s.delete("../id1"); assertThat(s.list()).hasSize(1)
        s.delete("id1"); assertThat(s.list()).isEmpty()
    }

    @Test fun `newest first and orphans cleaned`() {
        val s = stash()
        s.save(byteArrayOf(1), "old", CaptureTransport.BLE); now += 1000
        s.save(byteArrayOf(2), "new", CaptureTransport.LAN)
        assertThat(s.list().map { it.title }).containsExactly("new", "old").inOrder()
        s.get("id1")!!.file.parentFile.resolve("id1.json").delete()
        assertThat(s.list().map { it.title }).containsExactly("new")
        assertThat(s.get("id1")).isNull()
    }

    @Test fun `a capture being saved is not swept as an orphan by a concurrent list`() {
        // The zip is streamed before its metadata is written; the reminder worker or the request screen listing the
        // stash meanwhile used to delete the half-written zip, and the next list then dropped the metadata too.
        val s = stash()
        var listedDuringSave = false
        val payload = ByteArray(64 * 1024) { it.toByte() }
        val slow = object : java.io.InputStream() {
            private val inner = payload.inputStream()
            override fun read(): Int = inner.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (!listedDuringSave && inner.available() < payload.size / 2) { listedDuringSave = true; s.list() }
                return inner.read(b, off, minOf(len, 4096))
            }
        }
        s.save(slow, "big", CaptureTransport.USB)
        assertThat(listedDuringSave).isTrue()
        val saved = s.list().single()
        assertThat(saved.file.readBytes()).isEqualTo(payload)
    }

    @Test fun `an old orphan zip is still removed`() {
        val s = stash()
        s.save(byteArrayOf(1), "a", CaptureTransport.BLE)
        val zip = s.get("id1")!!.file
        zip.parentFile.resolve("id1.json").delete()
        zip.setLastModified(System.currentTimeMillis() - TimeUnit.HOURS.toMillis(1))
        s.list()
        assertThat(zip.exists()).isFalse()
    }
}
