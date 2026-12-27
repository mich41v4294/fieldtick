package app.fieldtick.wear

import androidx.test.core.app.ApplicationProvider
import app.fieldtick.model.crash.CrashHandler
import app.fieldtick.model.crash.CrashKind
import app.fieldtick.model.crash.CrashStore
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WatchCrashRecorderTest {
    @Test fun `the watch app installs the recorder and records into its private folder`() {
        assertThat(Thread.getDefaultUncaughtExceptionHandler()).isInstanceOf(CrashHandler::class.java)
        val app = ApplicationProvider.getApplicationContext<WatchApp>()
        val store = CrashStore(WatchApp.crashDir(app))
        store.deleteAll()
        val handler = CrashHandler(store, previous = null, header = { "app=test" })
        handler.uncaughtException(Thread.currentThread(), IllegalStateException("boom lat=50.3729127"))
        val record = store.list().single()
        assertThat(record.kind).isEqualTo(CrashKind.CRASH)
        assertThat(store.read(record.name)).doesNotContain("50.3729127")
        store.deleteAll()
    }
}
