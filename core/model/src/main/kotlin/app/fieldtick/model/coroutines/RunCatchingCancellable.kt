package app.fieldtick.model.coroutines

import kotlin.coroutines.cancellation.CancellationException

/**
 * Like [runCatching], but a [CancellationException] is rethrown instead of being captured in the [Result].
 *
 * Plain `runCatching` around a suspend call or a flow collection swallows the cancellation of the calling coroutine:
 * the fallback then runs, the error is logged as a failure and the coroutine keeps going. Use this helper whenever
 * the block suspends (`withContext`, `collect`, `first()`, `await`, a `suspend fun`); `runCatching` stays fine for
 * purely synchronous code.
 *
 * It is `inline` and not `suspend`, so it can wrap suspend calls inside a suspending caller and still be used from
 * plain functions. Note that a `withTimeout` timeout is also a cancellation exception and is rethrown too.
 */
inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

/** For `catch (e: Exception)` / `catch (t: Throwable)` blocks around suspend code: first line `e.rethrowIfCancellation()`. */
fun Throwable.rethrowIfCancellation() {
    if (this is CancellationException) throw this
}
