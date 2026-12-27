package app.fieldtick.model.crash

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CrashHandlerTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Prev : Thread.UncaughtExceptionHandler {
        var got: Throwable? = null
        override fun uncaughtException(t: Thread, e: Throwable) { got = e }
    }

    @Test fun `writes a scrubbed record and chains to the previous handler`() {
        val store = CrashStore(tmp.newFolder())
        val prev = Prev()
        val h = CrashHandler(
            store, prev, header = { "app=app.fieldtick version=1.0 (1)\nandroid=15 sdk=35" },
            logTail = { (1..80).map { "line $it serial=RC-110-004321 lat=50.3729127 at 12:00" } },
            clock = { 1_700_000_000_000L },
        )
        val ex = IllegalStateException("bad state for RC-110-004321 at lat=50.3729127 owner a.b@example.com", RuntimeException("cause 50.3729127, 12.9186403"))
        h.uncaughtException(Thread.currentThread(), ex)
        assertThat(prev.got).isSameInstanceAs(ex)
        val rec = store.list().single()
        assertThat(rec.kind).isEqualTo(CrashKind.CRASH)
        val text = store.read(rec.name)!!
        assertThat(text).contains("java.lang.IllegalStateException")
        assertThat(text).contains("Caused by: java.lang.RuntimeException")
        assertThat(text).contains("version=1.0")
        assertThat(text).contains("thread=")
        assertThat(text).contains("last 50 lines")
        assertThat(text).contains("line 80")
        assertThat(text).doesNotContain("line 30 ")
        for (secret in listOf("004321", "50.3729127", "12.9186403", "example.com")) assertThat(text).doesNotContain(secret)
    }

    @Test fun `a failing store or header never blocks the previous handler`() {
        val prev = Prev()
        val blocked = tmp.newFile() // a file where the directory should be
        val h = CrashHandler(CrashStore(java.io.File(blocked, "x")), prev, header = { error("no header") })
        h.uncaughtException(Thread.currentThread(), RuntimeException("x"))
        assertThat(prev.got).isNotNull()
    }

    @Test fun `scrubber removes identifiers and coordinates`() {
        val t = CrashScrubber.text("mac AA:BB:CC:DD:EE:FF ip 192.168.1.77 host=myhost name=Alice phone: +420 123 456 789 file /storage/emulated/0/Download/secret.gpx content://x/y 50.1234,14.5678")
        for (s in listOf("AA:BB", "192.168", "myhost", "Alice", "420 123", "secret.gpx", "content://", "50.1234")) assertThat(t).doesNotContain(s)
    }
}
