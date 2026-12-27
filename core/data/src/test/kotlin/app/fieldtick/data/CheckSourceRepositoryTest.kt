package app.fieldtick.data

import app.fieldtick.data.db.CheckRunRecord
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CheckSourceRepositoryTest {
    private val g = TestGraph()
    private var now = T0
    private val repo = CheckSourceRepository(g.db, Dispatchers.IO) { now }

    @After fun tearDown() = g.close()

    @Test fun addsTrimsAndRefusesBlankNames() = runBlocking<Unit> {
        assertThat(repo.addSource("   ")).isNull()
        val id = repo.addSource("  Thoriated welding rod ", " on the marked side ", halfLifeDays = -3.0)!!
        val s = repo.source(id)!!
        assertThat(s.name).isEqualTo("Thoriated welding rod")
        assertThat(s.note).isEqualTo("on the marked side")
        assertThat(s.halfLifeDays).isNull() // not a positive half-life
        assertThat(s.createdAtWallMs).isEqualTo(T0)
        assertThat(repo.updateSource(id, "Rod", "", 10_988.0)).isTrue()
        assertThat(repo.source(id)!!.halfLifeDays).isEqualTo(10_988.0)
        assertThat(repo.updateSource(id, " ", "", null)).isFalse()
        assertThat(repo.observeSources().first().map { it.name }).containsExactly("Rod")
    }

    @Test fun runsAreOrderedByTimeAndDeletedWithTheirSource() = runBlocking<Unit> {
        val a = repo.addSource("A")!!
        val b = repo.addSource("B")!!
        repo.saveRun(record(a, wallMs = 3_000))
        repo.saveRun(record(a, wallMs = 1_000))
        repo.saveRun(record(b, wallMs = 2_000))
        assertThat(repo.runs(a).map { it.wallMs }).containsExactly(1_000L, 3_000L).inOrder()
        assertThat(repo.observeRuns(b).first()).hasSize(1)
        assertThat(repo.newestRunWallMs()).isEqualTo(3_000)
        assertThat(repo.deleteSource(a)).isTrue()
        assertThat(repo.runs(a)).isEmpty()
        assertThat(repo.allRuns().map { it.sourceId }).containsExactly(b)
    }

    @Test fun reusableBackgroundIsPerDetectorFreshAndNeverSimulated() = runBlocking<Unit> {
        val a = repo.addSource("A")!!
        now = T0 + 3_600_000
        repo.saveRun(record(a, wallMs = now, backgroundWallMs = T0 + 3_000_000, deviceKey = "key-1"))
        repo.saveRun(record(a, wallMs = now, backgroundWallMs = T0 + 3_500_000, deviceKey = "key-2", simulated = true))
        val fresh = repo.recentBackground("radiacode", "key-1", simulated = false, maxAgeMs = 2 * 3_600_000L)
        assertThat(fresh!!.backgroundWallMs).isEqualTo(T0 + 3_000_000)
        assertThat(repo.recentBackground("radiacode", "key-1", simulated = false, maxAgeMs = 60_000)).isNull() // too old
        assertThat(repo.recentBackground("radiacode", "key-2", simulated = false, maxAgeMs = 3_600_000)).isNull() // simulator only
        assertThat(repo.recentBackground("radiacode", "other", simulated = false, maxAgeMs = 3_600_000)).isNull()
        assertThat(repo.hasSources()).isTrue()
    }

    companion object {
        /** 100 cps source over a 10 cps background: net 90 +- 2.2. Synthetic detector key, never a real serial. */
        fun record(
            sourceId: Long,
            wallMs: Long,
            deviceKey: String = "SYN-0001",
            backgroundWallMs: Long = wallMs - 120_000,
            simulated: Boolean = false,
        ) = CheckRunRecord(
            sourceId = sourceId, deviceDriver = "radiacode", deviceKey = deviceKey, deviceModel = "RC-110", simulated = simulated,
            wallMs = wallMs, sourceCps = 100.0, sourceCpsSigma = 2.0, sourceDurationMs = 45_000,
            backgroundCps = 10.0, backgroundCpsSigma = 1.0, backgroundDurationMs = 120_000, backgroundWallMs = backgroundWallMs,
            netCps = 90.0, netCpsSigma = 2.236, stopReason = "TARGET_REACHED", targetRelativeUncertainty = 0.03,
            temperatureC = 24.5, batteryPct = 80,
        )
    }
}
