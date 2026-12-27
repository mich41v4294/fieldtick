package app.fieldtick.model.crash

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CrashRecordsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun store(max: Int = 5, bytes: Int = 4096) = CrashStore(tmp.newFolder(), max, bytes)

    @Test fun `keeps only the newest records`() {
        val s = store(max = 3)
        (1..6).forEach { s.write(CrashKind.CRASH, 1_700_000_000_000L + it, "boom $it", "text $it") }
        val l = s.list()
        assertThat(l).hasSize(3)
        assertThat(l.map { it.timeMs }).containsExactly(1_700_000_000_006L, 1_700_000_000_005L, 1_700_000_000_004L).inOrder()
        assertThat(l.first().summary).isEqualTo("boom 6")
    }

    @Test fun `limits record size and marks the cut`() {
        val s = store(bytes = 100)
        val f = s.write(CrashKind.ANR, 1_700_000_000_000L, "anr", "x".repeat(10_000))!!
        assertThat(f.length()).isLessThan(250)
        assertThat(s.read(f.name)).contains("[truncated]")
    }

    @Test fun `same timestamp does not overwrite`() {
        val s = store()
        s.write(CrashKind.CRASH, 1_700_000_000_000L, "a", "a")
        s.write(CrashKind.CRASH, 1_700_000_000_000L, "b", "b")
        assertThat(s.list()).hasSize(2)
    }

    @Test fun `unseen tracking and delete all`() {
        val s = store()
        s.write(CrashKind.CRASH, 1_700_000_000_000L, "a", "a")
        assertThat(s.unseen()).hasSize(1)
        s.markSeen()
        assertThat(s.unseen()).isEmpty()
        s.write(CrashKind.ANR, 1_700_000_001_000L, "b", "b")
        assertThat(s.unseen().map { it.kind }).containsExactly(CrashKind.ANR)
        s.deleteAll()
        assertThat(s.list()).isEmpty()
    }

    @Test fun `read rejects names outside the store`() {
        val s = store()
        assertThat(s.read("../../etc/passwd")).isNull()
        assertThat(CrashStore.isRecordName("crash-1700000000000-CRASH.txt")).isTrue()
        assertThat(CrashStore.isRecordName("seen.txt")).isFalse()
    }

    @Test fun `hasNear finds duplicates by kind and time`() {
        val s = store()
        s.write(CrashKind.CRASH, 1_700_000_000_000L, "a", "a")
        assertThat(s.hasNear(CrashKind.CRASH, 1_700_000_005_000L, 10_000)).isTrue()
        assertThat(s.hasNear(CrashKind.ANR, 1_700_000_005_000L, 10_000)).isFalse()
        assertThat(s.hasNear(CrashKind.CRASH, 1_700_000_100_000L, 10_000)).isFalse()
    }

    @Test fun `prompt shows once, only when unseen and not disabled`() {
        assertThat(CrashPrompt.shouldShow(1, dontAskAgain = false, shownThisProcess = false)).isTrue()
        assertThat(CrashPrompt.shouldShow(0, false, false)).isFalse()
        assertThat(CrashPrompt.shouldShow(2, true, false)).isFalse()
        assertThat(CrashPrompt.shouldShow(2, false, true)).isFalse()
    }
}
