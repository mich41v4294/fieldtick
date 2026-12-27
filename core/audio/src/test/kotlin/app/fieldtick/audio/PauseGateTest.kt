package app.fieldtick.audio

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The audition pause gate: [PauseGate.await] suspends while paused and continues on resume. */
@OptIn(ExperimentalCoroutinesApi::class)
class PauseGateTest {

    @Test fun awaitPassesThroughWhileNotPaused() = runTest {
        val gate = PauseGate()
        var reached = false
        val job = launch { gate.await(); reached = true }
        runCurrent()
        assertThat(reached).isTrue()
        job.join()
    }

    @Test fun pauseBeforeAwaitSuspendsUntilResume() = runTest {
        val gate = PauseGate()
        gate.pause()
        var reached = false
        val job = launch { gate.await(); reached = true }
        runCurrent()
        assertThat(reached).isFalse()
        assertThat(gate.isPaused).isTrue()

        gate.resume()
        job.join()
        assertThat(reached).isTrue()
        assertThat(gate.isPaused).isFalse()
    }

    /** The [AudioDemo] pattern: pause between steps holds the loop where the user left it. */
    @Test fun pauseBetweenStepsHoldsTheLoopUntilResume() = runTest {
        val gate = PauseGate()
        var steps = 0
        val job = launch {
            repeat(3) {
                gate.await()
                steps++
                delay(1_000)
            }
        }
        runCurrent() // step 1 passes the (open) gate, then waits out its delay
        assertThat(steps).isEqualTo(1)

        gate.pause() // the user pauses while step 1 is still sounding
        advanceUntilIdle() // step 1's delay elapses; step 2 must wait at the gate
        assertThat(steps).isEqualTo(1)

        gate.resume()
        job.join()
        assertThat(steps).isEqualTo(3)
    }

    @Test fun resumeWithoutPauseIsANoOp() = runTest {
        val gate = PauseGate()
        gate.resume()
        var reached = false
        val job = launch { gate.await(); reached = true }
        job.join()
        assertThat(reached).isTrue()
    }

    @Test fun cancelWhilePausedPropagatesCancellation() = runTest {
        val gate = PauseGate()
        gate.pause()
        var cancelled = false
        val job = launch {
            try {
                gate.await()
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            }
        }
        runCurrent()
        job.cancel()
        job.join()
        assertThat(cancelled).isTrue()
        assertThat(job.isCancelled).isTrue()
    }
}