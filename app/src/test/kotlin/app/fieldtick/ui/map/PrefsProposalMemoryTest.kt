package app.fieldtick.ui.map

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.coverage.DeclinedRecord
import app.fieldtick.data.coverage.GroupSweepPlan
import app.fieldtick.data.coverage.SweepProposalTracker
import app.fieldtick.model.coverage.GeoPoint
import app.fieldtick.model.coverage.GeoPolygon
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executor
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first

/** The app's [PrefsProposalMemory]: declined proposals with their details come back in a new process (new instance). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PrefsProposalMemoryTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val file = File(ctx.noBackupFilesDir, "declined-test-${System.nanoTime()}.bin")
    private val now = System.currentTimeMillis()
    private val direct = Executor { it.run() }

    private fun plan(id: String) = GroupSweepPlan(
        id, GeoPolygon(listOf(GeoPoint(50.0, 14.0), GeoPoint(50.001, 14.0), GeoPoint(50.001, 14.001))), 5, 45, 8, "n=Halda", "b".repeat(32),
    )

    @After fun tearDown() {
        file.delete()
        ctx.getSharedPreferences("sweep_proposals", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun declinedDetailsSurviveANewInstanceAndCanBeAccepted() {
        val first = SweepProposalTracker(PrefsProposalMemory(ctx, file, direct)) { now }
        first.onPlan(plan("p1"), "a".repeat(32), null)
        first.decline()
        assertThat(file.isFile).isTrue()

        val after = SweepProposalTracker(PrefsProposalMemory(ctx, file, direct)) { now + 60_000 }
        assertThat(after.declinedList().single().plan).isEqualTo(plan("p1"))
        assertThat(after.declinedList().single().declinedAtMs).isEqualTo(now)
        after.onPlan(plan("p1"), "a".repeat(32), null)
        assertThat(after.acceptDeclined("p1", null)).isInstanceOf(app.fieldtick.data.coverage.AcceptResult.Adopt::class.java)
        assertThat(file.exists()).isFalse() // nothing left to keep
    }

    @Test fun wipingAfterAGroupIsGoneDeletesTheFileAndTellsRunningTrackers() = kotlinx.coroutines.runBlocking {
        val memory = PrefsProposalMemory(ctx, file, direct)
        memory.saveDeclinedDetails(listOf(DeclinedRecord(plan("p3"), now)))
        assertThat(file.isFile).isTrue()
        val heard = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { memory.wiped.first() }
        PrefsProposalMemory.wipeDeclinedDetails(ctx, file)
        kotlinx.coroutines.withTimeout(5_000) { heard.await() }
        val deadline = System.currentTimeMillis() + 5_000
        while (file.exists() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertThat(file.exists()).isFalse()
        assertThat(PrefsProposalMemory(ctx, file, direct).loadDeclinedDetails()).isEmpty()
    }

    @Test fun aDamagedFileIsIgnored() {
        file.writeBytes(byteArrayOf(1, 2, 3))
        assertThat(PrefsProposalMemory(ctx, file, direct).loadDeclinedDetails()).isEmpty()
        PrefsProposalMemory(ctx, file, direct).saveDeclinedDetails(listOf(DeclinedRecord(plan("p2"), now)))
        assertThat(PrefsProposalMemory(ctx, file, direct).loadDeclinedDetails().single().plan.planId).isEqualTo("p2")
    }
}
