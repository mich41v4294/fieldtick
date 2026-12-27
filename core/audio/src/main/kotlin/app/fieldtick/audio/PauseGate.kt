package app.fieldtick.audio

import kotlinx.coroutines.CompletableDeferred

/**
 * A suspendable pause gate for the demo loops of [AudioDemo]: [await] returns immediately unless
 * [pause] was called, and suspends until [resume]. Cancelling the awaiting coroutine while it is
 * suspended throws [kotlinx.coroutines.CancellationException] as usual, so the demo's `finally`
 * (restoring the sound mode) still runs.
 *
 * Threading: [pause]/[resume] are meant for the UI thread (the [AudioDemo] contract), the loop
 * thread awaits; [deferred] is therefore volatile rather than lock-protected.
 */
internal class PauseGate {
    @Volatile private var deferred: CompletableDeferred<Unit>? = null

    /** Suspends [await] from the next call on; idempotent. */
    fun pause() {
        deferred = deferred ?: CompletableDeferred()
    }

    /** Lets a suspended [await] through; a no-op when not paused. */
    fun resume() {
        deferred?.complete(Unit)
        deferred = null
    }

    val isPaused: Boolean get() = deferred != null

    /** Returns at once unless paused; suspends until [resume] when it is. */
    suspend fun await() {
        deferred?.await()
    }
}