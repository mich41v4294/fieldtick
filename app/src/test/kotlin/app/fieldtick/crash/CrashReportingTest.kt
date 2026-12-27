package app.fieldtick.crash

import app.fieldtick.model.crash.CrashKind
import app.fieldtick.model.crash.CrashRecord
import app.fieldtick.model.crash.CrashStore
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.ui.diagnostics.UiPrefsAccess
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream

@OptIn(ExperimentalCoroutinesApi::class)
class CrashReportingTest {
    @get:Rule val tmp = TemporaryFolder()
    private val main = UnconfinedTestDispatcher()
    @Before fun setUp() = Dispatchers.setMain(main)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun exit(reason: Int, ts: Long, desc: String = "d", trace: String? = null) =
        ExitEntry(reason, ts, desc, 100, 0, 1, 2) { trace?.let { ByteArrayInputStream(it.toByteArray()) } }

    @Test fun `plain process kills never become crash records`() {
        val dir = tmp.newFolder()
        val store = CrashStore(dir)
        val now = 1_700_000_000_000L
        val seen = java.io.File(dir, "exit_seen.txt").also { it.writeText((now - 100_000).toString()) }
        // SIGNALED (2), LOW_MEMORY (3), USER_REQUESTED (10), OTHER (13), USER_STOPPED (11), a SIGKILL "native" exit: none is a crash.
        val kills = listOf(2, 3, 10, 11, 13, 7).mapIndexed { i, r -> exit(r, now - 50_000 + i * 1000L) } +
            ExitEntry(ExitReasons.REASON_CRASH_NATIVE, now - 10_000, "signal 9", 100, 9, 1, 2) { null }
        assertThat(ExitReasons.record(kills, store, seen, now)).isEqualTo(0)
        assertThat(store.list()).isEmpty()
        // A real SIGSEGV still is one.
        val segv = ExitEntry(ExitReasons.REASON_CRASH_NATIVE, now - 5_000, "signal 11", 100, 11, 1, 2) { null }
        assertThat(ExitReasons.record(listOf(segv), store, seen, now)).isEqualTo(1)
    }

    @Test fun `exit history becomes records once, ANR keeps a capped scrubbed trace`() {
        val dir = tmp.newFolder()
        val store = CrashStore(dir)
        val seen = java.io.File(dir, "exit_seen.txt")
        val now = 1_700_000_000_000L
        val big = "main at lat=50.3729127 " + "x".repeat(100_000)
        val n = ExitReasons.record(
            listOf(
                exit(ExitReasons.REASON_ANR, now - 5_000, "user request after ANR", big),
                exit(ExitReasons.REASON_CRASH_NATIVE, now - 4_000, "signal 11"),
                exit(10, now - 3_000, "low memory"), // not interesting
            ),
            store, seen, now,
        )
        assertThat(n).isEqualTo(2)
        val anr = store.list().first { it.kind == CrashKind.ANR }
        val text = store.read(anr.name)!!
        assertThat(text).contains("ANR trace")
        assertThat(text).doesNotContain("50.3729127")
        assertThat(anr.sizeBytes).isAtMost(CrashStore.MAX_RECORD_BYTES.toLong())
        // Second launch: nothing new.
        assertThat(ExitReasons.record(listOf(exit(ExitReasons.REASON_ANR, now - 5_000)), store, seen, now + 1)).isEqualTo(0)
    }

    @Test fun `a java crash already recorded by the handler is not duplicated`() {
        val dir = tmp.newFolder()
        val store = CrashStore(dir)
        val now = 1_700_000_000_000L
        store.write(CrashKind.CRASH, now - 2_000, "boom", "x")
        val n = ExitReasons.record(listOf(exit(ExitReasons.REASON_CRASH, now - 1_500)), store, java.io.File(dir, "exit_seen.txt"), now)
        assertThat(n).isEqualTo(0)
        assertThat(store.list()).hasSize(1)
    }

    @Test fun `first run ignores exits older than a week`() {
        val dir = tmp.newFolder()
        val store = CrashStore(dir)
        val now = 1_700_000_000_000L
        val n = ExitReasons.record(listOf(exit(ExitReasons.REASON_ANR, now - 30L * 24 * 3600 * 1000)), store, java.io.File(dir, "exit_seen.txt"), now)
        assertThat(n).isEqualTo(0)
    }

    @Test fun `first run after install or clear data ignores crashes of the previous installation`() {
        val dir = tmp.newFolder()
        val store = CrashStore(dir)
        val now = 1_700_000_000_000L
        val seen = java.io.File(dir, "exit_seen.txt")
        val old = listOf(
            exit(ExitReasons.REASON_CRASH, now - 2 * 3600_000L),
            exit(ExitReasons.REASON_ANR, now - 3 * 24 * 3600_000L),
        )
        assertThat(ExitReasons.record(old, store, seen, now)).isEqualTo(0)
        assertThat(store.list()).isEmpty()
        // A genuine crash after that first run is still reported.
        assertThat(ExitReasons.record(old + exit(ExitReasons.REASON_CRASH_NATIVE, now + 10_000), store, seen, now + 20_000)).isEqualTo(1)
    }

    private class FakeReports(var unseen: Int) : CrashReportsAccess {
        var seen = 0
        override suspend fun prepare() = Unit
        override suspend fun list(): List<CrashRecord> = emptyList()
        override suspend fun unseenCount() = unseen
        override suspend fun markSeen() { seen++; unseen = 0 }
        override suspend fun deleteAll() = Unit
        override suspend fun combinedText() = ""
        override var promptShown = false
    }

    private class Prefs(p: UiPrefs = UiPrefs()) : UiPrefsAccess {
        val flow = MutableStateFlow(p)
        override val prefs: Flow<UiPrefs> get() = flow
        override suspend fun update(transform: (UiPrefs) -> UiPrefs) = flow.update(transform)
    }

    @Test fun `prompt appears for unseen records and Not now marks them seen`() = runTest(main) {
        val r = FakeReports(unseen = 1)
        val vm = CrashPromptViewModel(r, Prefs()) { error("unused") }
        assertThat(vm.state.value.visible).isTrue()
        assertThat(r.promptShown).isTrue()
        vm.notNow()
        assertThat(vm.state.value.visible).isFalse()
        assertThat(r.seen).isEqualTo(1)
        // Not shown again in this process, even if new records appeared.
        r.unseen = 1
        assertThat(CrashPromptViewModel(r, Prefs()) { error("unused") }.state.value.visible).isFalse()
    }

    @Test fun `no prompt without records or when turned off, Don't ask again turns it off`() = runTest(main) {
        assertThat(CrashPromptViewModel(FakeReports(0), Prefs()) { error("x") }.state.value.visible).isFalse()
        assertThat(CrashPromptViewModel(FakeReports(2), Prefs(UiPrefs(crashPrompt = false))) { error("x") }.state.value.visible).isFalse()
        val prefs = Prefs()
        val vm = CrashPromptViewModel(FakeReports(1), prefs) { error("x") }
        assertThat(vm.state.value.visible).isTrue()
        vm.dontAskAgain()
        assertThat(prefs.flow.value.crashPrompt).isFalse()
        assertThat(UiPrefs().crashPrompt).isTrue() // default: on
    }

    @Test fun `share failure keeps the prompt with a retry state`() = runTest(main) {
        val r = FakeReports(1)
        val vm = CrashPromptViewModel(r, Prefs()) { throw IllegalStateException("disk full") }
        vm.share()
        assertThat(vm.state.value.failed).isTrue()
        assertThat(vm.state.value.visible).isTrue()
        assertThat(r.seen).isEqualTo(0)
    }
}
