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
    // Own preferences file: the app's start-up check (GroupRuntime, started by every FieldTickApp in this JVM, also by earlier
    // test classes) deletes "sweep_proposals" when no group exists, which raced this test when it ran after the map render tests.
    private val prefsName = "sweep_proposals_test_${System.nanoTime()}"
    private fun memory() = PrefsProposalMemory(ctx, file, direct, prefsName)

    private fun plan(id: String) = GroupSweepPlan(
        id, GeoPolygon(listOf(GeoPoint(50.0, 14.0), GeoPoint(50.001, 14.0), GeoPoint(50.001, 14.001))), 5, 45, 8, "n=Halda", "b".repeat(32),
    )

    @After fun tearDown() {
        file.delete()
        ctx.deleteSharedPreferences(prefsName)
    }

    @Test fun declinedDetailsSurviveANewInstanceAndCanBeAccepted() {
        val first = SweepProposalTracker(memory()) { now }
        first.onPlan(plan("p1"), "a".repeat(32), null)
        first.decline()
        assertThat(file.isFile).isTrue()

        val after = SweepProposalTracker(memory()) { now + 60_000 }
        assertThat(after.declinedList().single().plan).isEqualTo(plan("p1"))
        assertThat(after.declinedList().single().declinedAtMs).isEqualTo(now)
        after.onPlan(plan("p1"), "a".repeat(32), null)
        assertThat(after.acceptDeclined("p1", null)).isInstanceOf(app.fieldtick.data.coverage.AcceptResult.Adopt::class.java)
        assertThat(file.exists()).isFalse() // nothing left to keep
    }

    @Test fun wipingAfterAGroupIsGoneDeletesTheFileAndTellsRunningTrackers() = kotlinx.coroutines.runBlocking {
        val memory = memory()
        memory.saveDeclinedDetails(listOf(DeclinedRecord(plan("p3"), now)))
        assertThat(file.isFile).isTrue()
        val heard = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { memory.wiped.first() }
        PrefsProposalMemory.wipeDeclinedDetails(ctx, file)
        kotlinx.coroutines.withTimeout(5_000) { heard.await() }
        val deadline = System.currentTimeMillis() + 5_000
        while (file.exists() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertThat(file.exists()).isFalse()
        assertThat(memory().loadDeclinedDetails()).isEmpty()
    }

    @Test fun aDamagedFileIsIgnored() {
        file.writeBytes(byteArrayOf(1, 2, 3))
        assertThat(memory().loadDeclinedDetails()).isEmpty()
        memory().saveDeclinedDetails(listOf(DeclinedRecord(plan("p2"), now)))
        assertThat(memory().loadDeclinedDetails().single().plan.planId).isEqualTo("p2")
    }
}
