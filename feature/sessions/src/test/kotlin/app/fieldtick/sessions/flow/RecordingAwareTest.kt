package app.fieldtick.sessions.flow

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RecordingAwareTest {
    private data class Row(val start: Long, val end: Long?, val n: Int)
    private val key = { r: Row -> RecordingKey(r.start, r.end, r.n) }

    @Test fun unchangedKeysAndNullRowsAreSkipped() = runTest {
        val out = flowOf(null, Row(1, 5, 3), Row(1, 5, 3), null, Row(1, 5, 4))
            .recordingAware(15_000, key) { it.samples }.toList()
        assertThat(out).containsExactly(3, 4).inOrder()
        assertThat(currentTime).isEqualTo(0L) // a finished session is never throttled
    }

    @Test fun whileRecordingLoadsAreSpacedByTheThrottleAndConflated() = runTest {
        val rows = MutableSharedFlow<Row?>(extraBufferCapacity = 16)
        val loads = ArrayList<Pair<Int, Long>>()
        val job = launch { rows.recordingAware(15_000, key) { it.samples }.collect { loads += it to currentTime } }
        runCurrent()
        rows.emit(Row(1, null, 1)); runCurrent()
        rows.emit(Row(1, null, 2)); rows.emit(Row(1, null, 3)); runCurrent() // arrive during the pause
        assertThat(loads).containsExactly(1 to 0L)
        advanceTimeBy(15_001); runCurrent()
        assertThat(loads).containsExactly(1 to 0L, 3 to 15_000L).inOrder() // 2 was conflated away
        job.cancel()
    }

    @Test fun theFinalKeyWaitsForTheThrottleOfTheLastRecordingLoad() = runTest {
        // Characterisation of the old behaviour: the pause is not cancelled when the session ends.
        val rows = MutableSharedFlow<Row?>(extraBufferCapacity = 16)
        val loads = ArrayList<Pair<Int, Long>>()
        val job = launch { rows.recordingAware(15_000, key) { it.samples }.collect { loads += it to currentTime } }
        runCurrent()
        rows.emit(Row(1, null, 1)); runCurrent()
        rows.emit(Row(1, 9_000, 7)); runCurrent()
        assertThat(loads).containsExactly(1 to 0L)
        advanceTimeBy(15_001); runCurrent()
        assertThat(loads.last()).isEqualTo(7 to 15_000L)
        job.cancel()
    }
}
