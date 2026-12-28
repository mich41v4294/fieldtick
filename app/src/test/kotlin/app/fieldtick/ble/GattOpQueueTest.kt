package app.fieldtick.ble

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Test
import java.util.UUID

/** The GATT one-operation-at-a-time queue: callback matching and abandoned operations, in virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class GattOpQueueTest {
    private val hwStats = UUID.fromString("555a0003-0000-467a-9538-01f0652c74e8")
    private val config = UUID.fromString("555a0004-0000-467a-9538-01f0652c74e8")

    private fun TestScope.queue() = GattOpQueue(nowMs = { testScheduler.currentTime })

    @Test
    fun aCallbackCompletesTheOperationItBelongsTo() = runTest {
        val q = queue()
        val op = async { q.run("read", GattOpQueue.Kind.READ, hwStats, 5_000) { true } }
        runCurrent()
        assertThat(q.complete(GattOpQueue.Kind.READ, hwStats, 0)).isTrue()
        assertThat(op.await()).isEqualTo(0)
        assertThat(q.busy).isFalse()
    }

    @Test
    fun aCallbackOfAnotherKindOrCharacteristicDoesNotCompleteIt() = runTest {
        val q = queue()
        val op = async { q.run("read", GattOpQueue.Kind.READ, hwStats, 5_000) { true } }
        runCurrent()
        assertThat(q.complete(GattOpQueue.Kind.WRITE, hwStats, 0)).isFalse()
        assertThat(q.complete(GattOpQueue.Kind.READ, config, 0)).isFalse()
        assertThat(op.isCompleted).isFalse()
        assertThat(q.complete(GattOpQueue.Kind.READ, hwStats, 0)).isTrue()
        assertThat(op.await()).isEqualTo(0)
    }

    @Test
    fun theNextOperationWaitsForTheCallbackOfOneItsCallerAbandoned() = runTest {
        val q = queue()
        val starts = mutableListOf<String>()
        // A driver gives up on a read after 3 s (its own timeout), but the stack is still running it.
        val abandoned = async { withTimeoutOrNull(3_000) { q.run("read", GattOpQueue.Kind.READ, hwStats, 5_000) { starts += "hw"; true } } }
        advanceTimeBy(3_001); runCurrent()
        assertThat(abandoned.await()).isNull()
        assertThat(q.busy).isTrue()

        val next = async { q.run("read", GattOpQueue.Kind.READ, config, 5_000) { starts += "config"; true } }
        advanceTimeBy(500); runCurrent()
        assertThat(starts).containsExactly("hw") // not sent to a busy stack
        // The late callback of the abandoned read frees the stack; it must not complete the next read.
        assertThat(q.complete(GattOpQueue.Kind.READ, hwStats, 0)).isTrue()
        runCurrent()
        assertThat(starts).containsExactly("hw", "config").inOrder()
        assertThat(next.isCompleted).isFalse()
        assertThat(q.complete(GattOpQueue.Kind.READ, config, 0)).isTrue()
        assertThat(next.await()).isEqualTo(0)
    }

    @Test
    fun anAbandonedOperationWithoutACallbackHoldsTheQueueOnlyUntilItsOwnTimeout() = runTest {
        val q = queue()
        async { withTimeoutOrNull(1_000) { q.run("read", GattOpQueue.Kind.READ, hwStats, 5_000) { true } } }
        advanceTimeBy(1_001); runCurrent()
        var startedAt = -1L
        val next = async { q.run("write", GattOpQueue.Kind.WRITE, config, 5_000) { startedAt = testScheduler.currentTime; true } }
        advanceTimeBy(5_000); runCurrent()
        assertThat(startedAt).isEqualTo(5_000L) // the abandoned read's own deadline, not later
        q.complete(GattOpQueue.Kind.WRITE, config, 0)
        assertThat(next.await()).isEqualTo(0)
    }

    @Test
    fun aMissingCallbackFailsWithAGattException() = runTest {
        val q = queue()
        val op = async { runCatching { q.run("write", GattOpQueue.Kind.WRITE, config, 5_000) { true } } }
        advanceTimeBy(5_001); runCurrent()
        val e = op.await().exceptionOrNull()
        assertThat(e).isInstanceOf(GattException::class.java)
        assertThat(e!!.message).contains("no callback")
        assertThat(q.busy).isFalse()
    }

    @Test
    fun aRefusedStartIsRetriedThenReportedAsBusy() = runTest {
        val q = queue()
        var tries = 0
        val ok = async { q.run("write", GattOpQueue.Kind.WRITE, config, 5_000) { ++tries >= 3 } }
        runCurrent(); advanceTimeBy(100); runCurrent()
        assertThat(tries).isEqualTo(3)
        q.complete(GattOpQueue.Kind.WRITE, config, 0)
        assertThat(ok.await()).isEqualTo(0)

        val refused = async { runCatching { q.run("write", GattOpQueue.Kind.WRITE, config, 5_000) { false } } }
        advanceTimeBy(1_000); runCurrent()
        assertThat(refused.await().exceptionOrNull()!!.message).contains("stack busy")
    }

    @Test
    fun aDisconnectFailsTheInFlightOperation() = runTest {
        val q = queue()
        val op = async { runCatching { q.run("read", GattOpQueue.Kind.READ, hwStats, 5_000) { true } } }
        runCurrent()
        q.failAll(GattException("disconnected (status 8)", 8))
        assertThat((op.await().exceptionOrNull() as GattException).status).isEqualTo(8)
        assertThat(q.busy).isFalse()
    }
}
