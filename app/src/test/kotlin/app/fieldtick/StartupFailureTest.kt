package app.fieldtick

import androidx.test.core.app.ApplicationProvider
import app.fieldtick.group.GroupRepository
import app.fieldtick.ui.group.GroupRuntime
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Regression: group mode builds its engine (Keystore, storage) on the app scope at start-up. A failure there used to
 * escape the app scope's coroutine and reach the thread's uncaught-exception handler, which ends the process (and,
 * under Robolectric, leaked into the next test). It must now only be logged: group mode stays unavailable.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StartupFailureTest {
    private val app: FieldTickApp = ApplicationProvider.getApplicationContext()
    private val previousHandler = Thread.getDefaultUncaughtExceptionHandler()

    @After fun tearDown() {
        Thread.setDefaultUncaughtExceptionHandler(previousHandler)
        app.graphOverride = null
    }

    @Test fun aGroupModeStartUpFailureDoesNotEscapeTheAppScope() {
        val release = CountDownLatch(1)
        val attempted = CountDownLatch(1)
        // A graph whose group mode is "present" but whose runtime cannot be built (Keystore / storage failure).
        val graph = object : AppGraph(app) {
            override val groupCore: GroupRepository? =
                Proxy.newProxyInstance(GroupRepository::class.java.classLoader, arrayOf(GroupRepository::class.java)) { _, _, _ -> null } as GroupRepository
            override val groupRuntime: GroupRuntime
                get() {
                    release.await(10, TimeUnit.SECONDS)
                    attempted.countDown()
                    throw IllegalStateException("simulated Keystore failure")
                }
        }
        app.graphOverride = graph
        app.onCreate() // installs the crash recorder as the default handler; replaced below so we see what escapes
        val escaped = CopyOnWriteArrayList<Throwable>()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> escaped += e }
        release.countDown()
        assertThat(attempted.await(10, TimeUnit.SECONDS)).isTrue()
        // Give the throwing launch time to finish: an escaped exception reaches the handler right away.
        Thread.sleep(500)
        assertThat(escaped.filter { "simulated Keystore failure" in it.toString() }).isEmpty()
    }
}
