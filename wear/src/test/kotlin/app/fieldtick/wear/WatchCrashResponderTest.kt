package app.fieldtick.wear

import androidx.test.core.app.ApplicationProvider
import app.fieldtick.model.crash.CrashKind
import app.fieldtick.model.crash.CrashStore
import app.fieldtick.wearbridge.CrashRequest
import app.fieldtick.wearbridge.WatchCrashReport
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WatchCrashResponderTest {
    private fun responder(store: CrashStore) = WatchCrashResponder(store, "1.0 (1)", "Wear OS test", "Test Watch")

    @Test fun `replies with the stored records newest first, scrubbed`() {
        val app = ApplicationProvider.getApplicationContext<WatchApp>()
        val store = CrashStore(WatchApp.crashDir(app))
        store.deleteAll()
        store.write(CrashKind.CRASH, 1_700_000_000_000L, "older", "trace one")
        // Written by an older build that did not scrub: the responder scrubs on the way out as well.
        store.write(CrashKind.ANR, 1_700_000_001_000L, "newer", "trace two lat=50.3729127 mail me@example.org")
        val reply = WatchCrashReport.decode(responder(store).reply(CrashRequest(99)))!!
        assertThat(reply.requestId).isEqualTo(99)
        assertThat(reply.appVersion).isEqualTo("1.0 (1)")
        assertThat(reply.model).isEqualTo("Test Watch")
        assertThat(reply.records.map { it.kind }).containsExactly(CrashKind.ANR, CrashKind.CRASH).inOrder()
        val text = reply.records.first().text
        assertThat(text).contains("trace two")
        assertThat(text).doesNotContain("50.3729127")
        assertThat(text).doesNotContain("me@example.org")
        store.deleteAll()
    }

    @Test fun `no records gives an empty report and delete removes them`() {
        val app = ApplicationProvider.getApplicationContext<WatchApp>()
        val store = CrashStore(WatchApp.crashDir(app))
        store.deleteAll()
        assertThat(WatchCrashReport.decode(responder(store).reply(CrashRequest(1)))!!.records).isEmpty()
        store.write(CrashKind.CRASH, 1_700_000_000_000L, "s", "t")
        responder(store).deleteAll()
        assertThat(store.list()).isEmpty()
    }

    @Test fun `five maximum-size records still fit one message`() {
        val app = ApplicationProvider.getApplicationContext<WatchApp>()
        val store = CrashStore(WatchApp.crashDir(app))
        store.deleteAll()
        repeat(5) { store.write(CrashKind.CRASH, 1_700_000_000_000L + it, "s", "x".repeat(60_000)) }
        val bytes = responder(store).reply(CrashRequest(1))
        assertThat(bytes.size).isAtMost(WatchCrashReport.MAX_PAYLOAD_BYTES)
        assertThat(WatchCrashReport.decode(bytes)!!.truncated).isTrue()
        store.deleteAll()
    }
}
