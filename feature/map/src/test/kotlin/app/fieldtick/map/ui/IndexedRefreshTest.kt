package app.fieldtick.map.ui

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Test

/** Indexed layers draw as soon as they are served, not only after the first camera move. */
class IndexedRefreshTest {
    private fun flow() = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    @Test fun aSignalSentBeforeCollectingIsLostWhichWasTheBug() = runTest {
        val refresh = flow()
        refresh.tryEmit(Unit)
        assertThat(withTimeoutOrNull(100) { refresh.first() }).isNull()
    }

    @Test fun theFirstRefreshComesOnSubscriptionThenEverySignal() = runTest {
        val refresh = flow()
        val got = ArrayList<Unit>()
        val job = launch { indexedRefreshes(refresh).take(2).toList(got) }
        advanceUntilIdle()
        assertThat(got).hasSize(1)          // without any camera move
        refresh.tryEmit(Unit)               // camera idle
        advanceUntilIdle()
        assertThat(got).hasSize(2)
        job.cancel()
    }
}
